package app.nestbox.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.nestbox.adb.PairState
import app.nestbox.adb.PairingService
import app.nestbox.adb.ProcessLimit
import app.nestbox.engine.BootLogs
import app.nestbox.engine.MachineFiles
import app.nestbox.engine.NoFreeSlotException
import app.nestbox.service.Heartbeat
import app.nestbox.service.VmService
import app.nestbox.xiaomi.XiaomiIntents
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.nestbox.NestboxApp
import app.nestbox.host.HostInfo
import app.nestbox.engine.VmState
import app.nestbox.settings.AppSettings
import app.nestbox.vm.Catalog
import app.nestbox.vm.Snapshot
import app.nestbox.vm.SpoofProfile
import app.nestbox.vm.VmConfig
import app.nestbox.vm.VmStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import app.nestbox.bridge.HostApps
import app.nestbox.bridge.SharedFolder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class WizardDraft(
    val engine: String = Catalog.MODERN,
    val rom: String = "a13gapps",
    /** content:// URI and display name of an imported ROM file. */
    val importUri: String? = null,
    val importName: String? = null,
    val name: String,
    val preset: String,
    val res: String = "720×1600",
    val root: Boolean = true,
    val xposed: Boolean = false,
    /** The Android 13 system has Google built in; off disables it in the guest after boot. */
    val gms: Boolean = true,
    val keepAlive: Boolean = true,
    val shared: Boolean = true,
)

sealed interface UiEvent {
    data object AskNotifications : UiEvent
    /** Storage, to save boot logs and use the shared folder in /sdcard/Nestbox. */
    data object AskStorage : UiEvent
}

/** A phone app; [apks] is the base APK followed by its split APKs. */
data class HostApp(val pkg: String, val name: String, val sizeBytes: Long, val apks: List<File>, val icon: Bitmap?)

data class SharedFile(val icon: String, val name: String, val meta: String)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as NestboxApp
    val host = app.host
    private val repo = app.repo
    private val engine = app.engine

    val vms: StateFlow<List<VmConfig>> = repo.vms
    val settings: StateFlow<AppSettings> = app.settings.settings
    val setupFinished: Boolean get() = app.setup.finished

    /** Setup row key → done. Real checks where HyperOS reports them, the user's word otherwise. */
    private val _setupDone = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val setupDone: StateFlow<Map<String, Boolean>> = _setupDone.asStateFlow()
    val pairState = ProcessLimit.state

    /** One-shot requests to the activity, e.g. the notification permission prompt. */
    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<UiEvent> = _events.asSharedFlow()

    private val _states = MutableStateFlow<Map<String, VmState>>(emptyMap())
    val states: StateFlow<Map<String, VmState>> = _states.asStateFlow()
    private val watched = mutableSetOf<String>()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()
    private var toastJob: Job? = null

    private val _hostTemp = MutableStateFlow(host.tempC())
    val hostTemp: StateFlow<Int> = _hostTemp.asStateFlow()

    // Wizard
    private val _draft = MutableStateFlow(newDraft())
    val draft: StateFlow<WizardDraft> = _draft.asStateFlow()
    val wizardStep = MutableStateFlow(0)

    // Spoof editor
    val spoofDraft = MutableStateFlow(SpoofProfile())

    /** Machine whose display should open, set by a notification tap. */
    val openVm = MutableStateFlow<String?>(null)

    // Running screen
    val floating = MutableStateFlow(false)
    val ballOpen = MutableStateFlow(false)

    // Transfer
    val transferTab = MutableStateFlow("apps")
    private val _hostApps = MutableStateFlow<List<HostApp>>(emptyList())
    val hostApps: StateFlow<List<HostApp>> = _hostApps.asStateFlow()
    private val _copied = MutableStateFlow<Set<String>>(emptySet())
    val copied: StateFlow<Set<String>> = _copied.asStateFlow()

    fun toggleClipboard() {
        app.settings.update { it.copy(clipboardSync = !it.clipboardSync) }
        repo.vms.value.forEach { engine.setClipboard(it.id, app.settings.settings.value.clipboardSync) }
    }

    private val _sharedFiles = MutableStateFlow<List<SharedFile>>(emptyList())
    /** The newest files in the shared folder (/sdcard/Nestbox). */
    val sharedFiles: StateFlow<List<SharedFile>> = _sharedFiles.asStateFlow()

    /** Real memory (PSS) per machine, from the engines' health reports. */
    private val _ram = MutableStateFlow<Map<String, Long>>(emptyMap())
    val ram: StateFlow<Map<String, Long>> = _ram.asStateFlow()

    init {
        refreshSetup()
        viewModelScope.launch {
            repo.vms.collect { list -> list.forEach { watch(it.id) } }
        }
        viewModelScope.launch {
            while (true) {
                _hostTemp.value = host.tempC()
                delay(3000)
            }
        }
        // Machines that were running when the app last closed: reattach, or learn HyperOS killed them.
        repo.vms.value.filter { it.lastStatus == VmStatus.Running }.forEach { vm ->
            viewModelScope.launch { engine.reconnect(vm) }
        }
        viewModelScope.launch {
            ProcessLimit.state.collect { if (it == PairState.Done) refreshSetup() }
        }
    }

    private fun watch(id: String) {
        if (!watched.add(id)) return
        viewModelScope.launch {
            // Only while a screen shows it: the machine reads all its processes for each report.
            _ram.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { shown ->
                if (shown) engine.health(id).collect { h -> _ram.update { it + (id to h.ramBytes) } }
            }
        }
        viewModelScope.launch {
            engine.state(id).collect { st ->
                _states.update { it + (id to st) }
                when (st) {
                    VmState.Running -> repo.update(id) { it.copy(lastStatus = VmStatus.Running, lastSeenMs = null) }
                    is VmState.Killed -> {
                        // Once per time it was closed: the app reports it again whenever it is opened
                        val news = repo.get(id)?.lastStatus == VmStatus.Running
                        repo.update(id) {
                            it.copy(lastStatus = VmStatus.Killed, lastSeenMs = st.lastSeenMs ?: it.lastSeenMs ?: System.currentTimeMillis())
                        }
                        if (news && settings.value.saveBootLogs) viewModelScope.launch {
                            delay(2000) // Android writes down why a little later
                            closedLogs[id] = savedLogs(id, "The phone closed the machine") ?: return@launch
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    /** The logs saved when the phone closed a machine: they are not there to collect twice. */
    private val closedLogs = HashMap<String, File>()

    /** The logs of a machine that is off: what the phone knows and what the machine left behind. */
    private suspend fun savedLogs(id: String, message: String): File? = withContext(Dispatchers.IO) {
        val v = repo.get(id) ?: return@withContext null
        BootLogs.run { save(app, v.name, phoneTexts(app, v, message), machineFiles(app, v)) }?.let(::File)
    }

    /** Collects a machine's logs, or takes those of its last failure, and opens the phone's share sheet. */
    fun shareLogs(id: String) {
        showToast("Collecting logs…")
        viewModelScope.launch {
            val st = states.value[id]
            val dir = when {
                st is VmState.Failed && st.logsDir != null -> File(st.logsDir)
                st is VmState.Running || st is VmState.Booting -> engine.saveLogs(id).getOrNull() ?: savedLogs(id, "The machine did not answer")
                st is VmState.Killed -> closedLogs[id] ?: savedLogs(id, "The phone closed the machine")
                else -> savedLogs(id, "Asked for while the machine was off")
            } ?: return@launch showToast("Could not save the logs")
            runCatching {
                val zip = withContext(Dispatchers.IO) { BootLogs.zip(app, dir) }
                val uri = androidx.core.content.FileProvider.getUriForFile(app, app.packageName + ".files", zip)
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("application/zip")
                    .putExtra(android.content.Intent.EXTRA_STREAM, uri).putExtra(android.content.Intent.EXTRA_SUBJECT, zip.name)
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = android.content.ClipData.newRawUri(zip.name, uri)
                app.startActivity(android.content.Intent.createChooser(send, "Send logs").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { showToast("Could not send the logs: ${it.message}") }
        }
    }

    fun status(vm: VmConfig): VmStatus = when (_states.value[vm.id]) {
        is VmState.Booting -> VmStatus.Booting
        VmState.Running -> VmStatus.Running
        is VmState.Killed -> VmStatus.Killed
        else -> if (vm.lastStatus == VmStatus.Killed) VmStatus.Killed else VmStatus.Stopped
    }

    fun health(id: String) = engine.health(id)

    /** Real engines draw into a SurfaceView; the demo engine (emulators) has no guest display. */
    val hasGuestDisplay: Boolean get() = HostInfo.realEngines

    fun attachSurface(id: String, surface: android.view.Surface?, w: Int, h: Int) = engine.attachSurface(id, surface, w, h)
    fun sendInput(id: String, ev: android.view.MotionEvent) = engine.sendInput(id, ev)
    fun sendKey(id: String, keycode: Int) = engine.sendKey(id, keycode)
    fun setVisible(id: String, visible: Boolean) {
        if (visible) hideJob?.cancel()
        engine.setVisible(id, visible)
    }

    private var hideJob: Job? = null

    /**
     * The machine's screen is going away: keeps its picture for the card, then hides the machine.
     * [copy] is what the phone could copy from the display. With GPU acceleration the frames are on
     * a layer the phone does not copy, so it is missing or black and the guest takes the picture.
     */
    fun minimized(id: String, copy: Bitmap?) {
        if (copy != null && !isBlack(copy)) {
            saveLastFrame(id, copy)
            engine.setVisible(id, false)
            return
        }
        copy?.recycle()
        hideJob?.cancel()
        hideJob = viewModelScope.launch {
            if (states.value[id] == VmState.Running) withContext(Dispatchers.IO) {
                engine.screenshot(id).onSuccess { f ->
                    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }
                    android.graphics.BitmapFactory.decodeFile(f.path, opts)?.let { saveLastFrame(id, it) }
                    f.delete()
                }.onFailure { android.util.Log.w("NestBox", "No card picture: ${it.message}") }
            }
            // Last: the Battery preset pauses the guest here. Opening the machine again cancels this.
            engine.setVisible(id, false)
        }
    }

    private fun isBlack(bmp: Bitmap): Boolean {
        for (y in 0 until 24) for (x in 0 until 24) {
            val p = bmp.getPixel(x * (bmp.width - 1) / 23, y * (bmp.height - 1) / 23)
            if ((p and 0xF8F8F8) != 0) return false
        }
        return true
    }

    /** When each machine's last frame was saved; the machine card reloads its picture on change. */
    private val _frames = MutableStateFlow<Map<String, Long>>(emptyMap())
    val frames: StateFlow<Map<String, Long>> = _frames.asStateFlow()

    fun lastFrameFile(id: String) = File(app.filesDir, "vms/$id/last.jpg")

    /** Keeps the guest's screen at minimize time for the machine card (VMOS-style). */
    private fun saveLastFrame(id: String, bmp: Bitmap) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val f = lastFrameFile(id)
                f.parentFile?.mkdirs()
                val tmp = File(f.path + ".tmp")
                tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                tmp.renameTo(f)
                _frames.update { it + (id to System.currentTimeMillis()) }
            }
            bmp.recycle()
        }
    }

    /** True once: the first time a guest fills the screen, to explain the minimize gesture. */
    fun firstFullScreen(): Boolean {
        val p = app.getSharedPreferences("hints", android.content.Context.MODE_PRIVATE)
        if (p.getBoolean("three_finger", false)) return false
        p.edit().putBoolean("three_finger", true).apply()
        return true
    }

    fun showToast(text: String) {
        toastJob?.cancel()
        _toast.value = text
        toastJob = viewModelScope.launch {
            delay(2200)
            _toast.value = null
        }
    }

    // ---- Setup
    /** Re-reads every check; the setup screen calls this each time it comes back into view. */
    fun refreshSetup() {
        app.setup.refresh()
        val flags = app.setup.done.value
        val c = app.checks
        _setupDone.value = mapOf(
            "autostart" to (c.autostart() ?: (flags["autostart"] == true)),
            "battery" to c.battery(),
            "recents" to (flags["recents"] == true),
            "popup" to c.popup(),
            "processes" to (flags["processes"] == true),
            "gameturbo" to (flags["gameturbo"] == true),
        )
    }

    /** Opens the HyperOS screen for a setup row. Rows the phone cannot report count as done once opened. */
    fun openFix(key: String) {
        when (key) {
            "autostart" -> {
                XiaomiIntents.autostart(app)
                if (app.checks.autostart() == null) app.setup.mark("autostart")
            }
            "battery" -> XiaomiIntents.battery(app)
            "popup" -> XiaomiIntents.popup(app)
            "gameturbo" -> XiaomiIntents.gameTurbo(app)
        }
    }

    /** The user confirmed a step Nestbox cannot check (Lock in Recents). */
    fun confirmFix(key: String) {
        app.setup.mark(key)
        refreshSetup()
    }

    /** Starts pairing with Wireless debugging and opens its settings screen. */
    fun startPairing() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) _events.tryEmit(UiEvent.AskNotifications)
        if (ProcessLimit.state.value !is PairState.Working) ProcessLimit.reset()
        PairingService.start(app)
        XiaomiIntents.wirelessDebugging(app)
    }

    fun submitPairingCode(code: String) {
        viewModelScope.launch { ProcessLimit.pairAndFix(app, code) }
    }

    fun finishSetup() {
        app.setup.finished = true
    }

    // ---- Settings
    fun updateSettings(change: (AppSettings) -> AppSettings) = app.settings.update(change)

    // ---- Machines
    fun start(id: String) {
        val vm = repo.get(id) ?: return
        floating.value = false
        ballOpen.value = false
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) _events.tryEmit(UiEvent.AskNotifications)
        if (app.settings.settings.value.saveBootLogs &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) _events.tryEmit(UiEvent.AskStorage)
        val wasKilled = status(vm) == VmStatus.Killed
        viewModelScope.launch {
            try {
                engine.start(vm, null)
                if (wasKilled) showToast("Resumed from last saved state")
            } catch (_: NoFreeSlotException) {
                showToast("Stop a machine first · ${VmService.SLOTS} can run at once")
            }
        }
    }

    fun stop(id: String) {
        viewModelScope.launch {
            engine.stop(id)
            repo.update(id) { it.copy(lastStatus = VmStatus.Stopped) }
        }
    }

    /** The engine's failure for this machine, if its last start failed. */
    fun failure(id: String): VmState.Failed? = _states.value[id] as? VmState.Failed

    /** Stops the machine if needed, then erases it and everything in it. */
    fun deleteMachine(id: String, done: () -> Unit) {
        val vm = repo.get(id) ?: return
        viewModelScope.launch {
            val st = status(vm)
            if (st == VmStatus.Running || st == VmStatus.Booting) engine.stop(id)
            withContext(Dispatchers.IO) {
                repeat(10) { if (Heartbeat.read(app, id)?.fresh() == true && Heartbeat.read(app, id)?.stopped == false) delay(500) }
                MachineFiles.delete(app, id)
            }
            repo.remove(id)
            showToast("${vm.name} deleted")
            done()
        }
    }

    fun toggle(id: String, key: String) {
        val vm = repo.get(id) ?: return
        repo.update(id) {
            when (key) {
                "root" -> it.copy(root = !it.root)
                "xposed" -> it.copy(xposed = !it.xposed)
                "gms" -> it.copy(gms = !it.gms)
                else -> it.copy(keepAlive = !it.keepAlive)
            }
        }
        if (status(vm) == VmStatus.Running && key != "keepAlive") showToast("Applies on next restart")
    }

    /** Preset (cores, memory cap, fps) and resolution are read when the machine starts. */
    fun setPreset(id: String, preset: String) = changeHardware(id) { it.copy(preset = preset) }

    fun setResolution(id: String, res: String) = changeHardware(id) { it.copy(res = res) }

    private fun changeHardware(id: String, change: (VmConfig) -> VmConfig) {
        val vm = repo.get(id) ?: return
        val next = change(vm)
        if (next == vm) return
        repo.update(id) { change(it) }
        val st = status(vm)
        if (st == VmStatus.Running || st == VmStatus.Booting) showToast("Applies on next restart")
    }

    fun takeSnapshot(id: String) {
        val vm = repo.get(id) ?: return
        val time = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        val size = "%.1f GB".format(Locale.US, 1.2 + Catalog.preset(vm.preset).ramGb * 0.3)
        repo.update(id) { it.copy(snapshots = listOf(Snapshot("Snapshot " + (it.snapshots.size + 1), "Today · $time", size)) + it.snapshots) }
        showToast("Snapshot saved")
    }

    fun copyAdb() {
        val cm = app.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("adb", "adb connect 127.0.0.1:5555"))
        showToast("adb connect 127.0.0.1:5555 copied")
    }

    fun openWeb(url: String) {
        runCatching { app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { showToast("No browser to open $url") }
    }

    /**
     * Google's own way to use the Play Store on a device it did not certify: its owner registers the
     * Google services ID on google.com/android/uncertified. The ID is in the machine's gservices.db.
     */
    fun registerWithGoogle(id: String) {
        viewModelScope.launch {
            val gsf = withContext(Dispatchers.IO) { runCatching { googleId(id) }.getOrNull() }
            if (gsf == null) return@launch showToast("Start the machine and give Google services a minute first")
            app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Google services ID", gsf))
            showToast("ID $gsf copied: paste it on Google's page")
            delay(1500)
            openWeb("https://www.google.com/android/uncertified")
        }
    }

    private fun googleId(id: String): String? {
        val db = File(app.filesDir, "vms/$id/guest/rootless/data/data/com.google.android.gsf/databases/gservices.db")
        if (!db.isFile) return null
        // A copy: the machine may be writing to it
        val copy = File(app.cacheDir, "gservices.db")
        val parts = listOf("", "-wal")
        try {
            for (p in parts) File(db.path + p).takeIf { it.isFile }?.copyTo(File(copy.path + p), overwrite = true)
            return android.database.sqlite.SQLiteDatabase.openDatabase(copy.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { d ->
                d.rawQuery("SELECT value FROM main WHERE name='android_id'", null).use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }?.takeIf { it.isNotBlank() && it != "0" }
        } finally {
            android.database.sqlite.SQLiteDatabase.deleteDatabase(copy)
        }
    }

    // ---- Wizard
    private fun newDraft() = WizardDraft(name = "Machine " + (repo.vms.value.size + 1), preset = app.settings.settings.value.defaultPreset)

    fun setDraftImport(uri: Uri) {
        runCatching { app.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val name = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
        _draft.update { it.copy(importUri = uri.toString(), importName = name ?: "chosen file") }
    }

    fun resetWizard() {
        _draft.value = newDraft()
        wizardStep.value = 0
    }

    fun editDraft(change: (WizardDraft) -> WizardDraft) = _draft.update(change)

    /** Creates the machine and starts it. Returns the new id. */
    fun createFromDraft(): String {
        val d = _draft.value
        val vm = VmConfig(
            id = repo.newId(), name = d.name.ifBlank { "Machine" }, engine = d.engine, romId = d.rom,
            importUri = d.importUri, preset = d.preset, res = d.res,
            root = d.root, xposed = d.xposed,
            // A system without Google (Android 16 Lite) has nothing to switch.
            gms = d.gms && (Catalog.rom(d.rom).gms || Catalog.rom(d.rom).source == Catalog.Source.Import), keepAlive = d.keepAlive, shared = d.shared,
        )
        repo.add(vm)
        start(vm.id)
        return vm.id
    }

    // ---- Spoof
    fun openSpoof(id: String) {
        spoofDraft.value = repo.get(id)?.spoof ?: SpoofProfile()
    }

    fun applySpoof(id: String) {
        val p = spoofDraft.value
        val place = Catalog.place(p.place)
        val profile = p.copy(lat = place.lat, lng = place.lng)
        val before = repo.get(id)?.spoof
        repo.update(id) { it.copy(spoof = profile) }
        // A running machine takes the region and location now; device identity at its next start.
        val vm = repo.get(id) ?: return
        val restart = before == null || before.device != profile.device || before.androidId != profile.androidId || before.mac != profile.mac || before.ip != profile.ip || before.serial != profile.serial
        if (status(vm) != VmStatus.Running) return showToast("Profile saved · applies when the machine starts")
        viewModelScope.launch {
            engine.applySpoof(id, profile)
                .onSuccess {
                    showToast(if (restart) "Region and location applied · restart the machine for its new identity" else "Profile applied · reopen apps to refresh")
                }
                .onFailure { showToast("Could not apply the profile" + reason(it)) }
        }
    }

    /** Reads the shared folder (machines see it live as /sdcard/Host). */
    fun refreshShared(@Suppress("UNUSED_PARAMETER") vmId: String) {
        viewModelScope.launch { _sharedFiles.value = listShared() }
    }

    private suspend fun listShared(): List<SharedFile> = withContext(Dispatchers.IO) {
        val root = SharedFolder.hostDir()
        val day = SimpleDateFormat("MMM d", Locale.US)
        SharedFolder.hostFiles().sortedByDescending { it.mtimeSec }.take(12).map { e ->
            val ext = e.path.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val icon = when (ext) {
                "png", "jpg", "jpeg", "webp", "gif", "heic" -> "image"
                "zip", "apk", "7z", "rar", "gz", "tar" -> "zip"
                else -> "text"
            }
            val size = File(root, e.path).length().let { b ->
                if (b >= 1_000_000) String.format(Locale.US, "%.1f MB", b / 1e6) else "${(b + 999) / 1000} KB"
            }
            val ms = e.mtimeSec * 1000
            val diffDays = ((System.currentTimeMillis() - ms) / 86_400_000L)
            val whenText = when (diffDays) { 0L -> "today"; 1L -> "yesterday"; else -> day.format(Date(ms)) }
            SharedFile(icon, e.path, "$size · $whenText")
        }
    }

    private fun reason(e: Throwable) = e.message?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()

    fun toggleJoystick(id: String) = repo.update(id) { it.copy(spoof = it.spoof.copy(joystick = !it.spoof.joystick)) }

    // ---- Transfer
    fun loadHostApps() {
        if (_hostApps.value.isNotEmpty()) return
        viewModelScope.launch {
            _hostApps.value = withContext(Dispatchers.IO) {
                val pm = app.packageManager
                HostApps.list(app)
                    .map { ai ->
                        val files = HostApps.files(ai)
                        HostApp(
                            ai.packageName, pm.getApplicationLabel(ai).toString(), files.sumOf { it.length() },
                            files, runCatching { pm.getApplicationIcon(ai).toBitmap(96, 96) }.getOrNull(),
                        )
                    }
                    .sortedBy { it.name.lowercase() }
            }
        }
    }

    fun copyApp(vmId: String, a: HostApp) {
        val key = vmId + a.pkg
        if (key in _copied.value) return
        val vmName = repo.get(vmId)?.name ?: return
        viewModelScope.launch {
            engine.installApk(vmId, a.apks).onSuccess {
                _copied.update { it + key }
                showToast("${a.name} installed in $vmName")
            }.onFailure { showToast("Could not install ${a.name}" + reason(it)) }
        }
    }

    fun installApkFrom(vmId: String, uri: Uri) {
        val vmName = repo.get(vmId)?.name ?: return
        viewModelScope.launch {
            val (file, name) = withContext(Dispatchers.IO) {
                val cr = app.contentResolver
                val name = cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                } ?: "app.apk"
                val out = File(app.cacheDir, "install.apk")
                cr.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it) } }
                out to name.removeSuffix(".apk")
            }
            engine.installApk(vmId, listOf(file))
                .onSuccess { showToast("$name installed in $vmName") }
                .onFailure { showToast("Could not install $name" + reason(it)) }
            withContext(Dispatchers.IO) { file.delete() }
        }
    }
}
