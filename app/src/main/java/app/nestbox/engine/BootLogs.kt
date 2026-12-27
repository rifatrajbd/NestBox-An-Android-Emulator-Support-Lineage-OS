package app.nestbox.engine

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.opengl.EGL14
import android.opengl.GLES20
import android.os.Build
import android.os.Environment
import android.util.Log
import app.nestbox.BuildConfig
import app.nestbox.host.HostInfo
import app.nestbox.vm.VmConfig
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Everything needed to find out from afar why a machine failed on someone's phone, saved to
 * /sdcard/Nestbox/logs/<machine>-<time>/ and shared as one zip. Falls back to
 * Android/data/app.nbox/files/logs without storage permission.
 *
 * This part needs no running machine, so it also works after the phone killed one. The engine adds
 * what only a live machine can tell (ModernEngine.collectLogs). Each piece is collected on its own:
 * one that fails leaves a note and never costs the others.
 */
object BootLogs {
    /** The phone's side: device, graphics driver, how NestBox's processes ended, its own log. */
    fun phoneTexts(context: Context, v: VmConfig, message: String): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        fun add(name: String, make: () -> String) {
            out[name] = runCatching(make).getOrElse { "could not be collected: $it" }
        }
        add("summary.txt") { summary(context, v, message) }
        add("phone-graphics.txt") { graphics(context) }
        add("phone-exits.txt") { exits(context) }
        add("phone-processes.txt") { processes() }
        // Without a special permission an app gets its own lines only. The engine and every program
        // of the machine run as this app, so their crashes on the phone's side are here.
        add("phone-logcat.txt") { run(20, "logcat", "-d", "-b", "main,system,crash", "-v", "threadtime", "-t", "20000") }
        add("phone-memory.txt") { File("/proc/meminfo").readText() }
        return out
    }

    /** What the machine left in its folder. */
    fun machineFiles(context: Context, v: VmConfig): Map<String, File> {
        val guest = File(context.filesDir, "vms/${v.id}/guest")
        return mapOf(
            "engine-logs" to File(guest, "rootless/logs"),
            "kmsg.txt" to File(guest, "rootless/rootfs/dev/kmsg"),
            "guest-boot-logcat" to File(guest, "rootless/data/local/nestbox-log"),
            "tombstones" to File(guest, "rootless/data/tombstones"),
            "anr" to File(guest, "rootless/data/anr"),
            "dropbox" to File(guest, "rootless/data/system/dropbox"),
            "machine.prop" to File(guest, "nestbox.prop"),
            "app-crash.txt" to crashFile(context),
        )
    }

    fun save(context: Context, machine: String, texts: Map<String, String>, files: Map<String, File>): String? {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = machine.replace(Regex("[^A-Za-z0-9._-]"), "_") + "-" + stamp
        val roots = listOfNotNull(
            @Suppress("DEPRECATION") File(Environment.getExternalStorageDirectory(), "Nestbox/logs"),
            context.getExternalFilesDir("logs"),
        )
        for (root in roots) {
            val dir = File(root, name)
            if (!dir.mkdirs() && !dir.isDirectory) continue
            val missed = ArrayList<String>()
            var saved = 0
            texts.forEach { (n, t) -> runCatching { File(dir, n).writeText(t) }.onSuccess { saved++ }.onFailure { missed += "$n: $it" } }
            files.forEach { (n, f) -> copyAny(f, File(dir, n), missed) }
            if (saved == 0) continue // no permission here
            if (missed.isNotEmpty()) runCatching { File(dir, "not-saved.txt").writeText(missed.joinToString("\n")) }
            return dir.path
        }
        Log.w(TAG, "could not save logs")
        return null
    }

    /** The saved folder as one file to send, in a folder of the app that only holds the newest. */
    fun zip(context: Context, dir: File): File {
        val out = File(context.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
        val zip = File(out, "NestBox-${dir.name}.zip")
        ZipOutputStream(zip.outputStream().buffered()).use { z ->
            dir.walkTopDown().filter { it.isFile }.forEach { f ->
                z.putNextEntry(ZipEntry(f.relativeTo(dir).path))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
        return zip
    }

    /** Crashes of the app itself, kept for the next report. */
    fun keepCrashes(context: Context, process: String) {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val f = crashFile(context)
                if (f.length() > 200_000) f.delete()
                f.appendText("${Date()} ${BuildConfig.VERSION_NAME} $process, thread ${t.name}\n${Log.getStackTraceString(e)}\n")
            }
            before?.uncaughtException(t, e)
        }
    }

    private fun crashFile(context: Context) = File(context.filesDir, "crash.txt")

    private fun summary(context: Context, v: VmConfig, message: String) = buildString {
        val host = HostInfo(context)
        appendLine("NestBox ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("Reason: $message")
        appendLine("Time: ${Date()}")
        appendLine("Machine: ${v.name} (${v.id}) · ${v.romId} · ${v.preset} · ${v.res} · root ${v.root} · Google ${v.gms} · shared folder ${v.shared}")
        appendLine("Settings: ${context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("app", "default")}")
        appendLine("GPU tried before (ROM = app version): ${context.getSharedPreferences("engine", Context.MODE_PRIVATE).all}")
        appendLine()
        appendLine("Phone: ${host.deviceName} · ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}) · ${host.osVersion}")
        appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), security patch ${Build.VERSION.SECURITY_PATCH}")
        appendLine("Build: ${Build.DISPLAY}")
        appendLine("Chip: ${host.socName} · ${host.socModel} · ${Build.HARDWARE} · ${Runtime.getRuntime().availableProcessors()} cores · ${Build.SUPPORTED_ABIS.joinToString()}")
        appendLine("Kernel: ${System.getProperty("os.version")} · page size ${android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)}")
        val m = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        appendLine("Memory: ${m.availMem shr 20} of ${m.totalMem shr 20} MB free, low: ${m.lowMemory}")
        appendLine("Storage: ${context.filesDir.usableSpace shr 20} MB free")
        appendLine("Battery: ${host.tempC()} °C")
        val dm = context.resources.displayMetrics
        appendLine("Screen: ${dm.widthPixels}x${dm.heightPixels} @ ${dm.densityDpi} dpi")
        runCatching {
            File("/proc/cpuinfo").readLines().filter { "part" in it || "implementer" in it || "Features" in it }.distinct().forEach { appendLine(it) }
        }
    }

    /** The driver's own words: most machines that do not start fail here. */
    private fun graphics(context: Context) = buildString {
        for (f in context.packageManager.systemAvailableFeatures) {
            if (f.name?.startsWith("android.hardware.vulkan") == true || f.name == null) {
                appendLine("${f.name ?: "OpenGL ES"}: ${if (f.name == null) f.glEsVersion else "0x" + Integer.toHexString(f.version)}")
            }
        }
        for (p in listOf("ro.hardware.vulkan", "ro.hardware.egl", "ro.gfx.driver.0", "ro.board.platform")) appendLine("$p=${HostInfo.prop(p)}")
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0)
        val config = arrayOfNulls<android.opengl.EGLConfig>(1)
        EGL14.eglChooseConfig(
            display, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE),
            0, config, 0, 1, IntArray(1), 0,
        )
        val surface = EGL14.eglCreatePbufferSurface(display, config[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        val gl = EGL14.eglCreateContext(display, config[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        try {
            EGL14.eglMakeCurrent(display, surface, surface, gl)
            appendLine("GPU: ${GLES20.glGetString(GLES20.GL_VENDOR)} · ${GLES20.glGetString(GLES20.GL_RENDERER)}")
            appendLine("Driver: ${GLES20.glGetString(GLES20.GL_VERSION)}")
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, gl)
        }
    }

    /** Android's own record of why this app's processes ended: killed for memory, crashed, stopped. */
    private fun exits(context: Context): String {
        if (Build.VERSION.SDK_INT < 30) return "Android 11 or later only"
        val am = context.getSystemService(ActivityManager::class.java)
        return am.getHistoricalProcessExitReasons(context.packageName, 0, 25).joinToString("\n") { e ->
            val why = when (e.reason) {
                ApplicationExitInfo.REASON_LOW_MEMORY -> "killed: the phone was low on memory"
                ApplicationExitInfo.REASON_CRASH -> "crashed"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "crashed in native code"
                ApplicationExitInfo.REASON_ANR -> "did not respond"
                ApplicationExitInfo.REASON_SIGNALED -> "killed by signal ${e.status}"
                ApplicationExitInfo.REASON_EXIT_SELF -> "ended by itself (${e.status})"
                ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "stopped by the user"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "killed: used too much"
                else -> "reason ${e.reason}"
            }
            "${Date(e.timestamp)} ${e.processName} (${e.pid}): $why · ${e.description.orEmpty()} · importance ${e.importance} · ${e.pss / 1024} MB"
        }.ifEmpty { "none" }
    }

    private fun processes() = buildString {
        appendLine("pid ppid state threads memory waiting-in command")
        ProcUtil.parents().toSortedMap().forEach { (pid, ppid) ->
            val status = runCatching { File("/proc/$pid/status").readLines() }.getOrDefault(emptyList())
            fun field(n: String) = status.firstOrNull { it.startsWith("$n:") }?.substringAfter(':')?.trim() ?: "?"
            val wait = runCatching { File("/proc/$pid/wchan").readText() }.getOrDefault("?")
            val cmd = runCatching { File("/proc/$pid/cmdline").readText().replace('\u0000', ' ').trim().take(300) }.getOrDefault("")
            appendLine("$pid $ppid ${field("State")} ${field("Threads")} ${field("VmRSS")} $wait ${cmd.ifEmpty { field("Name") }}")
        }
    }

    /** A program's output, the last [MAX] characters, however it ends. */
    private fun run(seconds: Long, vararg cmd: String): String {
        val out = File.createTempFile("log", null)
        try {
            val p = ProcessBuilder(*cmd).redirectErrorStream(true).redirectOutput(out).start()
            if (!p.waitFor(seconds, TimeUnit.SECONDS)) p.destroyForcibly()
            return RandomAccessFile(out, "r").use { r ->
                r.seek((r.length() - MAX).coerceAtLeast(0))
                ByteArray((r.length() - r.filePointer).toInt()).also { r.readFully(it) }.toString(Charsets.UTF_8)
            }
        } finally {
            out.delete()
        }
    }

    private fun copyAny(src: File, dest: File, missed: MutableList<String>) {
        if (src.isDirectory) {
            // The newest: crash folders of a machine used for long hold hundreds
            src.listFiles()?.sortedByDescending { it.lastModified() }?.take(40)?.forEach { copyAny(it, File(dest, it.name), missed) }
        } else if (src.isFile) runCatching {
            dest.parentFile?.mkdirs()
            // Logs can be huge: how it began and how it ended is what matters
            RandomAccessFile(src, "r").use { r ->
                dest.outputStream().use { o ->
                    val len = r.length()
                    if (len > HEAD + MAX) {
                        o.write(ByteArray(HEAD.toInt()).also { r.readFully(it) })
                        o.write("\n… ${len - HEAD - MAX} bytes left out …\n".toByteArray())
                        r.seek(len - MAX)
                    }
                    val b = ByteArray(1 shl 16)
                    var left = HEAD + MAX // a log still being written never ends
                    while (left > 0) {
                        val n = r.read(b, 0, minOf(left, b.size.toLong()).toInt())
                        if (n <= 0) break
                        o.write(b, 0, n)
                        left -= n
                    }
                }
            }
        }.onFailure { missed += "${src.name}: $it" }
    }

    fun tail(f: File, lines: Int): List<String> = runCatching {
        val len = f.length()
        f.inputStream().use { i ->
            if (len > 64_000) i.skip(len - 64_000)
            i.bufferedReader().readLines().takeLast(lines)
        }
    }.getOrDefault(emptyList())

    private const val TAG = "NestboxLogs"
    private const val MAX = 2L * 1024 * 1024
    private const val HEAD = 256L * 1024
}
