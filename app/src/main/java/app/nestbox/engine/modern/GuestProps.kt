package app.nestbox.engine.modern

import android.system.Os
import app.nestbox.bridge.SharedFolder
import app.nestbox.bridge.Spoof
import app.nestbox.vm.VmConfig
import java.io.File

/**
 * Nestbox's own system properties for a Modern (Android 13) guest, kept in a marked block at the
 * end of the guest's /product/etc/build.prop. The product partition loads last and Wayondroid's
 * prep step does not rewrite it, so the block survives boots and wins over earlier values.
 */
object GuestProps {
    private const val BEGIN = "# nestbox-begin"
    private const val END = "# nestbox-end"

    /** Android Go mode plus smaller app heaps and lighter app compilation. */
    private val LOW_MEMORY = listOf(
        "ro.config.low_ram=true",
        "dalvik.vm.heapstartsize=4m",
        "dalvik.vm.heapgrowthlimit=128m",
        "dalvik.vm.heapsize=256m",
        "dalvik.vm.heapminfree=512k",
        "dalvik.vm.heapmaxfree=8m",
        "dalvik.vm.dex2oat-threads=2",
        "dalvik.vm.boot-dex2oat-threads=2",
        "dalvik.vm.dex2oat-Xmx=256m",
        "ro.config.max_starting_bg=2",
    )

    /** Run in the guest once it has booted (ActivityManager reads these live). */
    val RUNTIME_COMMANDS = listOf(
        listOf("device_config", "put", "activity_manager", "max_cached_processes", "8"),
        listOf("device_config", "put", "activity_manager", "max_phantom_processes", "2147483647"),
    )

    /** Low memory mode off: device_config keeps values across boots, so the cached-app cap is dropped. */
    val RUNTIME_COMMANDS_FULL = listOf(
        listOf("device_config", "delete", "activity_manager", "max_cached_processes"),
        listOf("device_config", "put", "activity_manager", "max_phantom_processes", "2147483647"),
    )

    /**
     * Run once per machine after its first boot, so later changes in the guest stick:
     * animations at half speed, apps a container has no use for disabled (not deleted, so
     * Settings > Apps can enable them again). A machine tuned by an older version only gets
     * [TUNE_SHELL]: the user may have changed the rest since.
     */
    const val TUNED_VERSION = "11"
    val TUNE_SHELL: String = (
        // "NestBox 16", unless the user named the machine's phone already
        listOf("case \"${"$"}(settings get global device_name)\" in null|*[Ww]ay[Dd]roid*|\"${"$"}(getprop ro.product.model)\") " +
            "settings put global device_name \"NestBox ${"$"}(getprop ro.build.version.release)\";; esac") +
            // 0.8.6 and older had no camera and switched its app off
            "pm enable org.lineageos.aperture >/dev/null 2>&1" +
            // LineageOS's contributors (the NestBox app has the entry now) and its first-start notice
            "pm disable org.lineageos.lineageparts/org.lineageos.lineageparts.contributors.ContributorsCloudFragment >/dev/null 2>&1" +
            "settings --lineage put system trust_interface_hinted 1 >/dev/null 2>&1" +
            // The owner in Settings. 10 and 13 have no command for it: IUserManager.setUserName by number
            ("case ${"$"}(getprop ro.build.version.sdk) in 29) service call user 12 i32 0 s16 NestBox;; " +
                "33) service call user 13 i32 0 s16 NestBox;; *) pm rename-user 0 NestBox;; esac >/dev/null 2>&1") +
            // Straight to the home screen until the user sets a lock
            "locksettings set-disabled true >/dev/null 2>&1" +
            // "Setup finished", which Google's setup screens did on Android 10
            "settings put secure user_setup_complete 1" +
            "settings put global device_provisioned 1" +
            // Google offers a Pixel its next Android version, which a machine can't install; Play services
            // tried it on Android 10 about 60 times a second. Its own override: no address, no update.
            ("am broadcast -a com.google.gservices.intent.action.GSERVICES_OVERRIDE " +
            "-n 'com.google.android.gsf/.gservices.GservicesProvider${"$"}OverrideReceiver' --es update_url '' >/dev/null 2>&1") +
            // Android 10's Play services rate open Wi-Fi networks, and here they log that without end: with
            // the system answering, over a whole core. -1 is Android's own "never"; the loop ends with its process.
            ("[ \"${"$"}(getprop ro.build.version.sdk)\" != 29 ] || { settings put global network_recommendations_enabled -1; " +
            "kill ${"$"}(pidof com.google.android.gms.persistent); } >/dev/null 2>&1") +
            // The rest is a convenience, but without "setup finished" apps can't be left with Home. Android writes
            // settings down some seconds later: a machine closed before that does all this again at its next start.
            ("sleep 4; [ \"${"$"}(settings get global device_provisioned)${"$"}(settings get secure user_setup_complete)\" = 11 ]")
        ).joinToString("; ")
    val FIRST_BOOT_SHELL: String get() = (
        listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
            .map { "settings put global $it 0.5" } +
            listOf(
                "org.lineageos.updater", "org.lineageos.recorder", "org.lineageos.etar", "org.lineageos.eleven",
                "com.android.egg", "com.android.traceur", "com.android.dreams.basic",
                "com.android.dreams.phototable", "com.android.wallpaper.livepicker", "com.android.bips",
                "com.android.bookmarkprovider", "com.android.emergency",
            ).map { "pm disable-user --user 0 $it >/dev/null 2>&1" } + TUNE_SHELL
        ).joinToString("; ")

    /**
     * One compile pass per machine, so apps stop starting interpreted. It takes minutes, so it is
     * its own command: started from the shell line above it held that one's output open, which
     * then counted as failed and ran again, compile pass included, after every boot.
     */
    const val COMPILE = "cmd package bg-dexopt-job >/dev/null 2>&1"

    fun release(sdk: Int) = when (sdk) { 29 -> "10"; 30 -> "11"; 31, 32 -> "12"; 33 -> "13"; 34 -> "14"; 35 -> "15"; 36 -> "16"; else -> "17" }

    /**
     * The machine's overlay, applied before every boot (the first one included) by NestBox's build
     * of the rootless helper (scripts/patch_helper.py):
     * - nestbox.prop: system properties (low memory mode, the ROM's tuning, spoofing)
     * - nestbox.remove: guest paths to delete (bloat apps; su when root is off)
     * - nestbox.files/: files copied into the guest with their modes (su, nb-runas)
     * - nestbox.shared: the phone folder mounted at the guest's /sdcard/Host
     */
    fun writeOverlay(
        guest: File, rom: app.nestbox.vm.Catalog.Rom, lowMemory: Boolean, vm: VmConfig, libDir: String,
        assets: android.content.res.AssetManager, cameras: String,
    ) {
        guest.mkdirs()
        val props = (if (lowMemory) LOW_MEMORY else emptyList()) + rom.props + Spoof.bootProps(vm.spoof, rom.sdk) +
            Spoof.serial(vm.id, vm.spoof).let { listOf("ro.serialno=$it", "ro.boot.serialno=$it") } +
            // Recording video: the ROMs lack the old codec service it would use
            "debug.stagefright.c2inputsurface=-1" +
            "ro.debuggable=0" // as on a sold phone; apps take 1 for a rooted one
        File(guest, "nestbox.prop").writeText(props.joinToString(NL, postfix = NL))
        // Not unpacked yet: a new machine, which gets the short app list for good
        val slim = File(guest, "nestbox.slim")
        if (!File(guest, "rootless/rootfs").exists()) {
            slim.writeText("1")
            File(guest, SETUP_PENDING).writeText("1")
        }
        // Its updater would replace system files the machine does not boot from
        val remove = rom.remove + "/system/system_ext/priv-app/WaydroidUpdater" + (if (slim.isFile) app.nestbox.vm.Catalog.SLIM_NEW else emptyList()) +
            (if (vm.root) emptyList() else listOf(SU, ROOT_APP)) +
            BLUETOOTH + "/system/product/app/Magisk" // preloaded by a development build; it has no boot image to work with here
        File(guest, "nestbox.remove").writeText(remove.joinToString(NL, postfix = NL))
        File(guest, "nestbox.net").writeText(Spoof.netConfig(vm.id, vm.spoof))
        // Left by older versions
        File(guest, "nestbox.compat-q").delete()

        val files = File(guest, "nestbox.files")
        files.deleteRecursively()
        // assets/guest/common/ mirrors the guest: the preloaded apps (scripts/build_guest_home.sh,
        // fetch_preload.py). sdk<API level>/ and <rom id>/ hold what those ROMs need on top.
        for (dir in listOf("guest/common", "guest/sdk${rom.sdk}", "guest/${rom.id}")) {
            if (assets.list(dir).orEmpty().isNotEmpty()) copyAssetTree(assets, dir, files)
        }
        // For the camera driver (scripts/guest_camera): what this phone has. Its interface is Android 13's
        if (rom.sdk >= 33) File(files, "system/etc/nestbox-cameras").apply { parentFile?.mkdirs() }.writeText(cameras)
        else for (f in CAMERA_DRIVER) File(files, f).delete()
        // Android 17 plays no video or sound without it (never opened, only looked for)
        if (rom.sdk >= 37) File(files, "dev/ion").apply { parentFile?.mkdirs() }.writeText("")
        if (!vm.root) File(files, ROOT_APP.removePrefix("/")).deleteRecursively()
        val nbsu = File(libDir, "libnbsu.so")
        if (nbsu.isFile) {
            // nb-runas lets NestBox's own root commands run as another user (location as shell).
            install(nbsu, File(files, "system/bin/nb-runas"), 0b111_101_101)          // 0755
            // tawcroot honours the setuid bit: su makes its caller root inside the guest only.
            if (vm.root) install(nbsu, File(files, SU.removePrefix("/")), 0b100_111_101_101) // 04755
        }

        val shared = File(guest, "nestbox.shared")
        if (vm.shared) {
            val host = SharedFolder.hostDir()
            if (host.isDirectory || host.mkdirs()) shared.writeText(host.absolutePath + NL) else shared.delete()
        } else shared.delete()
    }

    private const val SU = "/system/xbin/su"
    /** The root manager (scripts/guest_root), only beside su. */
    private const val ROOT_APP = "/system/product/app/NestBoxRoot"
    private val CAMERA_DRIVER = listOf(
        "system/bin/nestbox-camera", "system/etc/init/nestbox-camera.rc", "vendor/etc/vintf/manifest/nestbox-camera.xml",
    )
    private const val NL = "\n"

    /** In a new machine's folder until its setup screen (scripts/guest_home, Setup) is finished. */
    const val SETUP_PENDING = "nestbox.setup"

    /**
     * A machine has no Bluetooth: the images only simulate it. The feature itself is
     * switched off by assets/guest/common/system/etc/permissions/nestbox.xml.
     */
    private val BLUETOOTH = listOf(
        "/vendor/bin/hw/android.hardware.bluetooth@1.1-service.sim",
        "/vendor/etc/init/android.hardware.bluetooth@1.1-service.sim.rc",
    )

    /** Copies an asset folder into [dst]; files under a bin/ folder get 0755, others 0644. */
    private fun copyAssetTree(assets: android.content.res.AssetManager, path: String, dst: File) {
        val children = assets.list(path).orEmpty()
        if (children.isEmpty()) {
            dst.parentFile?.mkdirs()
            assets.open(path).use { i -> dst.outputStream().use { i.copyTo(it) } }
            Os.chmod(dst.path, if ("/bin/" in path) 0b111_101_101 else 0b110_100_100)
            return
        }
        for (c in children) copyAssetTree(assets, "$path/$c", File(dst, c))
    }

    private fun install(src: File, dst: File, mode: Int) {
        dst.parentFile?.mkdirs()
        src.copyTo(dst, overwrite = true)
        Os.chmod(dst.path, mode)
    }

    /** Writes or removes the block. Returns false when the rootfs is not extracted yet. */
    fun apply(rootfs: File, lowMemory: Boolean): Boolean {
        if (!File(rootfs, "system/bin/init").exists()) return false
        val prop = resolve(rootfs, "/product/etc/build.prop") ?: return false
        val old = if (prop.isFile) prop.readText() else ""
        val kept = old.replace(Regex("(?s)\\n?$BEGIN.*?$END\\n?"), "\n").trimEnd()
        val block = if (lowMemory) "\n$BEGIN\n" + LOW_MEMORY.joinToString("\n") + "\n$END\n" else "\n"
        val text = kept + block
        if (text != old) {
            prop.parentFile?.mkdirs()
            prop.writeText(text)
        }
        return true
    }

    /** Resolves a guest path inside [rootfs], following guest symlinks (e.g. /product → /system/product). */
    private fun resolve(rootfs: File, guestPath: String, depth: Int = 0): File? {
        if (depth > 8) return null
        var cur = rootfs
        val parts = guestPath.trim('/').split('/')
        for ((i, part) in parts.withIndex()) {
            val next = File(cur, part)
            val target = runCatching { Os.readlink(next.path) }.getOrNull()
            if (target != null) {
                val rest = parts.drop(i + 1).joinToString("/")
                val guestTarget = if (target.startsWith("/")) target
                else "/" + cur.relativeTo(rootfs).path.replace('\\', '/') + "/" + target
                return resolve(rootfs, "$guestTarget/$rest".replace("//", "/"), depth + 1)
            }
            cur = next
        }
        return cur
    }
}
