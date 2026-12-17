package org.sipcv.app

import android.content.Context
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

// A tap moves one step with RelativeMove. Thingino ignores small steps in the generic space
// (it reads them as degrees), so the field-of-view space is used when the camera offers it.
private const val FOV_STEP = 0.4f          // fraction of half the picture
private const val GENERIC_STEP = 0.05f     // fraction of the generic translation space
private const val ZOOM_STEP = 0.1f
// A press longer than this is a hold: the camera moves continuously until release.
private const val HOLD_MS = 300L
private const val HOLD_SPEED = 0.5f
// Fallbacks for cameras missing RelativeMove or ContinuousMove.
private const val NUDGE_SPEED = 0.3f
private const val NUDGE_MS = 250L
private const val REPEAT_MS = 500L

class PtzSession(private val client: Onvif, val control: PtzControl) {
    /** Moves one step in the given direction (each of pan, tilt and zoom is -1, 0 or 1). */
    fun step(pan: Int, tilt: Int, zoom: Int) {
        when {
            zoom != 0 && control.relativeZoom -> client.relativeMove(control, 0f, 0f, zoom * ZOOM_STEP)
            zoom == 0 && control.fovPanTilt ->
                client.relativeMove(control, pan * FOV_STEP, tilt * FOV_STEP, 0f, FOV_SPACE)
            zoom == 0 && control.relativePanTilt ->
                client.relativeMove(control, pan * GENERIC_STEP, tilt * GENERIC_STEP, 0f)
            else -> nudge(pan * NUDGE_SPEED, tilt * NUDGE_SPEED, zoom * NUDGE_SPEED)
        }
    }

    /** True when a hold in this direction can use ContinuousMove; otherwise holds repeat steps. */
    fun canHold(zoom: Int) = if (zoom != 0) control.continuousZoom else control.continuousPanTilt

    fun start(pan: Int, tilt: Int, zoom: Int) =
        client.move(control, pan * HOLD_SPEED, tilt * HOLD_SPEED, zoom * HOLD_SPEED)

    fun stop() = client.stop(control)

    // A short continuous move. The Stop is sent on its own connection after NUDGE_MS instead of
    // waiting for the move's answer, and once more after it in case it arrived first.
    private fun nudge(pan: Float, tilt: Float, zoom: Float) {
        val stopper = Thread {
            try {
                Thread.sleep(NUDGE_MS)
                client.stop(control)
            } catch (_: Exception) {
            }
        }
        stopper.start()
        try {
            client.move(control, pan, tilt, zoom)
        } finally {
            stopper.join()
            runCatching { client.stop(control) }
        }
    }
}

/** Remembers where each RTSP camera's ONVIF service was found, so the search runs once. */
class PtzCache(context: Context) {
    private val prefs = context.getSharedPreferences("ptz_devices", Context.MODE_PRIVATE)

    fun get(camera: Camera): URI? {
        val (address, device) = prefs.getString(camera.id, null)?.split('\n', limit = 2)
            ?.takeIf { it.size == 2 } ?: return null
        if (address != camera.address) return null
        return runCatching { URI(device) }.getOrNull()
    }

    fun put(camera: Camera, device: URI) {
        prefs.edit().putString(camera.id, camera.address + "\n" + device.toASCIIString()).apply()
    }

    fun remove(camera: Camera) {
        prefs.edit().remove(camera.id).apply()
    }
}

/** Looks up PTZ for a camera configured by its RTSP address. Runs network I/O: call off the main thread. */
fun rtspPtz(cache: PtzCache, camera: Camera, uri: URI, credentials: Credentials): PtzSession? {
    cache.get(camera)?.let { device ->
        val client = Onvif(device, credentials)
        val control = runCatching { client.ptz() }.getOrNull()
        if (control != null) return PtzSession(client, control)
        cache.remove(camera)
    }
    val (device, control) = findPtz(uri.host ?: return null, credentials) ?: return null
    cache.put(camera, device)
    return PtzSession(Onvif(device, credentials), control)
}

/**
 * Pan, tilt and zoom buttons over the video. Shows nothing until [lookup] finds PTZ support.
 * A tap moves the camera one step. Holding a button moves it until the button is released.
 */
@Composable
fun PtzOverlay(key: Any?, lookup: () -> PtzSession?) {
    var session by remember(key) { mutableStateOf<PtzSession?>(null) }
    LaunchedEffect(key) {
        session = withContext(Dispatchers.IO) { runCatching(lookup).getOrNull() }
    }
    val active = session ?: return
    var visible by remember { mutableStateOf(true) }
    var error by remember(active) { mutableStateOf<String?>(null) }
    // Steps and moves run in order on one worker. Stops use their own thread so they never wait
    // behind a move that the camera is slow to answer.
    val worker = remember(active) { Executors.newSingleThreadExecutor() }
    val stopper = remember(active) { Executors.newSingleThreadExecutor() }
    // At most one step in flight: taps made while the camera is still answering are dropped
    // rather than queued, so steps never pile up and carry on after the finger is lifted.
    val busy = remember(active) { AtomicBoolean(false) }
    val moving = remember(active) { AtomicBoolean(false) }

    fun report(command: () -> Unit) {
        try {
            command()
            error = null
        } catch (failure: OnvifFailure) {
            error = failure.message
        } catch (failure: Exception) {
            error = "PTZ command failed (${failure.javaClass.simpleName})."
        }
    }

    val controls = remember(active) {
        object : PtzControls {
            override fun step(pan: Int, tilt: Int, zoom: Int) {
                if (!busy.compareAndSet(false, true)) return
                worker.execute {
                    try {
                        report { active.step(pan, tilt, zoom) }
                    } finally {
                        busy.set(false)
                    }
                }
            }

            override fun canHold(zoom: Int) = active.canHold(zoom)

            override fun start(pan: Int, tilt: Int, zoom: Int) {
                moving.set(true)
                worker.execute {
                    report { active.start(pan, tilt, zoom) }
                    // Released before the camera answered: stop again now that the move is in.
                    if (!moving.get()) runCatching { active.stop() }
                }
            }

            override fun stop() {
                if (!moving.getAndSet(false)) return
                stopper.execute { report { active.stop() } }
            }
        }
    }

    DisposableEffect(active) {
        onDispose {
            controls.stop()
            worker.shutdown()
            stopper.shutdown()
        }
    }

    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
        FilledTonalButton(
            onClick = { visible = !visible },
            modifier = Modifier.align(Alignment.BottomStart)
        ) { Text(if (visible) "Hide PTZ" else "PTZ") }

        if (visible) {
            Row(
                Modifier.align(Alignment.BottomEnd),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (active.control.zoom) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        PtzButton("+", controls, 0, 0, 1)
                        PtzButton("−", controls, 0, 0, -1)
                    }
                }
                if (active.control.panTilt) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        PtzButton("▲", controls, 0, 1, 0)
                        Row(horizontalArrangement = Arrangement.spacedBy(56.dp)) {
                            PtzButton("◀", controls, -1, 0, 0)
                            PtzButton("▶", controls, 1, 0, 0)
                        }
                        PtzButton("▼", controls, 0, -1, 0)
                    }
                }
            }
        }

        error?.let {
            Surface(
                color = Color.Black.copy(alpha = 0.6f),
                contentColor = Color.White,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 56.dp)
            ) { Text(it, Modifier.padding(8.dp)) }
        }
    }
}

private interface PtzControls {
    fun step(pan: Int, tilt: Int, zoom: Int)
    fun canHold(zoom: Int): Boolean
    fun start(pan: Int, tilt: Int, zoom: Int)
    fun stop()
}

/** A quick tap sends one step on release. A hold moves continuously, or repeats steps. */
@Composable
private fun PtzButton(label: String, controls: PtzControls, pan: Int, tilt: Int, zoom: Int) {
    val scope = rememberCoroutineScope()
    var pressed by remember { mutableStateOf(false) }
    Surface(
        shape = CircleShape,
        color = Color.Black.copy(alpha = if (pressed) 0.75f else 0.4f),
        contentColor = Color.White,
        modifier = Modifier.size(56.dp).pointerInput(controls) {
            detectTapGestures(onPress = {
                pressed = true
                var held = false
                val holder = scope.launch {
                    delay(HOLD_MS)
                    held = true
                    if (controls.canHold(zoom)) {
                        controls.start(pan, tilt, zoom)
                    } else {
                        while (true) {
                            controls.step(pan, tilt, zoom)
                            delay(REPEAT_MS)
                        }
                    }
                }
                try {
                    tryAwaitRelease()
                } finally {
                    holder.cancel()
                    pressed = false
                    if (!held) controls.step(pan, tilt, zoom)
                    else if (controls.canHold(zoom)) controls.stop()
                }
            })
        }
    ) {
        Box(contentAlignment = Alignment.Center) { Text(label, fontSize = 22.sp) }
    }
}
