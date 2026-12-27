package app.nestbox.engine.modern

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.FileObserver
import android.os.PersistableBundle
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * One clipboard for the phone and a machine, text only. The machine's side is a small program of
 * scripts/guest_home (Clipboard.java, which describes the files); it runs as the guest's shell user
 * (assets/guest/common/system/etc/init/nestbox-clipboard.rc).
 *
 * Android shows the phone's clipboard only to the app on screen. So what is copied elsewhere on the
 * phone goes over when the machine is shown again, and only then: the text is read when its
 * time stamp is new, since reading it makes Android tell the user.
 */
class ClipboardSync(
    private val context: Context,
    private val scope: CoroutineScope,
    /** The machine's /data. */
    data: File,
    /** Android 10: the system itself needs the program for copy and paste, so init starts it and it stays. */
    private val keepProgram: Boolean,
    private val shell: suspend (String, Long) -> String,
) {
    private val dir = File(data, "local/tmp/.nestbox-clipboard")
    private val phone = context.getSystemService(ClipboardManager::class.java)
    private var observer: FileObserver? = null
    private var startJob: Job? = null
    private var shownJob: Job? = null
    private var shown = false
    private var ready = false
    private var last: String? = null
    private var stamp = 0L
    private val copied = ClipboardManager.OnPrimaryClipChangedListener { if (shown) toMachine() }

    fun start() {
        if (startJob != null) return
        phone.addPrimaryClipChangedListener(copied)
        startJob = scope.launch {
            listOf("ready", "stop", "machine").forEach { File(dir, it).delete() }
            runCatching { shell(START, 15_000) }
            repeat(100) {
                if (it % 10 == 5) send("hello") // it may have been running already
                if (File(dir, "ready").isFile) {
                    ready = true
                    watchMachine()
                    if (shown) shown(true)
                    return@launch
                }
                delay(200)
            }
            Log.w("NestBox", "The machine's clipboard program did not start")
        }
    }

    fun stop() {
        phone.removePrimaryClipChangedListener(copied)
        observer?.stopWatching()
        observer = null
        startJob?.cancel()
        startJob = null
        shownJob?.cancel()
        ready = false
    }

    /** Switched off while the machine runs: its program goes too. */
    fun stopProgram() {
        stop()
        if (keepProgram) return
        scope.launch {
            // First init must know that it is meant to end, or it starts it again
            runCatching {
                shell(STOP, 10_000)
                send("stop")
            }
        }
    }

    private fun send(name: String) = runCatching { File(dir, "$name.tmp").apply { writeText("") }.renameTo(File(dir, name)) }

    /** The machine came on screen or left it. */
    fun shown(on: Boolean) {
        shown = on
        shownJob?.cancel()
        if (!on || !ready) return
        shownJob = scope.launch {
            // Its window gets the focus a moment later, and with it the clipboard
            repeat(10) {
                if (toMachine()) return@launch
                delay(300)
            }
        }
    }

    /** False when the phone's clipboard is empty or not ours to see yet. */
    @Synchronized
    private fun toMachine(): Boolean {
        if (!ready) return false
        val d = runCatching { phone.primaryClipDescription }.getOrNull() ?: return false
        if (d.timestamp == stamp) return true
        val text = runCatching { phone.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString() }.getOrNull()
        stamp = d.timestamp
        if (text.isNullOrEmpty() || text.length > MAX || text == last) return true
        last = text
        runCatching {
            val tmp = File(dir, "phone.tmp")
            tmp.writeText((if (d.extras?.getBoolean(SENSITIVE) == true) "secret" else "") + "\n" + text)
            tmp.setReadable(true, false)
            tmp.renameTo(File(dir, "phone"))
        }.onFailure { Log.w("NestBox", "Clipboard to the machine: $it") }
        return true
    }

    private fun watchMachine() {
        @Suppress("DEPRECATION") // the File one needs Android 10
        observer = object : FileObserver(dir.path, MOVED_TO) {
            override fun onEvent(event: Int, name: String?) {
                if (name == "machine") fromMachine()
            }
        }.also { it.startWatching() }
        fromMachine()
    }

    @Synchronized
    private fun fromMachine() {
        val f = File(dir, "machine")
        val s = runCatching { f.readText() }.getOrNull() ?: return
        f.delete()
        val text = s.substringAfter('\n', "")
        // Only what is copied in the machine the user is looking at
        if (!shown || text.isEmpty() || text == last) return
        last = text
        val clip = ClipData.newPlainText(null, text)
        if (s.startsWith("secret\n")) clip.description.extras = PersistableBundle().apply { putBoolean(SENSITIVE, true) }
        runCatching { phone.setPrimaryClip(clip) }.onFailure { Log.w("NestBox", "Clipboard to the phone: $it") }
    }

    private companion object {
        const val MAX = 200_000 // characters; a binder call takes 1 MB
        const val SENSITIVE = "android.content.extra.IS_SENSITIVE"
        const val START = "setprop ctl.start nestbox-clipboard"
        const val STOP = "setprop ctl.stop nestbox-clipboard"
    }
}
