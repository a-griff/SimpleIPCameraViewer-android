package org.sipcv.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.net.http.SslError
import android.os.SystemClock
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ServiceWorkerController
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.ByteArrayInputStream
import java.net.URI

@Composable
fun CameraViewer(camera: Camera, store: CameraStore, close: () -> Unit, mainMenu: () -> Unit) {
    BackHandler(onBack = close)
    val activity = LocalActivity.current
    val context = LocalContext.current
    val streamViewer = camera.type != CameraType.HTML
    DisposableEffect(activity, streamViewer) {
        if (streamViewer && activity != null) setFullscreen(activity, true)
        onDispose { if (streamViewer && activity != null) setFullscreen(activity, false) }
    }

    val ptzCache = remember(context) { PtzCache(context) }
    var retry by remember(camera.id) { mutableIntStateOf(0) }
    val foreground = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value
        .isAtLeast(Lifecycle.State.STARTED)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (foreground) key(camera.id, retry) {
            val input = remember {
                runCatching {
                    val uri = cameraUri(camera.type, camera.address)
                    check(uri.rawUserInfo == null)
                    uri to store.credentials(camera)
                }.getOrNull()
            }
            if (input == null) {
                ViewerStatus("Could not read the camera address or unlock its credentials.", { retry++ })
            } else {
                val (uri, credentials) = input
                when (camera.type) {
                    CameraType.RTSP -> {
                        RtspPlayer(uri, credentials) { retry++ }
                        PtzOverlay(camera) { rtspPtz(ptzCache, camera, uri, credentials) }
                    }
                    CameraType.ONVIF -> OnvifViewer(uri, credentials) { retry++ }
                    CameraType.HTML -> HtmlViewer(uri, credentials) { retry++ }
                }
            }
        }
        FilledTonalButton(
            onClick = close,
            modifier = Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(8.dp)
        ) { Text("Close") }
        FilledTonalButton(
            onClick = mainMenu,
            modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp)
        ) { Text("Main Menu") }
    }
}

@Suppress("DEPRECATION")
private fun setFullscreen(activity: Activity, fullscreen: Boolean) {
    if (android.os.Build.VERSION.SDK_INT >= 30) {
        activity.window.insetsController?.let { controller ->
            if (fullscreen) {
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsets.Type.systemBars())
            } else controller.show(WindowInsets.Type.systemBars())
        }
    } else {
        activity.window.decorView.systemUiVisibility = if (fullscreen)
            android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
                android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        else 0
    }
}

@Composable
private fun OnvifViewer(uri: URI, credentials: Credentials, retry: () -> Unit) {
    val client = remember(uri, credentials) { Onvif(uri, credentials) }
    var service by remember { mutableStateOf<MediaService?>(null) }
    var selected by remember { mutableStateOf<Profile?>(null) }
    var stream by remember { mutableStateOf<URI?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var tcp by remember { mutableStateOf(true) }
    var softwareDecoding by remember { mutableStateOf(false) }

    fun tryUdp() {
        stream = null
        tcp = false
        softwareDecoding = false
    }

    LaunchedEffect(client) {
        try {
            service = withContext(Dispatchers.IO) { client.profiles() }
            selected = service?.profiles?.singleOrNull()
        } catch (error: OnvifFailure) {
            failure = error.message
        }
    }
    LaunchedEffect(client, selected, tcp) {
        val media = service ?: return@LaunchedEffect
        val profile = selected ?: return@LaunchedEffect
        val useTcp = tcp
        try {
            stream = withContext(Dispatchers.IO) { client.stream(media, profile, useTcp) }
        } catch (error: OnvifFailure) {
            if (useTcp) tryUdp() else failure = error.message
        }
    }

    val active = stream
    val profiles = service?.profiles
    when {
        failure != null -> ViewerStatus(failure.orEmpty(), retry)
        active != null -> {
            val embedded = remember(active) { credentialsFrom(active) }
            key(tcp, softwareDecoding) {
                RtspPlayer(
                    withoutUserInfo(active),
                    if (embedded.present) embedded else credentials,
                    tcp = tcp,
                    softwareDecoding = softwareDecoding,
                    onStreamFailure = when {
                        !tcp -> null
                        !softwareDecoding -> ({ softwareDecoding = true })
                        else -> ::tryUdp
                    },
                    retry = retry
                )
            }
            PtzOverlay(client to selected) {
                client.ptz(selected, service)?.let { PtzSession(client, it) }
            }
        }
        profiles == null -> ViewerStatus("Connecting to ONVIF camera…")
        selected != null -> ViewerStatus(if (tcp) "Requesting RTSP stream…" else "Trying RTSP over UDP…")
        else -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Picker("Choose a media profile", profiles, { it.name }) { selected = it }
        }
    }
}

@Composable
private fun RtspPlayer(
    uri: URI,
    credentials: Credentials,
    tcp: Boolean = true,
    softwareDecoding: Boolean = false,
    onStreamFailure: (() -> Unit)? = null,
    retry: () -> Unit
) {
    val context = LocalContext.current
    val layout = remember(context) { VLCVideoLayout(context) }
    val scope = rememberCoroutineScope()
    var status by remember {
        mutableStateOf<String?>(when {
            softwareDecoding -> "Retrying TCP with software decoding…"
            tcp -> "Connecting to RTSP stream over TCP…"
            else -> "Connecting to RTSP stream over UDP…"
        })
    }
    var failed by remember { mutableStateOf(false) }

    fun fail(message: String) {
        status = message
        failed = true
    }

    fun streamFailed(message: String) {
        if (onStreamFailure != null) onStreamFailure()
        else fail(message)
    }

    if (!failed) {
        AndroidView(factory = { layout }, modifier = Modifier.fillMaxSize())
        DisposableEffect(layout, uri, credentials) {
            var active = true
            var engine: LibVLC? = null
            var player: MediaPlayer? = null
            var input: Media? = null
            var firstFrameCheck: Job? = null
            var connectedAt: Long? = null
            try {
                // LibVLC appends device-specific audio and video options to this list.
                val options = mutableListOf("--quiet", "--no-video-title-show")
                val lib = LibVLC(context.applicationContext, options)
                engine = lib
                val mediaPlayer = MediaPlayer(lib)
                player = mediaPlayer
                mediaPlayer.setEventListener { event ->
                    if (active) when (event.type) {
                        MediaPlayer.Event.Playing -> {
                            if (connectedAt == null && status != null && !failed) {
                                connectedAt = SystemClock.elapsedRealtime()
                                status = "RTSP connected. Waiting for the first video frame…"
                            }
                        }
                        MediaPlayer.Event.EncounteredError -> streamFailed("RTSP playback failed. Check the URL, credentials, and network.")
                        MediaPlayer.Event.EndReached -> streamFailed("The camera ended the RTSP stream.")
                    }
                }
                mediaPlayer.attachViews(layout, null, false, false)
                val media = Media(lib, Uri.parse(uri.toASCIIString()))
                input = media
                media.addOption(if (tcp) ":rtsp-tcp" else ":no-rtsp-tcp")
                if (softwareDecoding) media.setHWDecoderEnabled(false, false)
                if (credentials.present) {
                    media.addOption(":rtsp-user=${credentials.user}")
                    media.addOption(":rtsp-pwd=${credentials.password}")
                }
                mediaPlayer.setMedia(media)
                val startedAt = SystemClock.elapsedRealtime()
                mediaPlayer.play()
                firstFrameCheck = scope.launch {
                    // A connected camera can take a while to send a keyframe.
                    while ((media.stats?.displayedPictures ?: 0) <= 0) {
                        val now = SystemClock.elapsedRealtime()
                        val connected = connectedAt
                        if (connected == null && now - startedAt >= 20_000) {
                            streamFailed("RTSP did not connect within 20 seconds.")
                            return@launch
                        }
                        if (connected != null && now - connected >= 120_000) {
                            streamFailed("RTSP connected but displayed no video after 2 minutes.")
                            return@launch
                        }
                        delay(250)
                    }
                    status = null
                }
            } catch (error: Exception) {
                fail("Could not initialize RTSP playback (${error.javaClass.simpleName}).")
            } catch (_: LinkageError) {
                fail("LibVLC could not load on this device.")
            }
            onDispose {
                active = false
                firstFrameCheck?.cancel()
                player?.let {
                    runCatching { it.setEventListener(null) }
                    runCatching { it.stop() }
                    runCatching { it.detachViews() }
                    runCatching { it.release() }
                }
                input?.let { runCatching { it.release() } }
                engine?.let { runCatching { it.release() } }
            }
        }
    }
    status?.let { ViewerStatus(it, if (failed) retry else null) }
}

@Composable
private fun HtmlViewer(uri: URI, credentials: Credentials, retry: () -> Unit) {
    var loading by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf<String?>(null) }
    if (failure == null) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                ServiceWorkerController.getInstance().serviceWorkerWebSettings.blockNetworkLoads = true
                WebView(context).apply {
                    setBackgroundColor(AndroidColor.BLACK)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(consoleMessage: ConsoleMessage) = true
                    }
                    webViewClient = CameraPageClient(uri, credentials,
                        onFinished = { loading = false }, onError = { failure = it })
                    loadUrl(uri.toASCIIString())
                }
            },
            onRelease = { view ->
                view.stopLoading()
                view.destroy()
            }
        )
        LaunchedEffect(loading) {
            if (loading) {
                delay(20_000)
                failure = "The camera page did not finish loading within 20 seconds."
            }
        }
    }
    when {
        failure != null -> ViewerStatus(failure.orEmpty(), retry)
        loading -> ViewerStatus("Opening camera page…")
    }
}

private class CameraPageClient(
    private val camera: URI,
    private val credentials: Credentials,
    private val onFinished: () -> Unit,
    private val onError: (String) -> Unit
) : WebViewClient() {
    private var authUsed = false
    private var mainPage: URI? = camera

    private fun allowed(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (uri.rawUserInfo != null || !webAllowed(uri)) return false
        return uri.scheme == "https" || (camera.scheme == "http" &&
            camera.host.equals(uri.host, true) && port(uri) == port(camera))
    }

    private fun port(uri: URI) = if (uri.port != -1) uri.port else if (uri.scheme == "https") 443 else 80

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val blocked = !allowed(request.url.toString())
        if (blocked && request.isForMainFrame) onError("The camera page tried to open a blocked address.")
        return blocked
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        if (allowed(request.url.toString())) return null
        return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(),
            ByteArrayInputStream(ByteArray(0)))
    }

    override fun onPageFinished(view: WebView, url: String) = onFinished()

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        mainPage = runCatching { URI(url) }.getOrNull()
        if (!allowed(url)) {
            view.stopLoading()
            onError("The camera page tried to open a blocked address.")
        }
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) onError("Could not connect to the camera page (WebView error ${error.errorCode}).")
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
        if (request.isForMainFrame) onError("The camera page returned HTTP ${response.statusCode}.")
    }

    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        handler.cancel()
        onError("The camera page did not present a trusted TLS certificate.")
    }

    override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String) {
        val origin = mainPage
        if (!authUsed && credentials.present && host.equals(camera.host, true) &&
            origin != null && origin.scheme == camera.scheme && origin.host.equals(camera.host, true) &&
            port(origin) == port(camera)) {
            authUsed = true
            handler.proceed(credentials.user, credentials.password)
        } else {
            handler.cancel()
            onError("Camera page authentication failed. Check the saved credentials.")
        }
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onError("The camera page renderer stopped.")
        return true
    }
}

@Composable
private fun ViewerStatus(text: String, retry: (() -> Unit)? = null) {
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text)
                if (retry != null) Button(onClick = retry) { Text("Retry") }
            }
        }
    }
}
