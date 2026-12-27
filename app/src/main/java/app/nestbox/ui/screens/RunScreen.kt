package app.nestbox.ui.screens

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import app.nestbox.R
import app.nestbox.engine.VmState
import app.nestbox.settings.NavButtons
import app.nestbox.ui.AppViewModel
import app.nestbox.ui.PickActivity
import app.nestbox.ui.components.PillButton
import app.nestbox.ui.components.Bar
import app.nestbox.ui.components.NbIcon
import app.nestbox.ui.components.NbIcons
import app.nestbox.ui.theme.Nb
import app.nestbox.ui.theme.mono
import app.nestbox.ui.theme.ui
import app.nestbox.ui.toDetail
import kotlinx.coroutines.delay
import kotlin.math.exp

/**
 * The machine in full screen, like VMOS: the guest fills the phone, with no Nestbox controls on top.
 * Phone back = guest back. Three-finger tap (or leaving the app) minimizes to the machine card,
 * which keeps the last screen with Enter and Power off.
 */
@Composable
fun RunScreen(vm: AppViewModel, nav: NavHostController, id: String) {
    val vms by vm.vms.collectAsStateWithLifecycle()
    val states by vm.states.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val v = vms.firstOrNull { it.id == id } ?: return
    val state = states[id] ?: VmState.Stopped
    val running = state == VmState.Running
    // Stopped or killed after it had started: say so, instead of showing a start that never moves.
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(state) { if (running || state is VmState.Booting) started = true }
    val ended = when {
        !started -> null
        state is VmState.Killed -> "The machine was closed unexpectedly. Go back and start it again."
        state is VmState.Stopped -> "The machine is off."
        else -> null
    }
    var surfaceView by remember { mutableStateOf<SurfaceView?>(null) }
    var leaving by remember { mutableStateOf(false) }

    // Minimize: keep the last frame for the machine card, then show the card.
    val minimize = minimize@{
        if (leaving) return@minimize
        leaving = true
        // Copy first: the display surface goes away as soon as this screen leaves.
        captureFrame(surfaceView) { bmp ->
            vm.minimized(id, bmp)
            nav.toDetail(id)
        }
    }

    ImmersiveMode()
    val view = LocalView.current
    DisposableEffect(settings.keepScreenOn) {
        view.keepScreenOn = settings.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.setVisible(id, true) }
    // Leaving the app (home, recents) minimizes too, so coming back shows the card.
    // except for the file picker a machine asked for.
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { if (running && !PickActivity.isExpected(context)) minimize() }
    BackHandler {
        if (running) vm.sendKey(id, KeyEvent.KEYCODE_BACK) else minimize()
    }
    LaunchedEffect(running) {
        if (running && vm.firstFullScreen()) vm.showToast("Tap with three fingers to minimize")
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (vm.hasGuestDisplay) {
            GuestSurface(vm, id, running, onView = { surfaceView = it }, onThreeFingerTap = minimize)
        }
        if (!running) BootScreen(state, ended, v.res, onShare = { vm.shareLogs(id) }, onMinimize = minimize)
        if (running && !vm.hasGuestDisplay) DemoScreen(v.res)
        if (running && settings.navButtons != NavButtons.Hidden) {
            Box(Modifier.align(Alignment.BottomCenter).systemBarsPadding()) {
                GuestNavBar(settings.navButtons) { vm.sendKey(id, it) }
            }
        }
    }
}

/** Hides the phone's status and navigation bars while the guest is on screen; swipe shows them briefly. */
@Composable
private fun ImmersiveMode() {
    val activity = LocalContext.current as? Activity ?: return
    DisposableEffect(Unit) {
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

/** Copies the guest's current frame (half size) for the machine card. */
private fun captureFrame(view: SurfaceView?, done: (Bitmap?) -> Unit) {
    if (view == null || view.width <= 0 || view.height <= 0 || !view.holder.surface.isValid) return done(null)
    val bmp = Bitmap.createBitmap(view.width / 2, view.height / 2, Bitmap.Config.ARGB_8888)
    runCatching {
        PixelCopy.request(view, bmp, { r -> done(if (r == PixelCopy.SUCCESS) bmp else null) }, Handler(Looper.getMainLooper()))
    }.onFailure { done(null) }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun GuestSurface(vm: AppViewModel, id: String, running: Boolean, onView: (SurfaceView) -> Unit, onThreeFingerTap: () -> Unit) {
    val live by rememberUpdatedState(running)
    val tap by rememberUpdatedState(onThreeFingerTap)
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            SurfaceView(ctx).apply {
                onView(this)
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) = vm.attachSurface(id, h.surface, width, height)
                    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hgt: Int) = vm.attachSurface(id, h.surface, w, hgt)
                    override fun surfaceDestroyed(h: SurfaceHolder) = vm.attachSurface(id, null, 0, 0)
                })
                val gesture = ThreeFingerTap { tap() }
                setOnTouchListener { _, ev ->
                    gesture.onTouch(ev)
                    if (live) vm.sendInput(id, ev)
                    true
                }
            }
        },
    )
}

/** Three fingers down and up quickly without moving: Nestbox's minimize gesture. */
private class ThreeFingerTap(private val onTap: () -> Unit) {
    private var start = 0L
    private var armed = false
    private val x = FloatArray(3)
    private val y = FloatArray(3)

    fun onTouch(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> armed = false
            MotionEvent.ACTION_POINTER_DOWN -> if (ev.pointerCount == 3) {
                armed = true
                start = ev.eventTime
                for (i in 0 until 3) { x[i] = ev.getX(i); y[i] = ev.getY(i) }
            } else if (ev.pointerCount > 3) armed = false
            MotionEvent.ACTION_MOVE -> if (armed) {
                for (i in 0 until minOf(3, ev.pointerCount)) {
                    if (kotlin.math.abs(ev.getX(i) - x[i]) > 60 || kotlin.math.abs(ev.getY(i) - y[i]) > 60) armed = false
                }
            }
            MotionEvent.ACTION_UP -> {
                if (armed && ev.eventTime - start < 400) onTap()
                armed = false
            }
            MotionEvent.ACTION_CANCEL -> armed = false
        }
    }
}

private class Promo(val icon: ImageVector, val title: String, val text: String)

/** What the splash shows while a machine starts: things NestBox does today. */
private val PROMOS = listOf(
    Promo(NbIcons.Phone, "A second Android in your pocket", "A whole Android system in an app. Your phone needs no root and stays as it is."),
    Promo(NbIcons.Widgets, "Several machines", "Each one keeps its own apps, accounts and files, apart from your phone."),
    Promo(NbIcons.Root, "Root with one switch", "Turn root on or off per machine. It never reaches your phone."),
    Promo(NbIcons.Speed, "Drawn by your GPU", "Games and apps use the phone's own graphics chip where its driver allows it."),
    Promo(NbIcons.Transfer, "One shared folder", "Files in Nestbox on your phone show up under Host in the machine."),
    Promo(NbIcons.Spoof, "Be anywhere", "Choose the device, place, region and time zone apps get to see."),
    Promo(NbIcons.Touch, "Three fingers to minimize", "Tap with three fingers and the machine waits in the background."),
)

/** Until the machine can be used: NestBox's splash. The log is one tap away, and shown when a start fails. */
@Composable
private fun BootScreen(state: VmState, ended: String?, res: String, onShare: () -> Unit, onMinimize: () -> Unit) {
    val failed = state as? VmState.Failed
    var showLog by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Nb.BgDeep).systemBarsPadding().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(Nb.Touch).clip(RoundedCornerShape(Nb.RPill)).clickable(onClick = onMinimize), contentAlignment = Alignment.Center) {
                NbIcon(NbIcons.Back, 22.dp, Nb.Text2)
            }
            Text(
                if (failed != null) "Could not start" else if (ended != null) "Stopped" else "",
                style = ui(Nb.T14, 500, Nb.Text2), modifier = Modifier.weight(1f),
            )
            if (failed == null && ended == null) {
                Box(Modifier.heightIn(min = Nb.Touch).clip(RoundedCornerShape(Nb.RPill)).clickable { showLog = !showLog }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Text(if (showLog) "Hide log" else "Show log", style = ui(Nb.T13, 400, Nb.Text3))
                }
            }
        }
        when {
            failed != null -> {
                BootLog(failed.log, Modifier.weight(1f))
                Text(failed.message, style = ui(Nb.T13, 500, Nb.Red))
                failed.logsDir?.let { Text("Logs saved to $it", style = mono(Nb.T11, 400, Nb.Text3)) }
                Box(Modifier.padding(top = 10.dp)) { PillButton("Send logs", onClick = onShare) }
            }
            ended != null -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(ended, style = ui(Nb.T15, 500, Nb.Text2), textAlign = TextAlign.Center)
            }
            else -> {
                val booting = state as? VmState.Booting
                if (showLog) BootLog(booting?.log.orEmpty(), Modifier.weight(1f)) else Splash(Modifier.weight(1f))
                BootProgress(booting, res)
            }
        }
    }
}

@Composable
private fun BootLog(lines: List<String>, modifier: Modifier) {
    val style = mono(Nb.T11, 400, Nb.ConsoleText).copy(lineHeight = Nb.T11 * 1.5)
    Column(modifier.fillMaxWidth().clipToBounds().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Bottom)) {
        lines.takeLast(34).forEach { Text(it, style = style) }
    }
}

@Composable
private fun Splash(modifier: Modifier) {
    var at by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(4500)
            at = (at + 1) % PROMOS.size
        }
    }
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Image(painterResource(R.drawable.ic_launcher_fg), null, Modifier.size(168.dp))
        Text("NestBox", style = ui(Nb.T28, 600))
        Text("Android inside your Android", style = ui(Nb.T14, 400, Nb.Text3), modifier = Modifier.padding(top = 4.dp))
        Crossfade(at, Modifier.padding(top = 40.dp), animationSpec = tween(500), label = "promo") { i ->
            val p = PROMOS[i]
            Column(
                Modifier.widthIn(max = 420.dp).fillMaxWidth().heightIn(min = 148.dp).clip(RoundedCornerShape(Nb.R24)).background(Nb.Surface).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NbIcon(p.icon, 26.dp, Nb.Accent)
                Text(p.title, style = ui(Nb.T16, 600))
                Text(p.text, style = ui(Nb.T13, 400, Nb.Text2).copy(lineHeight = Nb.T13 * 1.45))
            }
        }
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PROMOS.indices.forEach { i ->
                Box(Modifier.size(if (i == at) 18.dp else 6.dp, 6.dp).clip(RoundedCornerShape(Nb.RPill)).background(if (i == at) Nb.Accent else Nb.Surface3))
            }
        }
    }
}

/** Downloading and unpacking report real progress; Android's own start does not, so that part follows the clock. */
@Composable
private fun BootProgress(state: VmState.Booting?, res: String) {
    val pct = state?.pct ?: 0f
    val starting = pct >= 0.45f
    var since by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(starting) {
        since = 0f
        while (starting) {
            delay(500)
            since += 0.5f
        }
    }
    val target = when {
        pct >= 0.97f -> 0.98f
        starting -> 0.45f + 0.5f * (1f - exp(-since / 22f))
        else -> pct
    }
    val shown by animateFloatAsState(target, tween(600, easing = LinearEasing), label = "progress")
    val status = when {
        pct >= 0.97f -> "Opening the home screen"
        starting && since > 75f -> "Still starting. The first start takes longer"
        starting -> "Starting Android · $res"
        state == null || state.logLine.startsWith("[") -> "Preparing the machine"
        else -> state.logLine
    }
    Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row {
            Text(status, style = ui(Nb.T12, 400, Nb.Text3), modifier = Modifier.weight(1f))
            Text("${(shown * 100).toInt()}%", style = mono(Nb.T12, 400, Nb.Text3))
        }
        Bar(shown, Nb.ConsoleTrack, Nb.Accent, 4.dp, 2.dp)
    }
}

/** Demo engine (emulators): no real guest to show. */
@Composable
private fun DemoScreen(res: String) {
    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        Text("guest display", style = mono(Nb.T12))
        Text("$res · demo engine", style = mono(Nb.T11, 400, Nb.Text4))
    }
}

@Composable
private fun GuestNavBar(mode: NavButtons, onKey: (Int) -> Unit) {
    var shown by remember { mutableStateOf(mode == NavButtons.Always) }
    LaunchedEffect(mode, shown) {
        if (mode == NavButtons.AutoHide && shown) {
            delay(3000)
            shown = false
        }
    }
    when {
        mode == NavButtons.Always || shown -> Row(
            Modifier.fillMaxWidth().height(44.dp).background(Color.Black.copy(alpha = 0.35f)),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavKey(NbIcons.NavBack) { onKey(KeyEvent.KEYCODE_BACK) }
            NavKey(NbIcons.NavHome) { onKey(KeyEvent.KEYCODE_HOME) }
            NavKey(NbIcons.NavRecents) { onKey(KeyEvent.KEYCODE_APP_SWITCH) }
        }
        mode == NavButtons.AutoHide -> Box(Modifier.fillMaxWidth().height(20.dp).clickable { shown = true }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Nb.Text4))
        }
        else -> Unit
    }
}

@Composable
private fun NavKey(icon: ImageVector, onClick: () -> Unit) {
    Box(Modifier.size(56.dp, 44.dp).clickable(onClick = onClick), contentAlignment = Alignment.Center) { NbIcon(icon, 20.dp, Nb.Text2) }
}
