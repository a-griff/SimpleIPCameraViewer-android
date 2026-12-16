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
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class PtzSession(private val client: Onvif, val control: PtzControl) {
    fun move(pan: Float, tilt: Float, zoom: Float) = client.move(control, pan, tilt, zoom)
    fun stop() = client.stop(control)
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

private const val SPEED = 0.5f

/**
 * Pan, tilt and zoom buttons over the video. Shows nothing until [lookup] finds PTZ support.
 * Holding a button moves the camera; releasing it stops the camera.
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
    // One worker keeps commands in order, so a stop never overtakes the move it ends.
    val worker = remember(active) { Executors.newSingleThreadExecutor() }
    val moving = remember(active) { AtomicBoolean(false) }

    fun send(command: () -> Unit) {
        worker.execute {
            try {
                command()
                error = null
            } catch (failure: OnvifFailure) {
                error = failure.message
            } catch (failure: Exception) {
                error = "PTZ command failed (${failure.javaClass.simpleName})."
            }
        }
    }

    fun start(pan: Float, tilt: Float, zoom: Float) {
        moving.set(true)
        send { active.move(pan, tilt, zoom) }
    }

    fun stop() {
        if (moving.getAndSet(false)) send { active.stop() }
    }

    DisposableEffect(active) {
        onDispose {
            stop()
            worker.shutdown()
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
                        PtzButton("+", { start(0f, 0f, SPEED) }, ::stop)
                        PtzButton("−", { start(0f, 0f, -SPEED) }, ::stop)
                    }
                }
                if (active.control.panTilt) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        PtzButton("▲", { start(0f, SPEED, 0f) }, ::stop)
                        Row(horizontalArrangement = Arrangement.spacedBy(56.dp)) {
                            PtzButton("◀", { start(-SPEED, 0f, 0f) }, ::stop)
                            PtzButton("▶", { start(SPEED, 0f, 0f) }, ::stop)
                        }
                        PtzButton("▼", { start(0f, -SPEED, 0f) }, ::stop)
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

@Composable
private fun PtzButton(label: String, onPress: () -> Unit, onRelease: () -> Unit) {
    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)
    var pressed by remember { mutableStateOf(false) }
    Surface(
        shape = CircleShape,
        color = Color.Black.copy(alpha = if (pressed) 0.75f else 0.4f),
        contentColor = Color.White,
        modifier = Modifier.size(56.dp).pointerInput(Unit) {
            detectTapGestures(onPress = {
                pressed = true
                press()
                try {
                    tryAwaitRelease()
                } finally {
                    pressed = false
                    release()
                }
            })
        }
    ) {
        Box(contentAlignment = Alignment.Center) { Text(label, fontSize = 22.sp) }
    }
}
