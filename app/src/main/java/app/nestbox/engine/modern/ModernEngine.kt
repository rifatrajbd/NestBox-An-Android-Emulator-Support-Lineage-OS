package app.nestbox.engine.modern

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import app.nestbox.bridge.HostApps
import app.nestbox.bridge.Spoof
import app.nestbox.engine.BootLogs
import app.nestbox.engine.ProcUtil
import app.nestbox.engine.VmEngine
import app.nestbox.engine.VmState
import app.nestbox.engine.rom.RomStore
import app.nestbox.host.HostInfo
import app.nestbox.settings.AppSettings
import app.nestbox.vm.Catalog
import app.nestbox.vm.Health
import app.nestbox.vm.SpoofProfile
import app.nestbox.vm.VmConfig
import com.hexadecinull.vineos.`native`.VineRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Modern mode: Wayondroid's rootless engine (tawcroot + binderd + gfxstream) booting a Waydroid
 * LineageOS 20 image. Runs inside the machine's VmService process; the helper is its child.
 */
class ModernEngine(
    private val context: Context,
    private val settings: AppSettings,
) : VmEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val host = HostInfo(context)
    private val roms = RomStore(context)
    private val base = File(context.filesDir, "vms")
    private val state = MutableStateFlow<VmState>(VmState.Stopped)
    private val log = ArrayList<String>()
    private var vm: VmConfig? = null
    @Volatile private var helper: HelperLink? = null
    private var display = 0L
    private var surface: Surface? = null
    private var viewW = 0
    private var viewH = 0
    private var watchdog: Job? = null
    private var usedGpu = false
    private var gpuRetried = false
    private val gpuPrefs by lazy { context.getSharedPreferences("engine", Context.MODE_PRIVATE) }
    /** When the running machine was started (measurement builds report its run time). */
    private var startedAt = 0L

    private fun guestDir(id: String) = File(base, "$id/guest")

    private fun line(text: String, pct: Float) {
        synchronized(log) {
            log += text
            while (log.size > 200) log.removeAt(0)
        }
        state.value = VmState.Booting(pct, text, synchronized(log) { log.toList() })
    }

    override suspend fun prepare(vm: VmConfig, onProgress: (Float, String) -> Unit) = withContext(Dispatchers.IO) {
        val dir = guestDir(vm.id)
        // Unpacked for good: the images are gone (dropImages)
        if (File(dir, UNPACKED).isFile) {
            // Never unpack over it: that starts with erasing the machine's data
            if (!File(dir, "rootless/rootfs/system/bin/init").exists()) throw IOException("This machine's system files are damaged")
            return@withContext
        }
        if (File(dir, "system.img").isFile) return@withContext
        val rom = Catalog.rom(vm.romId)
        if (rom.source is Catalog.Source.Waydroid) {
            val (system, vendor) = roms.ensureWaydroid(rom) { p, t -> onProgress(p * 0.7f, t) }
            unpackWaydroid(rom, system, vendor, dir) { p, t -> onProgress(0.7f + p * 0.3f, t) }
            return@withContext
        }
        val vrom = roms.ensure(rom, vm.id, vm.importUri) { p, t -> onProgress(p * 0.7f, t) }
        unpackVrom(vrom, dir) { p, t -> onProgress(0.7f + p * 0.3f, t) }
        roms.delete(rom, vm.id) // imported copies are not kept twice
    }

    /** Waydroid's release zips: the .img inside each becomes system.img / vendor.img. */
    private fun unpackWaydroid(rom: Catalog.Rom, system: File, vendor: File, dir: File, progress: (Float, String) -> Unit) {
        dir.mkdirs()
        ZipFile(system).use { sz ->
            ZipFile(vendor).use { vz ->
                val wanted = listOf("system.img" to sz, "vendor.img" to vz).map { (name, zip) ->
                    val e = zip.entries().asSequence().firstOrNull { !it.isDirectory && it.name.endsWith(".img") }
                        ?: throw IOException("${if (zip === sz) system.name else vendor.name} has no image inside")
                    Triple(name, zip, e)
                }
                val need = wanted.sumOf { it.third.size }
                checkSpace(dir, need)
                var done = 0L
                for ((name, zip, entry) in wanted) {
                    extractEntry(zip, entry, File(dir, name), null) { n ->
                        done += n
                        progress(done.toFloat() / need, "Unpacking $name · ${RomStore.mb(done)} / ${RomStore.mb(need)}")
                    }
                }
            }
        }
        File(dir, "manifest.json").writeText(
            """{"kind":"waydroid","name":"${rom.name}","androidVersion":"${GuestProps.release(rom.sdk)}","apiLevel":${rom.sdk}}""" + "\n"
        )
    }

    private fun checkSpace(dir: File, need: Long) {
        val free = dir.usableSpace
        if (free < need + 1_000_000_000L) {
            throw IOException("Not enough free storage: needs ${RomStore.mb(need + 1_000_000_000L)}, ${RomStore.mb(free)} free")
        }
    }

    /** Copies one zip entry to [out] (through a .part file), checking its SHA-256 when [expected] is given. */
    private fun extractEntry(zip: ZipFile, entry: java.util.zip.ZipEntry, out: File, expected: String?, onBytes: (Long) -> Unit) {
        val part = File(out.path + ".part")
        val md = MessageDigest.getInstance("SHA-256")
        var pending = 0L
        zip.getInputStream(entry).use { input ->
            part.outputStream().buffered(1 shl 18).use { os ->
                val buf = ByteArray(1 shl 18)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                    os.write(buf, 0, n)
                    pending += n
                    if (pending > 20_000_000) {
                        onBytes(pending)
                        pending = 0
                    }
                }
            }
        }
        if (pending > 0) onBytes(pending)
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        if (expected != null && !sha.equals(expected, true)) {
            part.delete()
            throw IOException("${out.name} is damaged (checksum mismatch). Delete the machine and download again.")
        }
        if (!part.renameTo(out)) throw IOException("Could not save ${out.name}")
    }

    /** .vrom = zip with manifest.json (sha256 per image), system.img and optional vendor.img. */
    private fun unpackVrom(vrom: File, dir: File, progress: (Float, String) -> Unit) {
        dir.mkdirs()
        ZipFile(vrom).use { zip ->
            val manifestText = zip.getEntry("manifest.json")?.let { e -> zip.getInputStream(e).bufferedReader().use { it.readText() } }
                ?: throw IOException("This ROM file has no manifest.json")
            val sums = runCatching {
                Json.parseToJsonElement(manifestText).jsonObject["sha256"]?.jsonObject
                    ?.mapValues { it.value.jsonPrimitive.content }
            }.getOrNull().orEmpty()
            val wanted = listOf("vendor.img", "system.img").mapNotNull { n -> zip.getEntry(n)?.let { n to it } }
            if (wanted.none { it.first == "system.img" }) throw IOException("This ROM file has no system.img")
            val need = wanted.sumOf { it.second.size }
            checkSpace(dir, need)
            File(dir, "manifest.json").writeText(manifestText)
            var done = 0L
            for ((name, entry) in wanted) {
                extractEntry(zip, entry, File(dir, name), sums[name]) { n ->
                    done += n
                    progress(done.toFloat() / need, "Unpacking $name · ${RomStore.mb(done)} / ${RomStore.mb(need)}")
                }
            }
        }
    }

    override suspend fun start(vm: VmConfig, surface: Surface?) {
        this.vm = vm
        if (surface != null) this.surface = surface
        synchronized(log) { log.clear() }
        line("[nestbox] NestBox engine · Android ${GuestProps.release(Catalog.rom(vm.romId).sdk)} · ${vm.name}", 0f)
        try {
            prepare(vm) { p, t -> line(t, p * 0.4f) }
            line("[nestbox] starting rootless engine", 0.42f)
            val link = HelperLink(scope, listOf(nativeLib("libvine_helper.so"), "--rootless", "--base", base.path))
            helper = link
            // One that was replaced (gpuFallback) has nothing to say any more: its end is not the machine's
            scope.launch { link.events.collect { if (helper === link) onEvent(it) } }
            link.connect()
            val p = Catalog.preset(vm.preset).let { pr ->
                // A preset never asks for more than the phone has.
                val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java)
                val maxHz = dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.supportedModes
                    ?.maxOfOrNull { it.refreshRate.toInt() } ?: 60
                pr.copy(
                    cores = pr.cores.coerceAtMost(Runtime.getRuntime().availableProcessors()),
                    ramGb = pr.ramGb.coerceAtMost((host.ramGb / 2).coerceAtLeast(2)),
                    fps = pr.fps.coerceAtMost(maxHz.coerceAtLeast(60)),
                )
            }
            val (w, h) = vm.res.split('×', 'x').map { it.trim().toInt() }.let { it[0] to it[1] }
            val dm = context.resources.displayMetrics
            val dpi = (dm.densityDpi * w / dm.widthPixels.coerceAtLeast(1)).coerceIn(160, 640)
            line("[nestbox] boot ${w}x$h @ ${p.fps} · ${if (settings.gpuAcceleration) "GPU (gfxstream)" else "software rendering"}", 0.45f)
            // The rootfs only exists after the first boot extracts it, so this applies from the second boot.
            // NestBox's engine build applies these on every start, from the first boot.
            val rom = Catalog.rom(vm.romId)
            if (app.nestbox.BuildConfig.TAWC_STATS) {
                // Every run is measured on its own: tawcroot adds into this file from every guest process.
                File(guestDir(vm.id), "rootless/tawcroot-stats").delete()
                line("[nestbox] measurement build: trap statistics on, saved at Power off", 0.45f)
            }
            startedAt = android.os.SystemClock.elapsedRealtime()
            forgetAppIds(vm)
            GuestProps.writeOverlay(guestDir(vm.id), rom, settings.lowMemory, vm, context.applicationInfo.nativeLibraryDir, context.assets, GuestCamera.describe(context))
            if (vm.root) line("[nestbox] root on (su)", 0.46f)
            if (vm.shared) line("[nestbox] shared folder: /sdcard/Nestbox ↔ /sdcard/Host", 0.46f)
            if (settings.lowMemory) line("[nestbox] low memory mode on", 0.46f)
            // Switched off: the next time it is switched on starts from nothing
            if (!settings.gpuAcceleration) gpuPrefs.edit().apply { gpuPrefs.all.keys.filter { it.startsWith(GPU_FAILED) }.forEach(::remove) }.apply()
            val gpuFailed = gpuPrefs.getInt(GPU_FAILED + vm.romId, 0) == versionCode()
            val gpu = settings.gpuAcceleration && !gpuFailed
            if (settings.gpuAcceleration && gpuFailed) line("[nestbox] this phone's GPU driver failed twice with this Android: software rendering. To try again, start once with GPU acceleration off, then turn it on", 0.46f)
            usedGpu = gpu
            dropShaders(vm, gpu)
            val reply = link.request(
                "start", vm.id, guestDir(vm.id).path,
                "ram_mb=${p.ramGb * 1024}",
                "cpu_cores=${p.cores}",
                "data_size_mb=16384",
                "width=$w", "height=$h", "dpi=$dpi",
                "refresh=${p.fps}",
                "network=${if (settings.guestInternet) "nat" else "none"}",
                "graphics=${if (gpu) "gfxstream" else "cpu"}",
                "qemu32=0",
                timeoutMs = 180_000,
            )
            if (!reply.ok) return fail(reply.payload.ifBlank { "The machine could not be started" })
            openDisplay()
            watchdog = scope.launch { watchBoot(vm) }
            scope.launch { recordBoot(vm) }
        } catch (e: Exception) {
            fail(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun onEvent(e: HelperEvent) {
        when (e.name) {
            "state" -> {
                if (e.fields.getOrNull(0) != vm?.id) return
                when (e.fields.getOrNull(1)) {
                    "running" -> {
                        watchdog?.cancel()
                        openDisplay()
                        if (state.value !is VmState.Booting || homeJob?.isActive == true) return
                        homeJob = scope.launch {
                            waitForHome()
                            if (!isActive || state.value !is VmState.Booting) return@launch
                            state.value = VmState.Running
                            gpuRetried = false
                            if (File(guestDir(vm!!.id), START_FAILED).delete() && !settings.detailedLogs) scope.launch {
                                runCatching { sh(RECORD_STOP, 10_000) }
                            }
                            startBridge()
                            startClipboard()
                            followBattery()
                            // Best effort: the machine may stop meanwhile, which must not take this process along
                            runCatching { tuneRunningGuest() }
                            runCatching { dropImages() }
                        }
                    }
                    "error" -> scope.launch {
                        val msg = e.fields.getOrNull(2).orEmpty().ifBlank { "The machine stopped unexpectedly" }
                        if (msg.startsWith("The GPU server exited") && usedGpu && state.value is VmState.Booting) gpuFallback(msg)
                        else fail(msg)
                    }
                    "stopped" -> if (state.value !is VmState.Failed) state.value = VmState.Stopped
                }
            }
            "helper_exit" -> if (state.value is VmState.Booting || state.value is VmState.Running) {
                scope.launch { fail(e.fields.firstOrNull().orEmpty()) }
            }
        }
    }

    private var homeJob: Job? = null
    private var compileJob: Job? = null

    /**
     * Android reports "booted" some seconds before its home screen is there to be touched. The
     * splash stays until a window has the focus, 20 seconds at most.
     */
    private suspend fun waitForHome() {
        line("[nestbox] waiting for the home screen", 0.97f)
        val until = android.os.SystemClock.elapsedRealtime() + 20_000
        while (android.os.SystemClock.elapsedRealtime() < until) {
            val focus = runCatching { sh("dumpsys window | grep mCurrentFocus", 5_000) }.getOrDefault("")
            if ("mCurrentFocus=Window{" in focus && "FallbackHome" !in focus) return
            delay(400)
        }
    }

    private var bridge: GuestBridge? = null
    private var camera: GuestCamera? = null

    private var clipboard: ClipboardSync? = null
    private var shown = false
    private var clipboardOn = settings.clipboardSync

    private fun startClipboard() {
        val id = vm?.id ?: return
        clipboard?.stop()
        clipboard = null
        if (!clipboardOn) return
        clipboard = ClipboardSync(context, scope, File(guestDir(id), "rootless/data"), Catalog.rom(vm!!.romId).sdk == 29, ::sh).also {
            it.shown(shown)
            it.start()
        }
    }

    override fun setClipboard(vmId: String, on: Boolean) {
        if (on == clipboardOn) return
        clipboardOn = on
        if (state.value !is VmState.Running) return
        if (on) startClipboard() else {
            clipboard?.stopProgram()
            clipboard = null
        }
    }

    private fun startBridge() {
        val id = vm?.id ?: return
        bridge?.stop()
        bridge = GuestBridge(context, scope, id, File(guestDir(id), "rootless/data"), { installApk(id, it) }, ::sh, File(guestDir(id), GuestProps.SETUP_PENDING)).also { it.start() }
        camera?.stop()
        camera = null
        if (!Catalog.rom(vm!!.romId).camera) return
        camera = GuestCamera(context, File(guestDir(id), "rootless/data")).also { c ->
            runCatching { c.start() }.onFailure { line("[nestbox] no camera: ${it.message}", 1f) }
        }
    }

    private var batteryReceiver: android.content.BroadcastReceiver? = null
    private var batteryJob: Job? = null
    private var batteryShown: List<Int>? = null

    /** The guest's battery is the phone's: level, charger and temperature, sent when one changes. */
    private fun followBattery() {
        unfollowBattery()
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) = showBattery(i)
        }
        batteryReceiver = r
        // Sticky: the first one arrives at once
        context.registerReceiver(r, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
    }

    private fun showBattery(i: android.content.Intent) {
        // A paused guest can't take it; resuming asks again
        if (paused) return
        val level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) * 100 / i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        if (level !in 0..100) return
        val plugged = i.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0)
        val status = i.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, android.os.BatteryManager.BATTERY_STATUS_UNKNOWN)
        val temp = i.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 300)
        val now = listOf(level, plugged, status, temp / 20) // temperature alone: every 2 °C
        if (now == batteryShown) return
        batteryShown = now
        fun on(flag: Int) = if (plugged and flag != 0) 1 else 0
        val set = listOf(
            // The order matters: a guest that sees 0 % (what Android 16's image reports) without a
            // charger, even between two of these, shuts down
            "level ${level.coerceAtLeast(1)}",
            "ac ${on(android.os.BatteryManager.BATTERY_PLUGGED_AC)}", "usb ${on(android.os.BatteryManager.BATTERY_PLUGGED_USB)}",
            "wireless ${on(android.os.BatteryManager.BATTERY_PLUGGED_WIRELESS)}", "status $status", "temp $temp",
            "present 1", // the ROMs say there is no battery, which shows a "?"
        )
        batteryJob?.cancel()
        batteryJob = scope.launch { runCatching { sh(set.joinToString("; ") { "cmd battery set $it" }, 15_000) }.onFailure { batteryShown = null } }
    }

    private fun unfollowBattery() {
        batteryReceiver?.let { runCatching { context.unregisterReceiver(it) } }
        batteryReceiver = null
        batteryShown = null
    }

    /**
     * A new Android ID was chosen: without this file Android gives every app a new one of its own
     * at the next start (apps never see the system's). The system's follows in tuneRunningGuest.
     */
    private fun forgetAppIds(vm: VmConfig) {
        val id = vm.spoof.androidId ?: return
        if (runCatching { File(guestDir(vm.id), ID_APPLIED).readText() }.getOrNull() == id) return
        val users = File(guestDir(vm.id), "rootless/data/system/users/0")
        for (n in listOf("settings_ssaid.xml", "settings_ssaid.xml.fallback")) File(users, n).delete()
    }

    /**
     * The system booted from its unpacked files, so the images they came from (about 2 GB) can go.
     * The marker first: without it and without images the helper would not start the machine.
     */
    private fun dropImages() {
        val dir = guestDir(vm?.id ?: return)
        if (!File(dir, "rootless/rootfs/system/bin/init").exists()) return
        File(dir, UNPACKED).writeText("1")
        File(dir, "system.img").delete()
        File(dir, "vendor.img").delete()
    }

    /** Settings Android reads at runtime: keep fewer apps cached so the guest stays small. */
    private suspend fun tuneRunningGuest() {
        val h = helper ?: return
        val id = vm?.id ?: return
        val rom = vm?.let { Catalog.rom(it.romId) }
        val cmds = (if (settings.lowMemory) GuestProps.RUNTIME_COMMANDS else GuestProps.RUNTIME_COMMANDS_FULL) + rom?.afterBoot.orEmpty()
        // Google services off: Play Services, its framework and the Play Store are disabled, not removed.
        val verb = if (vm?.gms != false) "enable" else "disable-user --user 0"
        // device_config and pm keep their settings across boots, and each pm starts a Java
        // process: run them only when something changed, not into every boot's first seconds.
        val applied = File(guestDir(id), "nestbox.applied")
        val key = (cmds.map { it.joinToString(" ") } + "gms=$verb").joinToString("\n")
        if (runCatching { applied.readText() }.getOrNull() != key) {
            var ok = true
            for (cmd in cmds) {
                ok = runCatching { h.request("exec", id, "8000", *cmd.toTypedArray(), timeoutMs = 10_000).ok }.getOrDefault(false) && ok
            }
            // A ROM without Google has none of these packages: pm fails, nothing to change.
            // Only the ones that are off get enabled: it restarts them, on a first boot while they still start.
            val google = GMS_PACKAGES.joinToString("; ") { p ->
                (if (verb == "enable") "echo \"${'$'}off\" | grep -qx package:$p && " else "") + "pm $verb $p >/dev/null 2>&1"
            }
            ok = runCatching { sh((if (verb == "enable") "off=\"${'$'}(pm list packages -d)\"; " else "") + google, 30_000) }.isSuccess && ok
            if (ok) applied.writeText(key)
        }
        val tuned = File(guestDir(id), "nestbox.tuned")
        if (runCatching { tuned.readText() }.getOrNull() != GuestProps.TUNED_VERSION) {
            val shell = if (tuned.isFile) GuestProps.TUNE_SHELL else GuestProps.FIRST_BOOT_SHELL
            if (exitOk(runCatching { sh(shell, 60_000) }.getOrDefault(""))) tuned.writeText(GuestProps.TUNED_VERSION)
        }
        val compiled = File(guestDir(id), "nestbox.compiled")
        if (!compiled.isFile) compileJob = scope.launch {
            delay(120_000)
            if (exitOk(runCatching { sh(GuestProps.COMPILE, 30 * 60_000) }.getOrDefault(""))) compiled.writeText("1")
        }
        val newId = vm?.spoof?.androidId
        val idApplied = File(guestDir(id), ID_APPLIED)
        if (newId != null && runCatching { idApplied.readText() }.getOrNull() != newId &&
            exitOk(runCatching { sh("settings put secure android_id ${Spoof.quote(newId)}", 10_000) }.getOrDefault(""))
        ) idApplied.writeText(newId)
        vm?.spoof?.let { p ->
            // Region off: the guest still follows the phone's time zone
            sh((if (p.region != "Off") Spoof.liveCommands(p) else Spoof.timeZoneCommands(p)).joinToString("; "), 20_000)
            startLocation(p)
        }
    }

    /** Runs a shell command line in the guest as root. Returns "exit=N" and the output. */
    private suspend fun sh(cmd: String, timeoutMs: Long): String {
        val h = helper ?: throw IOException("The machine is not running")
        val id = vm?.id ?: throw IOException("The machine is not running")
        val r = h.request("exec", id, timeoutMs.toString(), "sh", "-c", cmd, timeoutMs = timeoutMs + 5_000)
        if (!r.ok) throw IOException(r.payload.ifBlank { "The guest did not run the command" })
        return r.payload
    }

    private fun exitOk(out: String) = out.lineSequence().firstOrNull() == "exit=0"

    override suspend fun installApk(vmId: String, apks: List<File>): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (state.value !is VmState.Running) throw IOException("Start the machine first")
            if (apks.isEmpty()) throw IOException("No APK was given")
            HostApps.cpuMismatch(apks, guestAbis())?.let { throw IOException(it) }
            // The guest's /data is a folder of this app, so the APKs are staged there directly.
            val stage = File(guestDir(vmId), "rootless/data/local/tmp/nestbox-${System.currentTimeMillis()}")
            if (!stage.mkdirs()) throw IOException("Could not stage the APK in the machine")
            stage.setReadable(true, false)
            stage.setExecutable(true, false)
            try {
                val names = apks.mapIndexed { i, f ->
                    val n = if (i == 0) "base.apk" else "split_$i.apk"
                    f.copyTo(File(stage, n), overwrite = true).setReadable(true, false)
                    n
                }
                val g = "/data/local/tmp/${stage.name}"
                val size = names.associateWith { File(stage, it).length() }
                // A path makes system_server open the file through cmd's callback, with an SELinux
                // check that a file copied in from the phone can fail; streaming it the way
                // `adb install` does avoids that.
                val out = if (names.size == 1) {
                    val first = sh("pm install -r -t $g/base.apk", 240_000)
                    if ("Success" in first) first
                    else sh("cat $g/base.apk | pm install -r -t -S ${size["base.apk"]}", 240_000)
                } else {
                    val created = sh("pm install-create -r -t", 30_000)
                    val session = Regex("""\[(\d+)]""").find(created)?.groupValues?.get(1)
                        ?: throw IOException(pmError(created))
                    for (n in names) {
                        var w = sh("pm install-write $session $n $g/$n", 180_000)
                        if ("Success" !in w) w = sh("cat $g/$n | pm install-write -S ${size[n]} $session $n -", 180_000)
                        if ("Success" !in w) {
                            runCatching { sh("pm install-abandon $session", 15_000) }
                            throw IOException(pmError(w))
                        }
                    }
                    sh("pm install-commit $session", 240_000)
                }
                if ("Success" !in out) throw IOException(pmError(out))
                "Success"
            } finally {
                stage.deleteRecursively()
            }
        }
    }

    private suspend fun guestAbis(): List<String> =
        runCatching { sh("getprop ro.product.cpu.abilist", 10_000) }.getOrDefault("").lineSequence().drop(1).firstOrNull()
            .orEmpty().trim().split(',').filter { it.isNotEmpty() }

    /** The package manager's answer, in plain words where it is a common one. */
    private fun pmError(out: String): String {
        val last = out.lineSequence().drop(1).map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: return "The package manager refused the app"
        val release = vm?.let { GuestProps.release(Catalog.rom(it.romId).sdk) }
        return when {
            "NO_MATCHING_ABIS" in last -> "This app is for another processor type (32-bit or 64-bit) than this machine"
            "OLDER_SDK" in last -> "This app needs a newer Android than this machine's ($release)"
            "MISSING_SPLIT" in last -> "This APK is only one part of the app. Use its full bundle (.apks or .xapk)"
            "UPDATE_INCOMPATIBLE" in last -> "The machine has this app from another source. Uninstall it there first"
            "INSUFFICIENT_STORAGE" in last -> "Not enough free storage"
            else -> last
        }
    }

    override suspend fun applySpoof(vmId: String, spoof: SpoofProfile): Result<Unit> = runCatching {
        val v = vm ?: throw IOException("The machine is not running")
        vm = v.copy(spoof = spoof)
        // Device identity and the rest apply from the next start.
        GuestProps.writeOverlay(guestDir(vmId), Catalog.rom(v.romId), settings.lowMemory, vm!!, context.applicationInfo.nativeLibraryDir, context.assets, GuestCamera.describe(context))
        if (state.value !is VmState.Running) return@runCatching
        val out = sh(Spoof.liveCommands(spoof).joinToString(" && "), 20_000)
        if (!exitOk(out)) throw IOException(out.lineSequence().drop(1).lastOrNull { it.isNotBlank() } ?: "The guest refused the region settings")
        startLocation(spoof)
    }

    private var locationJob: Job? = null

    /**
     * Location through Android's test providers ("cmd location", Android 12 and later), run as
     * the shell user that holds the mock-location permission. Refreshed every few seconds so apps
     * that ask for updates keep getting them.
     */
    private fun startLocation(p: SpoofProfile) {
        locationJob?.cancel()
        val v = vm ?: return
        if (Catalog.rom(v.romId).sdk < 31) return
        val lat = p.lat
        val lng = p.lng
        val providers = listOf("gps", "network")
        if (lat == null || lng == null) {
            locationJob = scope.launch {
                runCatching { sh(providers.joinToString("; ") { "nb-runas 2000 cmd location providers remove-test-provider $it" }, 15_000) }
            }
            return
        }
        val at = String.format(Locale.ROOT, "%.6f,%.6f", lat, lng)
        locationJob = scope.launch {
            val setup = listOf("appops set com.android.shell android:mock_location allow", "cmd location set-location-enabled true") +
                providers.flatMap {
                    listOf(
                        "nb-runas 2000 cmd location providers add-test-provider $it",
                        "nb-runas 2000 cmd location providers set-test-provider-enabled $it true",
                    )
                }
            runCatching { sh(setup.joinToString("; "), 20_000) }
            val update = providers.joinToString("; ") { "nb-runas 2000 cmd location providers set-test-provider-location $it --location $at --accuracy 5" }
            while (isActive && state.value is VmState.Running) {
                runCatching { sh(update, 10_000) }
                delay(5_000)
            }
        }
    }

    private var paused = false

    /** Battery preset: freeze the guest while its screen is minimized (CPU and battery, not RAM). */
    override suspend fun screenshot(vmId: String): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val name = "data/local/tmp/nestbox-frame.png"
            val f = File(guestDir(vmId), "rootless/$name")
            f.delete()
            // Through init: a command from the helper runs outside the guest's session, where
            // screencap finds neither its libraries nor the display.
            val out = sh(
                "setprop ctl.start nestbox-frame; i=0; while [ \$i -lt 60 ]; do sleep 0.1; i=\$((i+1)); " +
                    "[ -s /$name ] && [ \"\$(getprop init.svc.nestbox-frame)\" = stopped ] && exit 0; done; exit 1", 10_000,
            )
            if (!exitOk(out)) throw IOException("No screenshot: ${out.take(200)}")
            f
        }
    }

    override fun setVisible(vmId: String, visible: Boolean) {
        shown = visible
        clipboard?.shown(visible)
        val v = vm ?: return
        if (v.preset != "battery" || state.value !is VmState.Running) return
        val h = helper ?: return
        if (!visible && !paused) {
            paused = true
            scope.launch { h.request("pause", vmId) }
        } else if (visible && paused) {
            paused = false
            scope.launch {
                h.request("resume", vmId)
                followBattery()
            }
        }
    }

    /** While booting: shows the guest's kernel log and stops a crash loop instead of spinning forever. */
    private suspend fun watchBoot(vm: VmConfig) {
        val started = System.currentTimeMillis()
        val kmsg = File(guestDir(vm.id), "rootless/rootfs/dev/kmsg")
        var shown = 0
        var lastSize = -1L
        var lastChange = started
        while (scope.isActive && state.value is VmState.Booting) {
            delay(2000)
            val size = kmsg.length()
            if (size != lastSize) {
                lastSize = size
                lastChange = System.currentTimeMillis()
            } else if (System.currentTimeMillis() - lastChange > 5 * 60_000) {
                return fail("The guest stopped making progress (no new boot messages for 5 minutes)")
            }
            val lines = BootLogs.tail(kmsg, 400)
            val zygoteStarts = lines.count { "starting service 'zygote'" in it }
            val fresh = lines.takeLast(6).filter { it.isNotBlank() }
            if (fresh.isNotEmpty() && lines.size != shown) {
                shown = lines.size
                val elapsed = (System.currentTimeMillis() - started) / 1000f
                fresh.takeLast(2).forEach { line(it.substringAfter("> ").take(160), (0.5f + elapsed / 600f).coerceAtMost(0.95f)) }
            }
            // The GPU server can stay up while SurfaceFlinger can't use what it gives (issue #4). Same cure.
            val sfCrashes = lines.count { "Service 'surfaceflinger'" in it && "received signal" in it }
            if (usedGpu && (sfCrashes >= 3 || zygoteStarts >= 8)) {
                // A new job: gpuFallback cancels this watchdog.
                scope.launch { gpuFallback("SurfaceFlinger keeps crashing with GPU acceleration") }
                return
            }
            if (zygoteStarts >= 8) return fail("The guest keeps restarting (zygote crashed $zygoteStarts times)")
            if (System.currentTimeMillis() - started > 15 * 60_000) return fail("The guest did not finish booting in 15 minutes")
        }
    }

    /**
     * Some phones' Vulkan drivers can't run the GPU server. A failed boot is tried again with the GPU,
     * once: it may not have been the driver. If that fails too, the machine is drawn by the processor
     * instead of not at all, until the app is updated or GPU acceleration is switched off and on.
     */
    private suspend fun gpuFallback(message: String) {
        val v = vm ?: return fail(message)
        if (!gpuRetried) {
            gpuRetried = true
            line("[nestbox] $message: starting again", 0.44f)
        } else {
            gpuPrefs.edit().putInt(GPU_FAILED + v.romId, versionCode()).apply()
            line("[nestbox] $message: retrying with software rendering", 0.44f)
        }
        watchdog?.cancel()
        // The machine may well start now, slowly and drawn by the processor. This is the only trace of why
        File(guestDir(v.id), START_FAILED).writeText(message)
        if (settings.saveBootLogs) runCatching { collectLogs(v, "$message (starting again)") }
        closeDisplay()
        val old = helper
        helper = null
        old?.let {
            runCatching { it.request("stop", v.id, timeoutMs = 30_000) }
            runCatching { it.request("quit", timeoutMs = 8_000) }
            it.destroy()
        }
        // The GPU attempt's crash lines must not count against the new boot.
        runCatching { File(guestDir(v.id), "rootless/rootfs/dev/kmsg").takeIf { it.isFile }?.writeText("") }
        start(v, null)
    }

    /**
     * Apps keep the shaders their renderer compiled. Android 10 reads them with another renderer too
     * and crashes on them (SystemUI, so it never finishes starting). So they go when a machine changes.
     */
    private fun dropShaders(vm: VmConfig, gpu: Boolean) = runCatching {
        val mark = File(guestDir(vm.id), "rootless/renderer")
        val now = if (gpu) "gpu-source" else "cpu"
        if (mark.isFile && mark.readText() == now) return@runCatching
        for (root in listOf("user_de/0", "user/0", "data")) {
            for (app in File(guestDir(vm.id), "rootless/data/$root").listFiles().orEmpty()) {
                File(app, "code_cache").listFiles { f -> f.name.endsWith(".shaders_cache") }?.forEach { it.delete() }
            }
        }
        mark.parentFile?.mkdirs()
        mark.writeText(now)
    }

    private fun versionCode() = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()

    private suspend fun fail(message: String) {
        if (state.value is VmState.Failed) return
        val v = vm
        line("[nestbox] $message", 1f)
        if (v != null) runCatching { File(guestDir(v.id), START_FAILED).writeText(message) }
        var dir: String? = null
        if (v != null && settings.saveBootLogs) {
            line("[nestbox] saving logs…", 1f)
            dir = collectLogs(v, message)
            line(if (dir != null) "[nestbox] logs saved to $dir" else "[nestbox] could not save logs", 1f)
        }
        state.value = VmState.Failed(message, dir, synchronized(log) { log.toList() })
        runCatching { helper?.request("kill", v?.id.orEmpty(), timeoutMs = 10_000) }
        closeDisplay()
    }

    /**
     * The phone's side and the machine's files (BootLogs), and what the machine can still tell.
     * Asked all at once: a hanging Android answers none of it, and the user waits.
     */
    private suspend fun collectLogs(v: VmConfig, message: String): String? = withContext(Dispatchers.IO) {
        val texts = LinkedHashMap<String, String>()
        val h = helper
        if (h != null) {
            val live = coroutineScope {
                GUEST_LOGS.map { (name, cmd) ->
                    async {
                        name to runCatching {
                            h.request("exec", v.id, "15000", "sh", "-c", "cd /; $cmd", timeoutMs = 18_000).payload
                        }.getOrElse { "no answer: ${it.message}" }
                    }
                }.awaitAll()
            }
            runCatching { h.request("diag", v.id, timeoutMs = 15_000) }.getOrNull()?.let { texts["diag.txt"] = it.payload }
            texts["engine-stderr.txt"] = h.stderrTail()
            texts.putAll(live)
        }
        texts["nestbox-boot.txt"] = "GPU used: $usedGpu\n" + synchronized(log) { log.joinToString("\n") }
        BootLogs.save(context, v.name, BootLogs.phoneTexts(context, v, message) + texts, BootLogs.machineFiles(context, v))
    }

    override suspend fun saveLogs(vmId: String): Result<File> = runCatching {
        val v = vm ?: throw IOException("The machine is not running")
        File(collectLogs(v, "Asked for while the machine was ${if (state.value is VmState.Running) "running" else "starting"}") ?: throw IOException("Could not save the logs"))
    }

    /**
     * After a failed start the next one keeps Android's log in a file: when a start fails for good
     * the machine is already gone, and with it the log it had in memory.
     */
    private suspend fun recordBoot(v: VmConfig) {
        val failed = File(guestDir(v.id), START_FAILED)
        if (!settings.detailedLogs && !failed.isFile) return
        val h = helper ?: return
        while (state.value is VmState.Booting) {
            // Fails until the machine's log service is up
            val r = runCatching { h.request("exec", v.id, "5000", "sh", "-c", RECORD, timeoutMs = 8_000) }.getOrNull()
            if (r?.ok == true && r.payload.startsWith("exit=0")) break
            delay(1_000)
        }
    }

    private fun openDisplay() {
        val v = vm ?: return
        val s = surface ?: return
        if (!VineRuntime.isLoaded) return
        val fb = File(guestDir(v.id), "shared/vinefb")
        if (!fb.exists()) return
        if (display == 0L) {
            display = VineRuntime.openDisplay(fb.path)
            if (display == 0L) return
            VineRuntime.setDisplayFrameRate(display, Catalog.preset(v.preset).fps)
        }
        VineRuntime.attachSurface(display, s)
        VineRuntime.startRendering(display)
    }

    private fun closeDisplay() {
        if (display != 0L) {
            runCatching { VineRuntime.stopRendering(display) }
            runCatching { VineRuntime.closeDisplay(display) }
            display = 0L
        }
    }

    override fun attachSurface(vmId: String, surface: Surface?, width: Int, height: Int) {
        this.surface = surface
        viewW = width
        viewH = height
        if (surface == null) {
            if (display != 0L) runCatching { VineRuntime.detachSurface(display) }
        } else openDisplay()
    }

    override fun sendInput(vmId: String, ev: MotionEvent) {
        val h = helper ?: return
        if (viewW <= 0 || viewH <= 0) return
        val masked = ev.actionMasked
        val sb = StringBuilder("touch ").append(masked).append(' ').append(ev.actionIndex).append(' ').append(ev.pointerCount)
        for (i in 0 until ev.pointerCount) {
            sb.append(' ').append(ev.getPointerId(i)).append(' ')
            sb.append(String.format(Locale.ROOT, "%.4f %.4f", (ev.getX(i) / viewW).coerceIn(0f, 1f), (ev.getY(i) / viewH).coerceIn(0f, 1f)))
        }
        h.send("agent_send", vmId, sb.toString())
    }

    override fun sendKey(vmId: String, keycode: Int) {
        val h = helper ?: return
        h.send("agent_send", vmId, "key $keycode 1")
        h.send("agent_send", vmId, "key $keycode 0")
    }

    override suspend fun stop(vmId: String) {
        watchdog?.cancel()
        homeJob?.cancel()
        compileJob?.cancel()
        bridge?.stop()
        clipboard?.stop()
        camera?.stop()
        unfollowBattery()
        locationJob?.cancel()
        // Powered off while still starting (a stuck boot): keep the logs that show where it hung.
        val v = vm
        if (v != null && state.value is VmState.Booting && settings.saveBootLogs) {
            runCatching { collectLogs(v, "Powered off while starting") }
        }
        closeDisplay()
        helper?.let {
            runCatching { it.request("stop", vmId, timeoutMs = 30_000) }
            runCatching { it.request("quit", timeoutMs = 8_000) }
            it.destroy()
        }
        helper = null
        if (app.nestbox.BuildConfig.TAWC_STATS) runCatching { saveStats(vmId) }
        if (state.value !is VmState.Failed) state.value = VmState.Stopped
    }

    override fun state(vmId: String): StateFlow<VmState> = state

    override fun health(vmId: String): Flow<Health> = flow {
        while (true) {
            val ram = ProcUtil.pssBytes(ProcUtil.descendants(android.os.Process.myPid()) + android.os.Process.myPid())
            emit(Health(fps = -1, tempC = host.tempC(), ramBytes = ram, throttled = false))
            delay(5000)
        }
    }.flowOn(Dispatchers.IO) // reads every guest process in /proc: not on the thread that carries input

    override suspend fun reconnect(vm: VmConfig) = state.value is VmState.Running

    /** Measurement builds: the run's tawcroot statistics to /sdcard/Nestbox/logs (read with scripts/read_stats.py). */
    private fun saveStats(vmId: String) {
        val src = File(guestDir(vmId), "rootless/tawcroot-stats")
        if (!src.isFile || src.length() == 0L) return
        val v = vm
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(java.util.Date())
        @Suppress("DEPRECATION")
        val dir = File(android.os.Environment.getExternalStorageDirectory(), "Nestbox/logs").apply { mkdirs() }
        val base = "stats-$vmId-$stamp"
        src.copyTo(File(dir, "$base.bin"), overwrite = true)
        val secs = (android.os.SystemClock.elapsedRealtime() - startedAt) / 1000
        File(dir, "$base.txt").writeText(
            buildString {
                appendLine("seconds=$secs")
                appendLine("rom=${v?.romId}")
                appendLine("preset=${v?.preset}")
                appendLine("res=${v?.res}")
                appendLine("gpu=${settings.gpuAcceleration}")
                appendLine("lowMemory=${settings.lowMemory}")
                appendLine("phone=${host.deviceName} · ${host.socName} · ${host.ramGb} GB · ${host.osVersion}")
                appendLine("app=${app.nestbox.BuildConfig.VERSION_NAME}")
            }
        )
    }

    private fun nativeLib(name: String) = File(context.applicationInfo.nativeLibraryDir, name).path

    companion object {
        /** In the machine's folder once its images are not needed any more (read by the helper too). */
        private const val ID_APPLIED = "nestbox.android_id"
        private const val UNPACKED = "nestbox.unpacked"
        private const val START_FAILED = "nestbox.failed" // the last start did not get to the home screen
        private const val LOG_DIR = "/data/local/nestbox-log"
        private const val RECORD = "cd /; [ \"\$(getprop init.svc.logd)\" = running ] || exit 1; rm -rf $LOG_DIR; mkdir -p $LOG_DIR; chmod 700 $LOG_DIR; " +
            "logcat -b all -v threadtime -f $LOG_DIR/logcat.txt -r 2048 -n 3 </dev/null >/dev/null 2>&1 &"
        private const val RECORD_STOP = "cd /; pkill -f nestbox-lo[g]/logcat; rm -rf $LOG_DIR"
        private val GUEST_LOGS = listOf(
            "guest-logcat.txt" to "logcat -d -b all -v threadtime -t 15000",
            "guest-properties.txt" to "getprop",
            "guest-processes.txt" to "ps -A -o PID,PPID,USER,S,RSS,TIME,NAME",
            "guest-storage.txt" to "df -h; cat /proc/mounts",
            "guest-services.txt" to "service list",
            "guest-screen.txt" to "dumpsys -t 8 SurfaceFlinger; dumpsys -t 5 window displays; dumpsys -t 5 activity activities",
        )
        private const val GPU_FAILED = "gpu_failed_version_" // + ROM id: one ROM's failure must not slow the others
        val KEYS = intArrayOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH)
        private val GMS_PACKAGES = listOf("com.google.android.gms", "com.google.android.gsf", "com.android.vending")
    }
}
