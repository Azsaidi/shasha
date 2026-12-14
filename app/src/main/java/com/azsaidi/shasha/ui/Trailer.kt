package com.azsaidi.shasha.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.azsaidi.shasha.R
import com.azsaidi.shasha.data.Store
import com.azsaidi.shasha.data.Trailers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale

/** The trailer on a film or series page. [id] stays null, and nothing shows, until one is known to play. */
@Stable
class TrailerState {
    var id by mutableStateOf<String?>(null)
        internal set
    /** Playing on the page (not full screen). */
    var playing by mutableStateOf(false)
        internal set
    var muted by mutableStateOf(true)
    /** The picture is moving (until then its still is shown). */
    internal var started by mutableStateOf(false)
    internal var seconds = 0
    /** The remote is on one of the buttons under the video. */
    internal var focused = false
    /** The button the remote was on went away with the video. */
    internal var lostFocus by mutableStateOf(false)

    fun stop() {
        if (playing && focused) lostFocus = true
        playing = false
        started = false
        muted = true
    }

    internal fun refused() {
        id?.let(Trailers::refused)
        id = null
        stop()
    }
}

/**
 * Looks up the trailer in [link] and starts it by itself, without sound. When it ends while the
 * remote is on its buttons, the focus goes to [next].
 */
@Composable
fun rememberTrailer(link: String?, next: FocusRequester): TrailerState {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state = remember { TrailerState() }
    LaunchedEffect(link) {
        val id = Trailers.idOf(link) ?: return@LaunchedEffect
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_WEBVIEW) || !Trailers.playable(id)) return@LaunchedEffect
        state.id = id
        if (!Store.autoTrailers || isSmallDevice(context)) return@LaunchedEffect
        delay(600)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) state.playing = true
    }
    // A film starting, full screen or another app: it stops, and the Trailer button takes its place.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { state.stop() }
    val window = LocalWindowInfo.current
    LaunchedEffect(state.lostFocus) {
        if (!state.lostFocus) return@LaunchedEffect
        // Back from full screen: the page has to be in front first, or the Back arrow gets the focus.
        snapshotFlow { window.isWindowFocused }.first { it }
        delay(100)
        runCatching { next.requestFocus() }
        state.lostFocus = false
    }
    return state
}

/** TV boxes with little memory get the Trailer button only. */
private fun isSmallDevice(context: Context): Boolean {
    val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
    return manager.isLowRamDevice || memory.totalMem < 1_400_000_000L
}

/**
 * Scrolls only when what the remote moved to is near the edge. (The normal way on a TV always moves it to
 * a third down the screen, which pushed the title and the trailer out of view as soon as a page opened.)
 */
@OptIn(ExperimentalFoundationApi::class)
private object CalmScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val margin = minOf((containerSize - size) / 2, containerSize * 0.2f).coerceAtLeast(0f)
        val above = offset - margin
        val below = offset + size + margin - containerSize
        return if (above < 0) above else if (below > 0) below else 0f
    }
}

/** For a film or series page: on a TV the trailer stays in view while its buttons are used. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrailerPage(content: @Composable () -> Unit) {
    val spec = if (rememberIsTv()) CalmScroll else LocalBringIntoViewSpec.current
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

/** The video with its buttons, while it plays on the page. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun TrailerVideo(state: TrailerState, modifier: Modifier = Modifier) {
    val id = state.id
    if (id == null || !state.playing) return
    val context = LocalContext.current
    val shape = RoundedCornerShape(12.dp)
    val fullScreen = { TrailerActivity.open(context, id, state.seconds) }
    val view = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    Column(
        modifier
            .bringIntoViewRequester(view)
            .onFocusChanged {
                if (it.hasFocus && !state.focused) scope.launch { view.bringIntoView() }
                state.focused = it.hasFocus
            },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(shape)
                // The remote uses the button; a finger can tap the picture.
                .then(if (rememberIsTv()) Modifier else Modifier.clickable(onClick = fullScreen)),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { c ->
                    TrailerView(c, id, muted = true, controls = false, start = 0, touch = false) { event, value ->
                        when (event) {
                            "playing" -> state.started = true
                            "time" -> state.seconds = value
                            "ended" -> state.stop()
                            "failed" -> state.refused()
                        }
                    }
                },
                update = { it.setMuted(state.muted) },
                onRelease = {
                    it.release()
                    // Scrolled far away: don't start again by itself on the way back.
                    state.stop()
                },
            )
            if (!state.started) {
                AsyncImage(
                    model = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PlainAction(
                if (state.muted) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                stringResource(if (state.muted) R.string.trailer_sound else R.string.mute),
                // (Left went past the details to the Back arrow.)
                Modifier.weight(1f).focusProperties { start = FocusRequester.Cancel },
            ) { state.muted = !state.muted }
            PlainAction(Icons.Filled.Fullscreen, stringResource(R.string.split_full_screen), Modifier.weight(1f), fullScreen)
        }
    }
}

/** Opens the trailer full screen; shown when there is one that isn't already playing on the page. */
@Composable
fun TrailerButton(state: TrailerState) {
    val id = state.id
    if (id == null || state.playing) return
    val context = LocalContext.current
    TrailerAction(Icons.Filled.Movie, stringResource(R.string.trailer), Modifier.fillMaxWidth()) { TrailerActivity.open(context, id, 0) }
}

/** A button under the video, without a border or background. */
@Composable
private fun PlainAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
        modifier = modifier.focusRing(ButtonShape),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TrailerAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = modifier.focusRing(ButtonShape)) {
        Icon(icon, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * YouTube's own player in a web view. [onEvent] gets "playing", "time" (seconds), "ended", and
 * "failed" when YouTube won't play the video here or nothing has started after a while.
 */
@SuppressLint("ViewConstructor", "SetJavaScriptEnabled")
class TrailerView(
    context: Context,
    id: String,
    muted: Boolean,
    controls: Boolean,
    start: Int,
    private val touch: Boolean,
    private val onEvent: (String, Int) -> Unit,
) : FrameLayout(context) {
    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var isMuted = muted
    private var finished = false
    private val giveUp = Runnable { finish("failed") }

    init {
        setBackgroundColor(Color.BLACK)
        // The remote and keyboard go to the app's own buttons.
        if (!touch) descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        try {
            web = WebView(context).also { w ->
                w.setBackgroundColor(Color.BLACK)
                w.isFocusable = touch
                w.settings.javaScriptEnabled = true
                w.settings.domStorageEnabled = true
                w.settings.mediaPlaybackRequiresUserGesture = false
                w.webViewClient = Client()
                w.addJavascriptInterface(Bridge(), "shasha")
                addView(w, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                // YouTube only plays for apps that say who they are, through the page's address.
                w.loadDataWithBaseURL(ORIGIN, page(id, muted, controls, start), "text/html", "utf-8", null)
            }
        } catch (e: Exception) {
            // No working web view on this device (it can also be missing while it's being updated).
            main.post(giveUp)
        }
        main.postDelayed(giveUp, 20_000)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent) = !touch

    fun setMuted(value: Boolean) {
        if (value == isMuted) return
        isMuted = value
        run("sound(${!value})")
    }

    fun togglePlay() = run("toggle()")

    fun seek(seconds: Int) = run("seek($seconds)")

    private fun run(script: String) {
        web?.evaluateJavascript(script, null)
    }

    fun release() {
        finished = true
        main.removeCallbacksAndMessages(null)
        web?.let {
            removeView(it)
            it.destroy()
        }
        web = null
    }

    private fun finish(event: String) {
        if (finished) return
        finished = true
        main.removeCallbacks(giveUp)
        onEvent(event, 0)
    }

    /** The page's frames can all reach this, so it only takes news about the video. */
    private inner class Bridge {
        @JavascriptInterface
        fun event(name: String, value: Int) {
            main.post {
                if (finished) return@post
                when (name) {
                    "playing" -> {
                        main.removeCallbacks(giveUp)
                        onEvent(name, 0)
                    }
                    "time" -> onEvent(name, value)
                    "ended", "failed" -> finish(name)
                }
            }
        }
    }

    private inner class Client : WebViewClient() {
        // The YouTube logo and title open YouTube, not a page in here.
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame) return false
            if (touch && request.hasGesture() && request.url.scheme == "https") {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, request.url))
                } catch (e: ActivityNotFoundException) {
                    // Nothing on this device opens links.
                }
            }
            return true
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // Out of memory, most likely. Without this the whole app would close.
            release()
            finished = false
            finish("failed")
            return true
        }
    }

    private companion object {
        const val ORIGIN = "https://com.azsaidi.shasha"

        fun page(id: String, muted: Boolean, controls: Boolean, start: Int) = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <meta name="referrer" content="strict-origin-when-cross-origin">
            <style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{position:absolute;inset:0;width:100%;height:100%;border:0}</style>
            </head><body><div id="p"></div><script>
            var p, ready = false, wanted = ${if (muted) "false" else "true"};
            function tell(n, v) { shasha.event(n, v | 0) }
            function sound(on) { wanted = on; if (ready) { if (on) { p.unMute(); p.setVolume(100) } else p.mute() } }
            function toggle() { if (ready) { if (p.getPlayerState() == 1) p.pauseVideo(); else p.playVideo() } }
            function seek(s) { if (ready) p.seekTo(Math.max(0, p.getCurrentTime() + s), true) }
            function onYouTubeIframeAPIReady() {
              p = new YT.Player('p', {
                width: '100%', height: '100%', videoId: '$id', host: 'https://www.youtube-nocookie.com',
                playerVars: { autoplay: 1, mute: ${if (muted) 1 else 0}, controls: ${if (controls) 1 else 0}, playsinline: 1, rel: 0, fs: 0,
                  disablekb: 1, iv_load_policy: 3, start: $start, hl: '${Locale.getDefault().language}', origin: '$ORIGIN' },
                events: {
                  onReady: function () { ready = true; sound(wanted); p.playVideo() },
                  onStateChange: function (e) { if (e.data == 1) tell('playing', 0); if (e.data === 0) tell('ended', 0) },
                  onError: function (e) { tell('failed', e.data) }
                }
              });
            }
            setInterval(function () { if (ready && p.getCurrentTime) tell('time', p.getCurrentTime()) }, 500);
            </script><script src="https://www.youtube.com/iframe_api" onerror="tell('failed', 0)"></script></body></html>
        """.trimIndent()
    }
}

/** The trailer full screen, with sound. OK pauses, Left and Right skip, Back closes. */
class TrailerActivity : Activity() {
    private var trailer: TrailerView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(ID) ?: return finish()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val tv = isTelevision()
        val view = TrailerView(this, id, muted = false, controls = !tv, start = intent.getIntExtra(START, 0), touch = !tv) { event, _ ->
            if (event == "ended" || event == "failed") finish()
        }
        trailer = view
        setContentView(view)
    }

    @Suppress("DEPRECATION")
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val view = trailer ?: return super.dispatchKeyEvent(event)
        val action: () -> Unit = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> view::togglePlay
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> ({ view.seek(-10) })
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> ({ view.seek(10) })
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) action()
        return true
    }

    // Left with Home or by a call: nothing should keep talking in the background.
    override fun onStop() {
        super.onStop()
        finish()
    }

    override fun onDestroy() {
        trailer?.release()
        trailer = null
        super.onDestroy()
    }

    companion object {
        private const val ID = "id"
        private const val START = "start"

        fun open(context: Context, id: String, seconds: Int) {
            context.startActivity(Intent(context, TrailerActivity::class.java).putExtra(ID, id).putExtra(START, seconds))
        }
    }
}
