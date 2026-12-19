package com.azsaidi.shasha.player

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.util.Rational
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ProgressBar
import android.widget.Toast
import androidx.media3.ui.DefaultTimeBar
import com.azsaidi.shasha.data.SkipTimes
import com.azsaidi.shasha.data.localizedEpisodeCodes
import com.azsaidi.shasha.data.Language
import kotlin.math.ceil
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.ui.PlayerNotificationManager
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.azsaidi.shasha.R
import com.azsaidi.shasha.data.Cloud
import com.azsaidi.shasha.data.Downloads
import com.azsaidi.shasha.data.EpgEntry
import com.azsaidi.shasha.data.Http
import com.azsaidi.shasha.data.Session
import com.azsaidi.shasha.data.Store
import com.azsaidi.shasha.data.WatchEntry
import com.azsaidi.shasha.data.WatchNext
import com.azsaidi.shasha.data.WatchKind
import com.azsaidi.shasha.ui.formatDuration
import com.azsaidi.shasha.ui.isTelevision
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    private var player: ExoPlayer? = null
    /** Tells the system what's playing (headphone/Bluetooth buttons, car displays, Google TV). */
    private var mediaSession: MediaSession? = null
    /** The playback card in the notification shade and on the lock screen. */
    private var playbackNotification: PlayerNotificationManager? = null
    private lateinit var playerView: PlayerView
    private lateinit var topBar: LinearLayout
    /** Back button and title; the round buttons sit at its end, or on a row of their own when upright. */
    private lateinit var headRow: LinearLayout
    private lateinit var buttonRow: LinearLayout
    private var rotateView: ImageButton? = null
    private lateinit var titleView: TextView
    private lateinit var infoView: TextView
    private lateinit var resizeView: ImageButton
    private lateinit var sleepView: ImageButton
    private lateinit var clarityView: ImageButton
    /** Rebuilds the top end of dull, muffled soundtracks ("Clearer sound"). */
    private var clarity: ClarityProcessor? = null
    private lateinit var curtain: View
    private lateinit var skipBack: TextView
    private lateinit var skipForward: TextView
    private var skipSide = 0
    private var skipTotal = 0
    private var lastSkipAt = 0L
    // Recent touches on the picture, to tell a double-tap that strays onto the previous/next
    // button from a real press of it.
    private var lastTouchAt = 0L
    private var lastTouchX = 0.5f
    private var ignoreTapsUntil = 0L
    private var pendingZap: Runnable? = null
    private var pendingZapAt = 0L
    private var pendingZapSide = 0
    private lateinit var titleCard: LinearLayout
    private lateinit var titleCardText: TextView
    private lateinit var upNextCard: LinearLayout
    private lateinit var upNextTitle: TextView
    private lateinit var upNextCountdown: TextView
    private lateinit var upNextProgress: ProgressBar
    private lateinit var upNextPlay: TextView
    /** "Skip intro" / "Skip recap". */
    private lateinit var skipButton: TextView
    // Live TV: back 30 s, recording, and the way back to live from the kept stream.
    private lateinit var recordView: ImageButton
    private lateinit var pauseRecordView: ImageButton
    private lateinit var liveView: TextView
    /** The channel playing from the kept stream (paused or replaying), or -1 when watching live. */
    private var bufferedIndex = -1
    /** "Skip recap" beside "Skip recap and intro", when the intro follows the recap. */
    private lateinit var skipRecapOnly: TextView
    private lateinit var skipRow: LinearLayout
    /** Where the main button goes: past the intro too, when it follows the recap. */
    private var skipTo = 0L
    private var skipParts: List<SkipTimes.Part> = emptyList()
    private var skipPartsFor = -1
    private var skipShown: SkipTimes.Part? = null
    // Listening for a series' theme (see ThemeMatch).
    private var soundTap: SoundTap? = null
    private val themeMatch by lazy {
        ThemeMatch(java.io.File(filesDir, "themes")) { episodeKey, start, end -> runOnUiThread { themeFound(episodeKey, start, end) } }
    }
    private var listeningTo: String? = null
    private val heldSound = ArrayList<SoundTap.Chunk>()
    private var timeBar: DefaultTimeBar? = null
    private var upNextShownFor = -1
    private var upNextCancelledFor = -1
    /** "Watch credits" pressed: the card comes back only for the last seconds. */
    private var creditsWatchedFor = -1
    /** The episode the card already moved on from (once only, also when the player lags). */
    private var upNextPlayedFor = -1
    private lateinit var upNextImage: android.widget.ImageView
    private lateinit var upNextCancel: TextView
    private var upNextAtCredits = false
    /** A skip button put away with Back: not shown again for that part. */
    private var skipDismissed: SkipTimes.Part? = null
    /** The box at the end of a film ("Back to home") rather than the next episode. */
    private var upNextEnd = false
    private var endDismissedFor = -1
    /** Parts skipped on their own ("Skip intros and recaps" on): each only once, so going back into one plays it. */
    private val autoSkipped = mutableSetOf<SkipTimes.Part>()

    private var items: List<PlayItem> = emptyList()
    private var startIndex = 0
    private val retried = HashSet<Int>()
    /** A live channel that failed or dropped: reconnecting quietly for about half a minute
     *  (providers' channels often drop and come back), switching between TS and HLS. */
    private var liveRetries = 0
    /** A live channel is on (read by the loader thread: see [liveErrorPolicy]). */
    @Volatile private var playingLive = false
    private var liveRetryIndex = -1
    private lateinit var reconnectView: FrameLayout
    private lateinit var reconnectSpinner: LoadingRing
    private lateinit var reconnectText: TextView
    private val liveRetryRunnable = Runnable { retryLive() }
    private val liveSteadyRunnable = Runnable { liveRetries = 0 }
    private var isTv = false
    private var inPip = false

    // Last known position of the current item, refreshed every couple of seconds.
    private var trackedIndex = -1
    private var lastPosition = 0L
    private var lastDuration = 0L

    /** The place last saved. While paused nothing moves, and saving it again would beat a newer one from another device. */
    private var savedPlace = 0L

    /** When this item was last saved here (or had been when it was opened). */
    private var savedAt = 0L
    private var pausedAt = 0L
    private var openJob: Job? = null
    private var ticks = 0

    private val handler = Handler(Looper.getMainLooper())
    private var epgJob: Job? = null

    private val resizeModes by lazy {
        listOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT to getString(R.string.fit),
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM to getString(R.string.fill),
            AspectRatioFrameLayout.RESIZE_MODE_FILL to getString(R.string.stretch),
        )
    }
    private var resizeIndex = 0

    private val sleepOptions = listOf(0, 15, 30, 60, 90, 120)
    private var sleepIndex = 0
    private val sleepRunnable = Runnable {
        player?.pause()
        Toast.makeText(this, getString(R.string.sleep_done), Toast.LENGTH_SHORT).show()
        finish()
    }

    private val ticker = object : Runnable {
        override fun run() {
            track()
            if (++ticks % 5 == 0 && player?.isPlaying == true) saveCurrent()
            handler.postDelayed(this, 2_000)
        }
    }

    /** Checks four times a second whether to show the "next episode" countdown. */
    private val upNextTicker = object : Runnable {
        override fun run() {
            updateUpNext()
            updateSkip()
            handler.postDelayed(this, 250)
        }
    }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val p = player ?: return
            val previous = trackedIndex
            val index = p.currentMediaItemIndex
            playingLive = items.getOrNull(index)?.isLive == true
            // Zapped away from a channel playing from the kept stream: it's live again next time.
            if (bufferedIndex >= 0 && bufferedIndex != index) {
                val was = bufferedIndex
                bufferedIndex = -1
                LiveBuffer.stopReading()
                updateLiveView()
                items.getOrNull(was)?.let { p.replaceMediaItem(was, mediaItem(it, it.url)) }
            }
            if (index != liveRetryIndex) stopLiveRetry()
            if (previous >= 0 && previous != index) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) markFinished(previous)
                else saveItem(previous, lastPosition, lastDuration)
                Cloud.sendNow()
                // A new stream: a download running alongside steps aside until it has started.
                Downloads.streamChanged()
            }
            trackedIndex = index
            lastPosition = 0
            lastDuration = 0
            applyCurrentClarity()
            hideUpNext()
            upNextCancelledFor = -1
            creditsWatchedFor = -1
            upNextPlayedFor = -1
            // A live channel that ends was dropped: it reconnects (below) instead of the player moving on
            // to the next channel by itself (every few seconds on a patchy connection, as in a car).
            p.pauseAtEndOfMediaItems = playingLive
            if (previous >= 0 && previous != index && items.getOrNull(index)?.kind == WatchKind.EPISODE) {
                announceEpisode(index)
            }
            onItemStarted(index)
            updatePipParams()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // Play pressed after the live channel was given up on: a fresh set of tries.
            if (playbackState == Player.STATE_BUFFERING && ::reconnectView.isInitialized &&
                reconnectView.visibility == View.VISIBLE && reconnectSpinner.visibility != View.VISIBLE
            ) {
                liveRetries = 0
                showReconnecting(true)
            }
            // Caught up with what was kept (or the channel stopped coming): live again.
            if (playbackState == Player.STATE_ENDED && bufferedIndex >= 0 && player?.currentMediaItemIndex == bufferedIndex) {
                backToLive()
                return
            }
            // A live channel never ends: the provider dropped it.
            if (playbackState == Player.STATE_ENDED && player?.let { items.getOrNull(it.currentMediaItemIndex)?.isLive } == true) {
                if (!scheduleLiveRetry()) showReconnecting(true, failed = getString(R.string.err_stream_network))
                return
            }
            if (playbackState == Player.STATE_ENDED) {
                player?.let { markFinished(it.currentMediaItemIndex) }
                Cloud.sendNow()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val p = player
            val index = p?.currentMediaItemIndex ?: -1
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && items.getOrNull(index)?.isLive == true) {
                Log.i(TAG, "live: channel ended (kept=${bufferedIndex == index}) → ${if (bufferedIndex == index) "live" else "reconnecting"}")
                if (bufferedIndex == index) backToLive()
                else if (!scheduleLiveRetry()) showReconnecting(true, failed = getString(R.string.err_stream_network))
                return
            }
            if (playWhenReady) {
                playOn()
            } else {
                // Live TV paused: the channel goes on into the kept stream, and plays on from here.
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST && bufferedIndex < 0 &&
                    lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                ) {
                    player?.let { if (items.getOrNull(it.currentMediaItemIndex)?.isLive == true) enterBuffered(currentOffset(), play = false) }
                }
                // Paused: the other devices should go on from here at once.
                pausedAt = android.os.SystemClock.elapsedRealtime()
                track()
                saveCurrent()
                Cloud.sendNow()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            handler.removeCallbacks(liveSteadyRunnable)
            if (isPlaying) {
                showReconnecting(false)
                // Playing steadily for a while: the next drop gets the full set of tries again.
                handler.postDelayed(liveSteadyRunnable, 20_000)
            }
            updatePipParams()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            updatePipParams()
        }

        override fun onPlayerError(error: PlaybackException) {
            handleError(error)
        }
    }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val p = player ?: return
            when (intent?.getStringExtra(EXTRA_COMMAND)) {
                CMD_PLAY_PAUSE -> if (p.isPlaying) {
                    p.pause()
                } else {
                    if (p.playbackState == Player.STATE_IDLE) p.prepare()
                    p.play()
                }
                CMD_NEXT -> changeItem(+1)
                CMD_PREVIOUS -> changeItem(-1)
            }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(Language.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        items = PlayerQueue.items
        startIndex = PlayerQueue.startIndex
        if (items.isEmpty()) {
            finish()
            return
        }
        isTv = isTelevision()
        if (!isTv) applyRotation()

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)

        buildViews()
        hideSystemBars()

        // On TV, Back first hides the on-screen controls, then leaves the player.
        onBackPressedDispatcher.addCallback(this) {
            when {
                isTv && playerView.isControllerFullyVisible -> playerView.hideController()
                // Back on the "next episode" card or a skip button puts it away (as on Netflix).
                isTv && upNextFocused() -> upNextCancel.performClick()
                isTv && skipRow.findFocus() != null -> {
                    skipDismissed = skipShown
                    hideSkip()
                }
                else -> finish()
            }
        }

        addOnPictureInPictureModeChangedListener { info ->
            inPip = info.isInPictureInPictureMode
            playerView.useController = !inPip
            if (inPip) {
                playerView.hideController()
                topBar.visibility = View.GONE
                hideUpNext()
                titleCard.visibility = View.GONE
            }
        }

        ContextCompat.registerReceiver(this, pipReceiver, IntentFilter(ACTION_PIP), ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
    }

    private var receiverRegistered = false

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        themeMatch.close()
        if (receiverRegistered) runCatching { unregisterReceiver(pipReceiver) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (PlayerQueue.items.isEmpty()) return
        releasePlayer()
        items = PlayerQueue.items
        startIndex = PlayerQueue.startIndex
        retried.clear()
        stopLiveRetry()
        playerView.setShowNextButton(items.size > 1)
        playerView.setShowPreviousButton(items.size > 1)
        openPlayer()
    }

    override fun onStart() {
        super.onStart()
        openPlayer()
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, 2_000)
        handler.removeCallbacks(upNextTicker)
        handler.postDelayed(upNextTicker, 250)
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
    }

    override fun onStop() {
        super.onStop()
        openJob?.cancel()
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(upNextTicker)
        releasePlayer()
        // The progress just saved goes to the TV home screen now (the TV may close the app soon).
        WatchNext.syncNow()
        // The PiP window was closed: don't leave an invisible player behind.
        if (inPip) finish()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ enters PiP by itself (auto-enter); older versions need a nudge.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && Store.autoPip && player?.isPlaying == true) enterPip()
    }

    /** The OK press that only brought the controls up: its release mustn't click anything. */
    private var swallowOkUp = false

    private fun isOk(keyCode: Int) =
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

    /**
     * Any press or move while the controls are up starts their hide countdown again. The player
     * only did that for its own buttons, so the top bar (sound, sleep, fit…) and moving between
     * buttons let the controls vanish mid-use. With the hide animation off, showController()
     * just restarts the countdown (it keeps "stay up while paused" too).
     */
    private fun keepControlsUp() {
        if (!inPip && player != null && playerView.isControllerFullyVisible) playerView.showController()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_UP) keepControlsUp()
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) keepControlsUp()
        if (event.action == KeyEvent.ACTION_UP && isOk(event.keyCode) && swallowOkUp) {
            swallowOkUp = false
            return true
        }
        // OK with nothing on screen only brings the controls up. The remote's focus can still sit
        // on a hidden button (Next, after an episode moved on by itself), and OK then pressed it
        // and skipped an episode. Only the "next episode" card's buttons, once moved onto, take it.
        if (event.action == KeyEvent.ACTION_DOWN && isOk(event.keyCode) && player != null && !inPip &&
            !playerView.isControllerFullyVisible && !upNextFocused() && skipRow.findFocus() == null
        ) {
            if (event.repeatCount == 0) {
                playerView.showController()
                playerView.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)?.requestFocus()
            }
            swallowOkUp = true
            return true
        }
        val p = player
        if (p != null && event.action == KeyEvent.ACTION_DOWN) {
            val controlsShown = playerView.isControllerFullyVisible
            val live = items.getOrNull(p.currentMediaItemIndex)?.isLive == true
            val zappable = live && items.size > 1
            val bar = timeBar
            val horizontal = event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
            if (horizontal && !live && bar != null) {
                // Seeking with the remote: small steps for single presses, bigger the longer it's held.
                // The time bar previews the position and only seeks once you stop, so it stays smooth.
                bar.setKeyTimeIncrement(seekStep(event.repeatCount, p.duration))
                if (bar.hasFocus()) return super.dispatchKeyEvent(event)
                if (!controlsShown && upNextCard.visibility != View.VISIBLE) {
                    playerView.showController()
                    bar.requestFocus()
                    return bar.onKeyDown(event.keyCode, event)
                }
            }
            // The "next episode" card doesn't take focus when it appears (OK then skipped to the
            // next episode); Right or Down moves onto its buttons.
            if (upNextShowing() && !controlsShown && !upNextFocused() &&
                (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN)
            ) {
                upNextPlay.requestFocus()
                return true
            }
            when (event.keyCode) {
                KeyEvent.KEYCODE_CHANNEL_UP -> if (zappable) { changeItem(+1); return true }
                KeyEvent.KEYCODE_CHANNEL_DOWN -> if (zappable) { changeItem(-1); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** 10 s per tap; holding the button speeds up to 30 s, 1 min and then 3 min steps. */
    private fun seekStep(repeatCount: Int, duration: Long): Long {
        val step = when {
            repeatCount < 4 -> 10_000L
            repeatCount < 12 -> 30_000L
            repeatCount < 24 -> 60_000L
            else -> 180_000L
        }
        // Keep short videos controllable.
        return if (duration > 0) step.coerceAtMost(maxOf(5_000L, duration / 30)) else step
    }

    // ------------------------------------------------------------------ views

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun buildViews() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        headRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Shown and hidden with the player's controls (see the controller visibility listener).
            visibility = View.GONE
            setPadding(dp(12), dp(12), dp(12), dp(28))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xCC000000.toInt(), 0x00000000),
            )
        }

        val back = ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            imageTintList = darkWhenFocused
            background = buttonBackground(FILL)
            isFocusable = true
            contentDescription = getString(R.string.back)
            setOnClickListener { finish() }
        }

        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
        }
        titleView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            text = items.getOrNull(startIndex)?.title.orEmpty()
        }
        infoView = TextView(this).apply {
            setTextColor(0xCCFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        texts.addView(titleView)
        texts.addView(infoView)

        // Round icon buttons; the name shows as a tooltip / is read out, and a lit button means
        // the setting is on (Clearer sound, a sleep timer, a zoom other than Fit).
        resizeView = roundButton(R.drawable.ic_player_fit, resizeModes[resizeIndex].second) {
            resizeIndex = (resizeIndex + 1) % resizeModes.size
            playerView.resizeMode = resizeModes[resizeIndex].first
            setRoundLabel(resizeView, resizeModes[resizeIndex].second, active = resizeIndex != 0)
            hint(resizeModes[resizeIndex].second)
        }
        sleepView = roundButton(R.drawable.ic_player_sleep, getString(R.string.sleep)) { cycleSleepTimer() }
        clarityView = roundButton(R.drawable.ic_player_sound, getString(R.string.clarity_0)) { showSoundPanel() }
        recordView = roundButton(R.drawable.ic_player_record, getString(R.string.record)) { toggleRecording() }
        pauseRecordView = roundButton(R.drawable.ic_player_pause_record, getString(R.string.pause_and_record)) { pauseAndRecord() }

        headRow.addView(back, LinearLayout.LayoutParams(dp(44), dp(44)))
        headRow.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(headRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        buttonRow.addView(recordView, roundParams())
        buttonRow.addView(pauseRecordView, roundParams())
        buttonRow.addView(clarityView, roundParams())
        buttonRow.addView(sleepView, roundParams())
        buttonRow.addView(resizeView, roundParams())
        // Split: keep this stream and go straight to picking a second one.
        buttonRow.addView(roundButton(R.drawable.ic_player_split, getString(R.string.split_short)) {
            val current = player?.let { items.getOrNull(it.currentMediaItemIndex) }
            if (current != null && MultiView.items.none { it.key == current.key }) MultiView.add(this, current)
            MultiViewActivity.open(this, pick = MultiView.items.size < MultiView.MAX)
            finish()
        }, roundParams())
        if (pipSupported()) buttonRow.addView(roundButton(R.drawable.ic_player_pip, getString(R.string.pip)) { enterPip() }, roundParams())
        // Phones: landscape, portrait or turning with the phone.
        if (!isTv) {
            val rotate = roundButton(R.drawable.ic_player_rotate, rotationLabel()) { cycleRotation() }
            setRoundLabel(rotate, rotationLabel(), active = Store.playerRotation != Store.ROTATION_LANDSCAPE)
            rotateView = rotate
            buttonRow.addView(rotate, roundParams())
        }
        placeTopButtons()

        playerView = PlayerView(this).apply {
            setBackgroundColor(Color.BLACK)
            setShowNextButton(items.size > 1)
            setShowPreviousButton(items.size > 1)
            setShowSubtitleButton(true)
            controllerShowTimeoutMs = 3500
            // No staged hide: with it the buttons fade, but the controller only reports itself
            // hidden ~2 s later (after an extra progress-line stage, invisible on live TV), so the
            // top bar lingered on its own.
            setControllerAnimationEnabled(false)
            resizeMode = resizeModes[resizeIndex].first
            setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
                topBar.visibility = if (inPip) View.GONE else visibility
                updateLiveView(visibility == View.VISIBLE)
                if (visibility != View.VISIBLE) hideSystemBars()
            })
        }

        timeBar = playerView.findViewById(androidx.media3.ui.R.id.exo_progress)
        // Every control gets the same circle as the buttons along the top.
        styleControls(playerView)
        // Play/pause is normally bigger than the buttons beside it: the same size as them instead.
        val previous = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_prev)
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)?.let { play ->
            if (previous == null) return@let
            play.layoutParams = play.layoutParams.apply {
                width = previous.layoutParams.width
                height = previous.layoutParams.height
            }
            play.setPadding(previous.paddingLeft, previous.paddingTop, previous.paddingRight, previous.paddingBottom)
        }

        // Black curtain that fades away when a new episode starts, so the switch isn't abrupt.
        curtain = View(this).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
            visibility = View.GONE
        }

        // "Next episode · S1 E5 · Title" card shown in the middle as the new episode fades in.
        titleCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(18), dp(28), dp(18))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(0xCC101418.toInt())
            }
            visibility = View.GONE
        }
        titleCard.addView(TextView(this).apply {
            text = getString(R.string.next_episode)
            setTextColor(0xFFD5D8DC.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
        })
        titleCardText = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCard.addView(titleCardText)

        // "Next episode" card: from the end credits, or the last seconds when they aren't known.
        // In the app's colours and font: the episode's picture, its name, a countdown line, two buttons.
        upNextCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(18), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(0xF2111214.toInt())
                setStroke(dp(1), 0xFF323539.toInt())
            }
            visibility = View.GONE
        }
        upNextImage = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(12).toFloat())
                }
            }
            setBackgroundColor(0xFF232528.toInt())
        }
        val upNextText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        upNextCountdown = TextView(this).apply {
            setTextColor(0xFFA6AAB0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = appFont(medium = true)
        }
        upNextTitle = TextView(this).apply {
            setTextColor(0xFFF1F2F4.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = appFont(bold = true)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, dp(8))
        }
        upNextProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(0xFFD5D8DC.toInt())
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0xFF3A3D42.toInt())
        }
        val upNextButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        upNextPlay = pill(getString(R.string.play_now)) { if (upNextEnd) backToHome() else playNextNow() }
        upNextCancel = pill(getString(R.string.cancel)) {
            val index = player?.currentMediaItemIndex ?: -1
            if (upNextEnd) {
                // A film: the box doesn't come back.
                endDismissedFor = index
            } else if (upNextAtCredits) {
                // Watch the credits: the countdown comes back for the last seconds.
                creditsWatchedFor = index
            } else {
                upNextCancelledFor = index
                player?.pauseAtEndOfMediaItems = true
            }
            hideUpNext()
        }
        upNextButtons.addView(upNextPlay)
        upNextButtons.addView(upNextCancel, pillParams())
        upNextText.addView(upNextCountdown)
        upNextText.addView(upNextTitle, LinearLayout.LayoutParams(dp(250), ViewGroup.LayoutParams.WRAP_CONTENT))
        upNextText.addView(upNextProgress, LinearLayout.LayoutParams(dp(250), dp(3)))
        upNextText.addView(upNextButtons)
        upNextCard.addView(upNextImage, LinearLayout.LayoutParams(dp(176), dp(99)).apply { marginEnd = dp(16) })
        upNextCard.addView(upNextText)

        root.addView(playerView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        skipBack = skipBubble()
        skipForward = skipBubble()
        root.addView(skipBack, FrameLayout.LayoutParams(dp(150), dp(150), Gravity.CENTER_VERTICAL or Gravity.LEFT).apply { leftMargin = dp(56) })
        root.addView(skipForward, FrameLayout.LayoutParams(dp(150), dp(150), Gravity.CENTER_VERTICAL or Gravity.RIGHT).apply { rightMargin = dp(56) })
        setUpDoubleTap()
        root.addView(curtain, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(titleCard, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        root.addView(
            upNextCard,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(dp(24), dp(24), dp(24), dp(96))
            },
        )
        // Both the same size: only the order (the main one last, nearest the corner) and the
        // remote's focus tell them apart.
        skipButton = pill("") { skipPart() }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        skipRecapOnly = pill(getString(R.string.skip_recap)) { skipPart(recapOnly = true) }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        skipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            addView(skipRecapOnly, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
            addView(skipButton)
        }
        // "● LIVE": red at live, grey when paused or behind; pressing it catches up.
        liveView = pill("LIVE") { backToLive() }.apply {
            contentDescription = getString(R.string.back_to_live)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(20), dp(10), dp(20), dp(10))
            visibility = View.GONE
        }
        root.addView(
            liveView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                setMargins(dp(32), dp(24), dp(24), dp(110))
            },
        )
        root.addView(
            skipRow,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(dp(24), dp(24), dp(32), dp(110))
            },
        )
        // A ring centred on the play button (a little bigger, so it shows around it), the words under it.
        reconnectSpinner = LoadingRing(this, 0xFFD5D8DC.toInt(), dp(3).toFloat())
        reconnectText = TextView(this).apply {
            text = getString(R.string.reconnecting)
            typeface = appFont(medium = true)
            setTextColor(0xFFD5D8DC.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setSingleLine()
        }
        reconnectView = FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = false
            addView(reconnectSpinner, FrameLayout.LayoutParams(dp(72), dp(72), Gravity.CENTER))
            addView(reconnectText, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        root.addView(reconnectView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(topBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        setContentView(root)
    }

    /** Round bubble showing "◀◀ 10 sec" / "▶▶ 10 sec" after a double tap. */
    private fun skipBubble() = TextView(this).apply {
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        textSize = 17f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        textDirection = View.TEXT_DIRECTION_LTR
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0x40FFFFFF)
        }
        alpha = 0f
        visibility = View.GONE
    }

    /**
     * Phones: double-tap the left third to go back 10 s, the right third to go forward. Repeated taps
     * add up (once skipping, single taps on that side keep going).
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setUpDoubleTap() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (SystemClock.elapsedRealtime() < ignoreTapsUntil) return true
                val side = sideOf(e.x)
                if (side != 0 && side == skipSide && isVod()) {
                    skipBy(side)
                    return true
                }
                if (playerView.isControllerFullyVisible) playerView.hideController() else playerView.showController()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (SystemClock.elapsedRealtime() < ignoreTapsUntil) return true
                when (val side = sideOf(e.x)) {
                    0 -> if (playerView.isControllerFullyVisible) playerView.hideController() else playerView.showController()
                    else -> skipBy(side)
                }
                return true
            }
        })
        playerView.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) touchedDown(event.x)
            detector.onTouchEvent(event)
        }
    }

    /** -1 left third, 1 right third, 0 middle. */
    private fun sideOf(x: Float): Int {
        val third = playerView.width / 3f
        return when {
            x < third -> -1
            x > playerView.width - third -> 1
            else -> 0
        }
    }

    private fun isVod(): Boolean {
        val p = player ?: return false
        val item = items.getOrNull(p.currentMediaItemIndex) ?: return false
        return !item.isLive && p.duration != C.TIME_UNSET
    }

    private fun touchedDown(x: Float) {
        val now = SystemClock.elapsedRealtime()
        lastTouchAt = now
        lastTouchX = x
        // Previous/next pressed a moment ago and now the picture: that was a double-tap to skip.
        val zap = pendingZap
        if (zap != null && now - pendingZapAt < 400) {
            handler.removeCallbacks(zap)
            pendingZap = null
            ignoreTapsUntil = now + 600
            skipBy(pendingZapSide)
        }
    }

    /**
     * The controller's previous/next buttons. On films and episodes they wait a moment, and a press
     * that is really half of a double-tap skips 10 s instead of changing (or restarting) the episode.
     */
    private fun zapFromButton(side: Int, exo: ExoPlayer, action: () -> Unit) {
        if (!isVod()) {
            action()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastTouchAt < 400) {
            val touchSide = sideOf(lastTouchX)
            ignoreTapsUntil = now + 600
            skipBy(if (touchSide != 0) touchSide else side)
            return
        }
        pendingZap?.let { handler.removeCallbacks(it) }
        val run = Runnable {
            pendingZap = null
            if (player === exo) action()
        }
        pendingZap = run
        pendingZapAt = now
        pendingZapSide = side
        handler.postDelayed(run, 350)
    }

    /** What the on-screen controls drive: the player, with previous/next going through [zapFromButton]. */
    /**
     * The player as Android's media session sees it: without the list. With channels that is thousands of
     * items, which the session copied to the system on the main thread whenever the list changed: opening a
     * channel froze the app for seconds and the TV closed it (ANR). The remote's next and previous still work.
     */
    private fun sessionPlayer(exo: ExoPlayer): Player = object : ForwardingPlayer(exo) {
        override fun getAvailableCommands(): Player.Commands =
            super.getAvailableCommands().buildUpon().remove(Player.COMMAND_GET_TIMELINE).build()

        override fun isCommandAvailable(command: Int): Boolean =
            command != Player.COMMAND_GET_TIMELINE && super.isCommandAvailable(command)
    }

    private fun controlsPlayer(exo: ExoPlayer): Player = object : ForwardingPlayer(exo) {
        override fun seekToPrevious() = zapFromButton(-1, exo) { exo.seekToPrevious() }
        override fun seekToNext() = zapFromButton(1, exo) { exo.seekToNext() }
        override fun seekToPreviousMediaItem() = zapFromButton(-1, exo) { exo.seekToPreviousMediaItem() }
        override fun seekToNextMediaItem() = zapFromButton(1, exo) { exo.seekToNextMediaItem() }

        // Live TV kept on the device: the player's own -10 / +10 buttons go back in it (and forward
        // again once behind), instead of staying greyed out.
        private fun keptLive() = items.getOrNull(exo.currentMediaItemIndex)?.let { it.isLive && LiveBuffer.channel == it.key } == true
        private fun liveCommand(command: Int) =
            (command == Player.COMMAND_SEEK_BACK && keptLive()) || (command == Player.COMMAND_SEEK_FORWARD && keptLive() && bufferedIndex >= 0)

        override fun isCommandAvailable(command: Int) = liveCommand(command) || super.isCommandAvailable(command)
        override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon()
            .apply {
                if (liveCommand(Player.COMMAND_SEEK_BACK)) add(Player.COMMAND_SEEK_BACK)
                if (liveCommand(Player.COMMAND_SEEK_FORWARD)) add(Player.COMMAND_SEEK_FORWARD)
            }.build()
        override fun seekBack() = if (keptLive()) replay(-10) else super.seekBack()
        override fun seekForward() = if (keptLive()) replay(10) else super.seekForward()
    }

    /** The LIVE pill: with the controls, on a kept live channel; grey while playing from what was kept. */
    private fun updateLiveView(controls: Boolean = playerView.isControllerFullyVisible) {
        if (!::liveView.isInitialized) return
        val p = player
        val item = p?.let { items.getOrNull(it.currentMediaItemIndex) }
        val show = controls && !inPip && item != null && item.isLive && LiveBuffer.channel == item.key
        liveView.visibility = if (show) View.VISIBLE else View.GONE
        val dot = android.text.SpannableString("●  LIVE")
        dot.setSpan(android.text.style.ForegroundColorSpan(if (bufferedIndex >= 0) 0xFF8A8D91.toInt() else 0xFFFF453A.toInt()), 0, 1, 0)
        liveView.text = dot
    }


    private fun skipBy(side: Int) {
        val p = player ?: return
        val item = items.getOrNull(p.currentMediaItemIndex) ?: return
        if (item.isLive || p.duration == C.TIME_UNSET) return
        p.seekTo((p.currentPosition + side * 10_000L).coerceIn(0L, p.duration))
        val now = SystemClock.elapsedRealtime()
        skipTotal = if (skipSide == side && now - lastSkipAt < 1_000) skipTotal + 10 else 10
        skipSide = side
        lastSkipAt = now
        val bubble = if (side > 0) skipForward else skipBack
        val other = if (side > 0) skipBack else skipForward
        other.animate().cancel()
        other.visibility = View.GONE
        bubble.text = (if (side > 0) "▶▶" else "◀◀") + "\n" + formatDuration(this, skipTotal.toDouble())
        bubble.animate().cancel()
        if (bubble.visibility != View.VISIBLE) {
            bubble.visibility = View.VISIBLE
            bubble.alpha = 0f
        }
        bubble.scaleX = 0.85f
        bubble.scaleY = 0.85f
        bubble.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180)
            .withEndAction {
                bubble.animate().alpha(0f).setStartDelay(650).setDuration(300)
                    .withEndAction {
                        bubble.visibility = View.GONE
                        skipSide = 0
                    }
                    .start()
            }
            .start()
    }

    /**
     * The player's own controls get the same look as the buttons along the top: a faint circle,
     * solid white with a dark icon when the remote is on it. On TV the middle buttons
     * also grow a little; the ones along the edge don't (they'd be cut off).
     */
    private fun styleControls(view: View, zoom: Boolean = false) {
        if (view is DefaultTimeBar) return
        if (view is ViewGroup) {
            val middle = zoom || view.id == androidx.media3.ui.R.id.exo_center_controls
            for (i in 0 until view.childCount) styleControls(view.getChildAt(i), middle)
            return
        }
        if (!view.isFocusable || !(view is android.widget.ImageView || view is android.widget.Button)) return
        if (view is android.widget.ImageView) {
            view.background = buttonBackground(FILL)
            view.imageTintList = darkWhenFocused
        } else {
            // The 10-second buttons: the arrow is in front, with the number. Their own background is a
            // ripple that grows past the button once used (the second circle): only ours instead.
            view.background = buttonBackground(FILL)
            view.backgroundTintList = null
            view.foregroundTintList = darkWhenFocused
            (view as TextView).setTextColor(darkWhenFocused)
        }
        if (zoom && isTv) view.setOnFocusChangeListener { v, focused ->
            val scale = if (focused) 1.18f else 1f
            v.animate().scaleX(scale).scaleY(scale).setDuration(120).start()
        }
    }

    /** White, and dark on the white fill of the button the remote is on. */
    private val darkWhenFocused = android.content.res.ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
        intArrayOf(DARK, Color.WHITE),
    )

    private fun pillParams() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        }

    private fun roundParams() = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(10) }

    /**
     * The round buttons go after the title when the screen is wide, and on their own row under it
     * when the phone is upright (they didn't fit next to the title).
     */
    private fun placeTopButtons() {
        val upright = !isTv && resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        (buttonRow.parent as? ViewGroup)?.removeView(buttonRow)
        for (i in 0 until buttonRow.childCount) {
            (buttonRow.getChildAt(i).layoutParams as? LinearLayout.LayoutParams)?.marginStart =
                if (upright && i == 0) 0 else dp(if (upright) 6 else 10)
        }
        if (upright) {
            topBar.addView(
                buttonRow,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.END
                    topMargin = dp(8)
                },
            )
        } else {
            headRow.addView(buttonRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::buttonRow.isInitialized) placeTopButtons()
    }

    private fun rotationLabel(): String = getString(
        when (Store.playerRotation) {
            Store.ROTATION_PORTRAIT -> R.string.rotation_portrait
            Store.ROTATION_AUTO -> R.string.rotation_auto
            else -> R.string.rotation_landscape
        },
    )

    private fun applyRotation() {
        requestedOrientation = when (Store.playerRotation) {
            Store.ROTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            Store.ROTATION_AUTO -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    /** Landscape → portrait → turn with the phone; remembered for next time. */
    private fun cycleRotation() {
        Store.playerRotation = when (Store.playerRotation) {
            Store.ROTATION_LANDSCAPE -> Store.ROTATION_PORTRAIT
            Store.ROTATION_PORTRAIT -> Store.ROTATION_AUTO
            else -> Store.ROTATION_LANDSCAPE
        }
        applyRotation()
        val label = rotationLabel()
        rotateView?.let { setRoundLabel(it, label, active = Store.playerRotation != Store.ROTATION_LANDSCAPE) }
        hint(label)
    }

    /** A round icon button for the top bar. */
    private fun roundButton(icon: Int, label: String, onClick: () -> Unit): ImageButton = ImageButton(this).apply {
        setImageResource(icon)
        scaleType = android.widget.ImageView.ScaleType.CENTER
        isFocusable = true
        setRoundLabel(this, label, active = false)
        setOnClickListener { onClick() }
    }

    /**
     * Name (tooltip, read out) and whether the setting is on (the button is lit). [red]: recording,
     * a red button with a white dot (white with a red dot when selected).
     */
    private fun setRoundLabel(button: ImageButton, label: String, active: Boolean, red: Boolean = false) {
        button.contentDescription = label
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) button.tooltipText = label
        button.background = buttonBackground(if (red) RECORDING else if (active) LIT else FILL)
        button.imageTintList = when {
            red -> android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                intArrayOf(RECORDING, Color.WHITE),
            )
            active -> android.content.res.ColorStateList.valueOf(DARK)
            else -> darkWhenFocused
        }
    }

    private fun pill(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        typeface = appFont(medium = true)
        setTextColor(darkWhenFocused)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(dp(14), dp(7), dp(14), dp(7))
        background = buttonBackground(FILL)
        isFocusable = true
        setOnClickListener { onClick() }
    }

    /** The app's font (Overpass). */
    private fun appFont(medium: Boolean = false, bold: Boolean = false): android.graphics.Typeface? = runCatching {
        androidx.core.content.res.ResourcesCompat.getFont(
            this,
            when {
                bold -> R.font.overpass_semibold
                medium -> R.font.overpass_medium
                else -> R.font.overpass_regular
            },
        )
    }.getOrNull()

    /** Every button in the player: round, solid white when selected with the remote. */
    private fun buttonBackground(fill: Int): StateListDrawable {
        fun shape(color: Int) = GradientDrawable().apply {
            // Round: a circle on the icon buttons, rounded ends on the text ones.
            cornerRadius = dp(100).toFloat()
            setColor(color)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(Color.WHITE))
            addState(intArrayOf(android.R.attr.state_pressed), shape(0x55FFFFFF))
            addState(intArrayOf(), shape(fill))
        }
    }

    /** Titles share a setting: every episode of a series, or one film or channel. */
    private fun clarityKey(item: PlayItem): String = when (item.kind) {
        WatchKind.EPISODE -> "series:${item.seriesId ?: item.streamId}"
        WatchKind.MOVIE -> "movie:${item.streamId}"
        WatchKind.LIVE -> "live:${item.streamId}"
    }

    private fun clarityLabel(s: ClaritySettings?) = getString(
        when (s) {
            null -> R.string.clarity_0
            ClaritySettings.CLEARER -> R.string.clarity_1
            ClaritySettings.MUCH_CLEARER -> R.string.clarity_2
            else -> R.string.clarity_custom
        },
    )

    private fun currentItem(): PlayItem? = player?.let { items.getOrNull(it.currentMediaItemIndex) }

    private fun setClarity(s: ClaritySettings?) {
        val item = currentItem() ?: return
        Store.setClarity(clarityKey(item), s)
        applyClarity(s)
    }

    private fun applyCurrentClarity() {
        val item = currentItem() ?: return
        applyClarity(Store.clarity(clarityKey(item)))
    }

    /** Changes the sound straight away (the processor retunes without a click). */
    private fun applyClarity(s: ClaritySettings?) {
        if (::clarityView.isInitialized) setRoundLabel(clarityView, clarityLabel(s), active = s != null)
        clarity?.settings = s
    }

    /** The Sound panel: presets and sliders, applied as they move, saved for this title. */
    private fun showSoundPanel() {
        val item = currentItem() ?: return
        var current = Store.clarity(clarityKey(item))
        val pad = dp(20)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(12), pad, dp(8))
        }
        val presets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val presetViews = mutableListOf<Pair<TextView, ClaritySettings?>>()
        val sliders = mutableListOf<() -> Unit>()

        fun refresh() {
            for ((view, preset) in presetViews) {
                val on = preset == current
                view.background = buttonBackground(if (on) LIT else FILL)
                if (on) view.setTextColor(DARK) else view.setTextColor(darkWhenFocused)
            }
            sliders.forEach { it() }
        }

        for ((label, preset) in listOf(
            getString(R.string.sound_normal) to null,
            getString(R.string.sound_clearer) to ClaritySettings.CLEARER,
            getString(R.string.sound_much) to ClaritySettings.MUCH_CLEARER,
        )) {
            val v = pill(label) {
                current = preset
                setClarity(preset)
                refresh()
            }
            presetViews += v to preset
            presets.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        column.addView(presets)
        column.addView(TextView(this).apply {
            text = getString(R.string.sound_hint)
            setTextColor(0xFFB4BAC2.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(8), 0, dp(4))
        })

        fun slider(title: Int, max: Float, unit: String?, get: (ClaritySettings) -> Float, set: (ClaritySettings, Float) -> ClaritySettings) {
            val label = TextView(this).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, dp(14), 0, 0)
            }
            val bar = android.widget.SeekBar(this).apply {
                this.max = (max * 10).toInt()
                isFocusable = true
            }
            fun show() {
                val s = current
                val value = get(s ?: ClaritySettings.CLEARER)
                val text = if (unit != null) String.format(java.util.Locale.US, "%.1f %s", value, unit) else "${(value / max * 100).toInt()}%"
                label.text = "${getString(title)}   $text"
                if (bar.progress != (value * 10).toInt()) bar.progress = (value * 10).toInt()
                bar.isEnabled = s != null
                label.alpha = if (s != null) 1f else 0.45f
            }
            bar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val s = current ?: return
                    current = set(s, progress / 10f)
                    setClarity(current)
                    refresh()
                }
                override fun onStartTrackingTouch(seekBar: android.widget.SeekBar) {}
                override fun onStopTrackingTouch(seekBar: android.widget.SeekBar) {}
            })
            sliders += { show() }
            column.addView(label)
            column.addView(bar)
        }
        slider(R.string.sound_dialogue, 10f, "dB", { it.dialogue }) { s, v -> s.copy(dialogue = v) }
        slider(R.string.sound_air, 1.5f, null, { it.air }) { s, v -> s.copy(air = v) }
        slider(R.string.sound_treble, 8f, "dB", { it.treble }) { s, v -> s.copy(treble = v) }
        slider(R.string.sound_mud, 6f, "dB", { it.mud }) { s, v -> s.copy(mud = v) }
        slider(R.string.sound_focus, 1f, null, { it.focus }) { s, v -> s.copy(focus = v) }
        slider(R.string.sound_tame, 1f, null, { it.tame }) { s, v -> s.copy(tame = v) }
        refresh()

        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.sound_title)
            .setView(android.widget.ScrollView(this).apply { addView(column) })
            .setNeutralButton(R.string.sound_reset) { _, _ -> setClarity(ClaritySettings.CLEARER) }
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private var lastHint: Toast? = null

    /**
     * A short message for a button press. Replaces the previous one straight away: Android queues
     * messages, so pressing Sleep or Fit a few times in a row waited for each one to fade first.
     */
    private fun hint(text: String) {
        lastHint?.cancel()
        lastHint = Toast.makeText(this, text, Toast.LENGTH_SHORT).also { it.show() }
    }

    private fun cycleSleepTimer() {
        sleepIndex = (sleepIndex + 1) % sleepOptions.size
        val minutes = sleepOptions[sleepIndex]
        handler.removeCallbacks(sleepRunnable)
        if (minutes == 0) {
            setRoundLabel(sleepView, getString(R.string.sleep), active = false)
            hint(getString(R.string.sleep_off))
        } else {
            handler.postDelayed(sleepRunnable, minutes * 60_000L)
            setRoundLabel(sleepView, getString(R.string.sleep_n, minutes), active = true)
            hint(getString(R.string.sleep_set, minutes))
        }
    }

    // ------------------------------------------------------------------ up next

    private fun nextEpisodeIndex(index: Int): Int? {
        val item = items.getOrNull(index) ?: return null
        val next = items.getOrNull(index + 1) ?: return null
        return if (item.kind == WatchKind.EPISODE && next.kind == WatchKind.EPISODE && next.seriesId == item.seriesId) index + 1 else null
    }

    private fun updateUpNext() {
        val p = player ?: return
        if (inPip) return
        val index = p.currentMediaItemIndex
        val nextIndex = nextEpisodeIndex(index)
        val duration = p.duration
        // A film (nothing comes next): the same box, with "Back to home" and no countdown.
        val end = nextIndex == null && items.getOrNull(index)?.kind == WatchKind.MOVIE && index != endDismissedFor
        if ((nextIndex == null && !end) || duration == C.TIME_UNSET || duration < 60_000 || index == upNextCancelledFor) {
            hideUpNext()
            return
        }
        val position = p.currentPosition
        val remaining = duration - position
        // From the end credits when TheIntroDB knows them, else the last seconds of the episode.
        val credits = if (index == creditsWatchedFor) null else creditsStart(index, duration)
        val from = credits ?: (duration - UP_NEXT_MS)
        if (position < from || remaining < 0) {
            hideUpNext()
            return
        }
        val atCredits = credits != null
        if (upNextShownFor != index || upNextAtCredits != atCredits || upNextEnd != end) {
            upNextShownFor = index
            upNextAtCredits = atCredits
            upNextEnd = end
            val next = items[nextIndex ?: index]
            upNextTitle.text = localizedEpisodeCodes(next.title, this).substringAfter(" · ") + (next.subtitle?.let { " · $it" } ?: "")
            upNextPlay.text = getString(if (end) R.string.back_home else R.string.play_now)
            upNextCancel.text = getString(
                when {
                    atCredits -> R.string.watch_credits
                    end -> R.string.close
                    else -> R.string.cancel
                },
            )
            upNextCountdown.visibility = if (end) View.GONE else View.VISIBLE
            upNextProgress.visibility = if (end) View.GONE else View.VISIBLE
            showImage(upNextImage, next.image)
            // (Also when it is still fading out from a moment ago: that fade's end used to hide it
            // again, leaving an invisible card that kept the remote and counted down.)
            upNextCard.animate().cancel()
            upNextCard.apply {
                if (visibility != View.VISIBLE) {
                    alpha = 0f
                    translationY = dp(40).toFloat()
                }
                visibility = View.VISIBLE
                animate().alpha(1f).translationY(0f).setDuration(350).start()
            }
        }
        // On TV, OK plays the next episode straight away (as on Netflix): the card takes the
        // remote whenever nothing else is on screen.
        if (isTv && !playerView.isControllerFullyVisible && !upNextFocused() && skipRow.findFocus() == null) {
            upNextPlay.requestFocus()
        }
        // The countdown runs with the video (it stops when paused): from the credits, it moves
        // on by itself once it reaches zero, before the episode has ended.
        if (end) return
        val left = minOf(from + UP_NEXT_MS, duration) - position
        upNextCountdown.text = getString(R.string.next_episode_in, ceil(left / 1000.0).toInt().coerceAtLeast(1))
        upNextProgress.progress = (1000 * (1 - left.toFloat() / UP_NEXT_MS)).toInt().coerceIn(0, 1000)
        if (atCredits && left <= 0 && from + UP_NEXT_MS < duration - 1_000 && p.isPlaying) playNextNow()
    }

    /** Where this episode's end credits start, if TheIntroDB knows and the times fit this cut. */
    private fun creditsStart(index: Int, duration: Long): Long? {
        if (skipPartsFor != index) return null
        return skipParts.asSequence()
            .filter { it.kind == SkipTimes.Kind.CREDITS }
            .map {
                // Times from a longer cut (an extended edition): the credits end past this copy's
                // end, so slide them back to end where it ends.
                if (it.end != Long.MAX_VALUE && it.end > duration + 5_000) it.start - (it.end - duration) else it.start
            }
            .firstOrNull { it > duration / 2 && it < duration - UP_NEXT_MS }
    }

    /** "Back to home" at the end of a film: the player closes and the app shows Home. */
    private fun backToHome() {
        hideUpNext()
        com.azsaidi.shasha.ui.GoHome.ask()
        finish()
    }

    private fun playNextNow() {
        val p = player ?: return
        val index = p.currentMediaItemIndex
        if (upNextPlayedFor == index) return
        upNextPlayedFor = index
        hideUpNext()
        p.seekToNextMediaItem()
    }

    private fun showImage(view: android.widget.ImageView, url: String?) {
        view.setImageDrawable(null)
        view.visibility = if (url.isNullOrBlank()) View.GONE else View.VISIBLE
        if (url.isNullOrBlank()) return
        coil.Coil.imageLoader(this).enqueue(
            coil.request.ImageRequest.Builder(this).data(url).size(480).target(view).build(),
        )
    }

    /**
     * Where this film's or episode's intro and recap are: from TheIntroDB, or for a series it doesn't
     * know, heard as the episode plays (its theme, found by comparing earlier episodes).
     */
    private fun loadSkipParts(index: Int, item: PlayItem) {
        skipParts = emptyList()
        skipPartsFor = index
        hideSkip()
        if (item.isLive) return
        // Kept with a download: works without internet, and straight away.
        Downloads.keptSkips(item.key)?.let { skipParts = it }
        val downloaded = Downloads.find(item.kind, item.streamId) != null
        val listen = item.kind == WatchKind.EPISODE && item.seriesId != null
        listeningTo = if (listen) item.key else null
        themeMatch.start(if (listen) skipKey(item) else null, if (listen) item.key else null)
        if (item.kind == WatchKind.EPISODE && item.seriesId != null) {
            val name = item.seriesName ?: item.title.substringBefore(" · ")
            val numbers = episodeNumbers(item)
            if (numbers != null) lifecycleScope.launch {
                val found = SkipTimes.lookUpEpisode(name, numbers.first, numbers.second)
                if (found.isNotEmpty() && skipPartsFor == index) addParts(found)
                if (downloaded) Downloads.keepSkips(item.key, found)
            }
        }
        if (item.kind == WatchKind.MOVIE) {
            val api = Session.api ?: return
            lifecycleScope.launch {
                val tmdb = runCatching { api.vodInfo(item.streamId).tmdbId }.getOrNull() ?: return@launch
                val found = SkipTimes.lookUp(tmdb)
                if (found.isNotEmpty() && skipPartsFor == index) addParts(found)
                if (downloaded) Downloads.keepSkips(item.key, found)
            }
        }
    }

    /** TheIntroDB's times, keeping an intro heard by [themeMatch] when it has none. */
    private fun addParts(found: List<SkipTimes.Part>) {
        val heard = if (found.any { it.kind == SkipTimes.Kind.INTRO }) emptyList() else skipParts.filter { it.kind == SkipTimes.Kind.INTRO }
        skipParts = (found + heard).sortedBy { it.start }
    }

    /** Season and episode: from the item, or read back from its "S1 E2" title (Continue watching, downloads). */
    private fun episodeNumbers(item: PlayItem): Pair<Int, Int>? {
        if (item.season != null && item.episode != null) return item.season to item.episode
        val code = item.title.substringAfterLast(" · ", "").ifEmpty { item.subtitle.orEmpty() }
            .map { if (it in '\u0660'..'\u0669') '0' + (it - '\u0660') else it }.joinToString("")
        val n = Regex("\\d+").findAll(code).map { it.value.toInt() }.toList()
        return if (n.size >= 2) n[0] to n[1] else null
    }

    private fun skipKey(item: PlayItem) = "${item.accountId}:${item.seriesId}"

    /** Passes the episode's sound on to [themeMatch]: sound of the next episode, decoded early, waits until it plays. */
    private fun drainSound() {
        val tap = soundTap ?: return
        heldSound.addAll(tap.drain())
        val key = listeningTo
        val p = player
        if (key == null || p == null) {
            heldSound.clear()
            return
        }
        val position = p.currentPosition
        val now = System.currentTimeMillis()
        val it = heldSound.iterator()
        while (it.hasNext()) {
            val chunk = it.next()
            if (kotlin.math.abs(chunk.mediaMs - position) < 10_000) {
                themeMatch.feed(key, chunk)
                it.remove()
            } else if (now - chunk.arrivedAt > 30_000) {
                it.remove()
            }
        }
    }

    /** The series' theme was heard in this episode: that's the intro, unless TheIntroDB gave times. */
    private fun themeFound(episodeKey: String, start: Long, end: Long) {
        val item = currentItem() ?: return
        if (item.key != episodeKey || skipPartsFor != player?.currentMediaItemIndex) return
        if (skipParts.any { it.kind == SkipTimes.Kind.INTRO }) return
        skipParts = (skipParts + SkipTimes.Part(SkipTimes.Kind.INTRO, start, end)).sortedBy { it.start }
    }

    private fun updateSkip() {
        drainSound()
        val p = player ?: return
        if (inPip || skipPartsFor != p.currentMediaItemIndex || p.duration == C.TIME_UNSET) {
            hideSkip()
            return
        }
        val position = p.currentPosition
        val part = skipParts.firstOrNull {
            // Times past the end belong to a different cut of the episode: not these.
            it.kind != SkipTimes.Kind.CREDITS && it.end < p.duration && position >= it.start && position < it.end - 2_000
        }
        if (part == null || part == skipDismissed) {
            hideSkip()
            return
        }
        if (skipShown == part) {
            // On TV the main button keeps the remote whenever nothing else is on screen: also when
            // it came up while the controls were showing (an episode started with Next, say).
            if (isTv && !playerView.isControllerFullyVisible && !upNextFocused() && skipRow.findFocus() == null) {
                skipButton.requestFocus()
            }
            return
        }
        skipShown = part
        // The intro right after the recap: the main button skips both.
        val intro = if (part.kind == SkipTimes.Kind.RECAP) {
            skipParts.firstOrNull {
                it.kind == SkipTimes.Kind.INTRO && it.end < p.duration && it.start >= part.end - 5_000 && it.start - part.end <= 30_000
            }
        } else {
            null
        }
        skipTo = intro?.end ?: part.end
        skipButton.text = getString(
            when {
                intro != null -> R.string.skip_recap_intro
                part.kind == SkipTimes.Kind.RECAP -> R.string.skip_recap
                else -> R.string.skip_intro
            },
        )
        if (Store.autoSkip && autoSkipped.add(part)) {
            p.seekTo(skipTo.coerceAtMost((p.duration - 1_000).coerceAtLeast(0)))
            hideSkip()
            return
        }
        skipRecapOnly.visibility = if (intro != null) View.VISIBLE else View.GONE
        skipRow.apply {
            visibility = View.VISIBLE
            alpha = 0f
            animate().alpha(1f).setDuration(250).start()
        }
        // On TV, OK skips it straight away (as on Netflix) while nothing else is on screen.
        if (isTv && !playerView.isControllerFullyVisible && !upNextFocused()) skipButton.requestFocus()
    }

    private fun skipPart(recapOnly: Boolean = false) {
        val p = player ?: return
        val part = skipShown ?: return
        val target = if (recapOnly) part.end else skipTo
        p.seekTo(target.coerceAtMost((p.duration - 1_000).coerceAtLeast(0)))
        hideSkip()
        // The remote goes back to play/pause.
        if (isTv) {
            playerView.showController()
            playerView.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)?.requestFocus()
        }
    }

    private fun hideSkip() {
        if (skipShown == null && skipRow.visibility != View.VISIBLE) return
        skipShown = null
        if (skipRow.findFocus() != null && isTv) playerView.requestFocus()
        skipRow.animate().cancel()
        skipRow.visibility = View.GONE
    }

    private fun hideUpNext() {
        if (upNextShownFor == -1 && upNextCard.visibility != View.VISIBLE) return
        val wasShown = upNextShownFor != -1
        upNextShownFor = -1
        // The remote leaves the card as it goes (else Back and OK kept going to its buttons).
        if (upNextCard.findFocus() != null && isTv) playerView.requestFocus()
        if (upNextCard.visibility == View.VISIBLE && wasShown) {
            upNextCard.animate().cancel()
            upNextCard.animate().alpha(0f).translationY(dp(40).toFloat()).setDuration(250)
                .withEndAction { if (upNextShownFor == -1) upNextCard.visibility = View.GONE }
                .start()
        }
    }

    /** The "next episode" card is on screen (not fading out). */
    private fun upNextShowing() = upNextShownFor != -1 && upNextCard.visibility == View.VISIBLE

    /** The remote is on the card's buttons, and the card is really there. */
    private fun upNextFocused() = upNextShowing() && upNextCard.findFocus() != null

    /** Fades the new episode in from black and shows its title for a moment. */
    private fun announceEpisode(index: Int) {
        if (inPip) return
        val item = items.getOrNull(index) ?: return
        curtain.animate().cancel()
        curtain.visibility = View.VISIBLE
        curtain.alpha = 1f
        curtain.animate().alpha(0f).setStartDelay(250).setDuration(900)
            .withEndAction { curtain.visibility = View.GONE }
            .start()

        titleCardText.text = localizedEpisodeCodes(item.title, this).substringAfter(" · ") + (item.subtitle?.let { "\n$it" } ?: "")
        titleCard.animate().cancel()
        titleCard.visibility = View.VISIBLE
        titleCard.alpha = 0f
        titleCard.scaleX = 0.94f
        titleCard.scaleY = 0.94f
        titleCard.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(150).setDuration(350)
            .withEndAction {
                titleCard.animate().alpha(0f).setStartDelay(2200).setDuration(500)
                    .withEndAction { titleCard.visibility = View.GONE }
                    .start()
            }
            .start()
    }

    // ------------------------------------------------------------------ playback

    /** Media controls in the notification shade and on the lock screen while something plays. */
    private fun startPlaybackNotification(exo: ExoPlayer) {
        playbackNotification?.setPlayer(null)
        val adapter = object : PlayerNotificationManager.MediaDescriptionAdapter {
            override fun getCurrentContentTitle(player: Player): CharSequence =
                player.mediaMetadata.title ?: getString(R.string.app_name)

            override fun getCurrentContentText(player: Player): CharSequence? = player.mediaMetadata.artist

            override fun createCurrentContentIntent(player: Player): PendingIntent? =
                PendingIntent.getActivity(
                    this@PlayerActivity, 1,
                    Intent(this@PlayerActivity, PlayerActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )

            override fun getCurrentLargeIcon(
                player: Player,
                callback: PlayerNotificationManager.BitmapCallback,
            ): android.graphics.Bitmap? {
                val uri = player.mediaMetadata.artworkUri ?: return null
                lifecycleScope.launch {
                    val request = coil.request.ImageRequest.Builder(this@PlayerActivity)
                        .data(uri)
                        .allowHardware(false)
                        .size(512)
                        .build()
                    val drawable = runCatching { coil.Coil.imageLoader(this@PlayerActivity).execute(request).drawable }.getOrNull()
                    (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.let { callback.onBitmap(it) }
                }
                return null
            }
        }
        playbackNotification = runCatching {
            PlayerNotificationManager.Builder(this, PLAYBACK_NOTIFICATION_ID, PLAYBACK_CHANNEL_ID)
                .setChannelNameResourceId(R.string.now_playing)
                .setMediaDescriptionAdapter(adapter)
                .build()
                .apply {
                    setUseNextActionInCompactView(true)
                    setUsePreviousActionInCompactView(true)
                    setUseFastForwardAction(false)
                    setUseRewindAction(false)
                    setSmallIcon(R.drawable.ic_stat_play)
                    mediaSession?.let { session ->
                        (session.sessionCompatToken.token as? android.media.session.MediaSession.Token)?.let { setMediaSessionToken(it) }
                    }
                    setPlayer(exo)
                }
        }.getOrNull()
    }

    private fun mediaItem(item: PlayItem, url: String): MediaItem {
        // The channel itself (not a playlist): reconnected quietly if the provider's connection drops.
        if (item.isLive && url.startsWith("http") && !url.endsWith(".m3u8", true)) LiveBuffer.liveUrls += url
        val builder = MediaItem.Builder()
            .setUri(url)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(item.title)
                    .setArtist(item.subtitle)
                    .apply { item.image?.let { runCatching { setArtworkUri(android.net.Uri.parse(it)) } } }
                    .build()
            )
        if (url.endsWith(".m3u8", ignoreCase = true)) builder.setMimeType(MimeTypes.APPLICATION_M3U8)
        return builder.build()
    }

    private fun savedPosition(item: PlayItem): Long {
        if (item.isLive) return 0
        val entry = Session.historyEntry(item.kind, item.streamId) ?: return 0
        return if (!entry.finished && entry.position > 10_000) entry.position else 0
    }

    /** Starts the player, once the place to go on from is the newest: it may have been stopped on another device a moment ago. */
    private fun openPlayer() {
        openJob?.cancel()
        val start = items.getOrNull(startIndex)
        if (player != null || start == null || start.isLive || PlayerQueue.fromStart || Cloud.fresh()) {
            initializePlayer()
            return
        }
        openJob = lifecycleScope.launch {
            Cloud.ready()
            initializePlayer()
        }
    }

    private fun opened(item: PlayItem, position: Long) {
        savedPlace = position
        savedAt = Session.historyEntry(item.kind, item.streamId)?.updatedAt ?: 0L
        pausedAt = 0L
    }

    /** Playing on after a pause: if it was watched on another device meanwhile, goes on from there. */
    private fun playOn() {
        val item = items.getOrNull(trackedIndex) ?: return
        if (item.isLive || pausedAt == 0L || android.os.SystemClock.elapsedRealtime() - pausedAt < 10_000) return
        pausedAt = 0L
        if (Cloud.fresh()) {
            playedElsewhere(item)
            return
        }
        // (Not saving meanwhile, which would beat the newer place.)
        ticks = 0
        lifecycleScope.launch {
            Cloud.ready()
            playedElsewhere(item)
        }
    }

    private fun playedElsewhere(item: PlayItem) {
        val p = player ?: return
        if (items.getOrNull(trackedIndex) !== item || p.currentMediaItemIndex != trackedIndex) return
        val entry = Session.historyEntry(item.kind, item.streamId) ?: return
        if (entry.updatedAt == savedAt || entry.finished || entry.position <= 10_000) return
        if (kotlin.math.abs(entry.position - p.currentPosition) < 5_000) return
        p.seekTo(entry.position)
        savedPlace = entry.position
        savedAt = entry.updatedAt
    }

    private fun initializePlayer() {
        if (player != null || items.isEmpty()) return

        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(Http.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(20_000)
            .setReadTimeoutMs(30_000)
        LiveBuffer.init(this)
        // Live channels are also kept on the device as they play (pause, instant replay, recording).
        val mediaSourceFactory = DefaultMediaSourceFactory(DefaultDataSource.Factory(this, LiveBuffer.wrap(httpFactory)))
            .setLoadErrorHandlingPolicy(liveErrorPolicy)

        val clarityProcessor = ClarityProcessor()
        clarity = clarityProcessor
        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): androidx.media3.exoplayer.audio.AudioSink =
                SoundTap(
                    androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .setAudioProcessors(arrayOf(clarityProcessor))
                        .build(),
                ).also { soundTap = it }
        }.setEnableDecoderFallback(true)
        val exo = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(mediaSourceFactory)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        exo.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true,
        )

        val start = items[startIndex]
        val startPosition = when {
            start.isLive -> C.TIME_UNSET
            PlayerQueue.fromStart -> 0L
            else -> savedPosition(start)
        }
        PlayerQueue.fromStart = false

        playingLive = items.getOrNull(startIndex)?.isLive == true
        exo.setMediaItems(items.map { mediaItem(it, it.url) }, startIndex, startPosition)
        exo.pauseAtEndOfMediaItems = playingLive
        exo.addListener(listener)
        exo.prepare()
        exo.playWhenReady = true

        playerView.player = controlsPlayer(exo)
        mediaSession?.release()
        mediaSession = runCatching {
            MediaSession.Builder(this, sessionPlayer(exo)).setId("shasha-${System.nanoTime()}").build()
        }.getOrNull()
        startPlaybackNotification(exo)
        player = exo
        // After `player` is set: it reads the current item from it (before, the saved setting was skipped).
        applyCurrentClarity()
        // Downloads wait while we stream on plans that allow only one connection.
        Downloads.setStreaming(items.any { it.url.startsWith("http") })
        trackedIndex = startIndex
        lastPosition = 0
        lastDuration = 0
        opened(start, startPosition.coerceAtLeast(0L))
        onItemStarted(startIndex, seekToSaved = false)
        updatePipParams()
        // Start with the full controls (top bar included), for channels as for films and episodes;
        // they hide together after a few seconds.
        if (!inPip) playerView.showController()
    }

    private fun releasePlayer() {
        val p = player ?: return
        saveRecording()
        bufferedIndex = -1
        LiveBuffer.reset(null)
        if (::liveView.isInitialized) liveView.visibility = View.GONE
        stopLiveRetry()
        pendingZap?.let { handler.removeCallbacks(it) }
        pendingZap = null
        track()
        saveCurrent()
        Cloud.sendNow()
        startIndex = p.currentMediaItemIndex.coerceIn(0, items.lastIndex)
        p.removeListener(listener)
        clarity = null
        playbackNotification?.setPlayer(null)
        playbackNotification = null
        mediaSession?.release()
        mediaSession = null
        p.release()
        player = null
        Downloads.setStreaming(false)
        playerView.player = null
        epgJob?.cancel()
    }

    private fun onItemStarted(index: Int, seekToSaved: Boolean = true) {
        val item = items.getOrNull(index) ?: return
        loadSkipParts(index, item)
        titleView.text = localizedEpisodeCodes(item.title, this)
        recordView.visibility = if (item.isLive) View.VISIBLE else View.GONE
        pauseRecordView.visibility = if (item.isLive && !LiveBuffer.recording) View.VISIBLE else View.GONE
        if (LiveBuffer.recording) setRoundLabel(recordView, getString(R.string.stop_recording), active = true, red = true)
        if (item.isLive) keepLive(index, item) else if (LiveBuffer.channel != null) {
            saveRecording()
            LiveBuffer.reset(null)
        }
        updateLiveView()
        if (item.isLive) {
            record(item, 0, 0)
            loadEpg(item)
        } else {
            epgJob?.cancel()
            infoView.text = item.subtitle.orEmpty()
            infoView.visibility = if (item.subtitle.isNullOrBlank()) View.GONE else View.VISIBLE
            if (seekToSaved) {
                val saved = savedPosition(item)
                if (saved > 0) player?.seekTo(saved)
                opened(item, saved)
            }
        }
    }

    private fun changeItem(step: Int) {
        val p = player ?: return
        val count = items.size
        if (count < 2) return
        val target = ((p.currentMediaItemIndex + step) % count + count) % count
        p.seekToDefaultPosition(target)
        if (p.playbackState == Player.STATE_IDLE) p.prepare()
        p.play()
        if (!inPip) {
            topBar.visibility = View.VISIBLE
            playerView.showController()
        }
    }

    // ------------------------------------------------------------------ history

    private fun track() {
        val p = player ?: return
        val index = p.currentMediaItemIndex
        if (index != trackedIndex) return
        val duration = p.duration
        lastPosition = p.currentPosition
        lastDuration = if (duration == C.TIME_UNSET || duration < 0) 0 else duration
    }

    private fun saveCurrent() {
        if (trackedIndex >= 0) saveItem(trackedIndex, lastPosition, lastDuration)
    }

    private fun saveItem(index: Int, position: Long, duration: Long) {
        val item = items.getOrNull(index) ?: return
        if (item.isLive || position <= 0 || kotlin.math.abs(position - savedPlace) < 1_000) return
        savedPlace = position
        // In the end credits (when TheIntroDB knows where they start) counts as the end too: a film
        // stopped during ten minutes of credits leaves Continue watching.
        val inCredits = creditsStart(index, duration)?.let { position >= it } == true
        val nearEnd = duration > 0 && (inCredits || position >= duration - 60_000 || position >= duration * 0.95)
        if (nearEnd) markFinished(index, duration) else record(item, position, duration)
        savedAt = Session.historyEntry(item.kind, item.streamId)?.updatedAt ?: 0L
    }

    private fun markFinished(index: Int, duration: Long = 0) {
        val item = items.getOrNull(index) ?: return
        if (item.isLive) return
        val knownDuration = duration.takeIf { it > 0 } ?: Session.historyEntry(item.kind, item.streamId)?.duration ?: 0
        record(item, 0, knownDuration, finished = true)
        // Put the following episode in "Continue watching" as up next.
        val next = items.getOrNull(index + 1)
        if (item.kind == WatchKind.EPISODE && next != null && next.seriesId == item.seriesId) {
            val existing = Session.historyEntry(next.kind, next.streamId)
            if (existing == null || existing.finished || existing.position <= 10_000) {
                record(next, 0, 0, upNext = true, at = System.currentTimeMillis() + 1)
            }
        } else if (item.kind == WatchKind.EPISODE) {
            // Last episode the player had (end of a season): find what follows in the series.
            Playback.markNextAcrossSeasons(this, item)
        }
    }

    private fun record(
        item: PlayItem,
        position: Long,
        duration: Long,
        finished: Boolean = false,
        upNext: Boolean = false,
        at: Long = System.currentTimeMillis(),
    ) {
        // Recordings are files on this device only: not in the history other devices get.
        if (item.streamId.startsWith("rec-")) return
        val episode = item.kind == WatchKind.EPISODE
        Session.record(
            item.accountId,
            WatchEntry(
                kind = item.kind,
                streamId = item.streamId,
                title = if (episode) item.seriesName ?: item.title else item.title,
                subtitle = if (episode) {
                    item.title.substringAfter(" · ", item.title) + (item.subtitle?.let { " · $it" } ?: "")
                } else item.subtitle,
                image = item.image,
                extension = item.extension,
                seriesId = item.seriesId,
                seriesName = item.seriesName,
                position = position,
                duration = duration,
                finished = finished,
                upNext = upNext,
                updatedAt = at,
            ),
        )
    }

    // ------------------------------------------------------------------ TV guide

    private fun loadEpg(item: PlayItem) {
        epgJob?.cancel()
        infoView.visibility = View.GONE
        val api = Session.api ?: return
        if (Session.account?.id != item.accountId) return
        epgJob = lifecycleScope.launch {
            val entries = runCatching { api.shortEpg(item.streamId) }.getOrDefault(emptyList())
            showEpg(entries)
            // Refresh when the current programme ends.
            val now = System.currentTimeMillis()
            val current = entries.firstOrNull { now >= it.start && now < it.end }
            if (current != null) {
                delay((current.end - now).coerceAtLeast(30_000))
                val playing = player?.let { items.getOrNull(it.currentMediaItemIndex) }
                if (playing == item) loadEpg(item)
            }
        }
    }

    private fun showEpg(entries: List<EpgEntry>) {
        val now = System.currentTimeMillis()
        val time = DateFormat.getTimeInstance(DateFormat.SHORT)
        val current = entries.firstOrNull { now >= it.start && now < it.end }
        val next = entries.firstOrNull { it.start >= (current?.end ?: now) }
        val lines = ArrayList<String>()
        if (current != null) {
            lines.add(getString(R.string.epg_now, current.title, time.format(Date(current.start)), time.format(Date(current.end))))
        }
        if (next != null) lines.add(getString(R.string.epg_next, next.title, time.format(Date(next.start))))
        infoView.text = lines.joinToString("\n")
        infoView.visibility = if (lines.isEmpty()) View.GONE else View.VISIBLE
    }

    // ------------------------------------------------------------------ live: pause, replay, record

    /** A live channel started: kept on the device as it plays (a new file for a new channel). */
    private fun keepLive(index: Int, item: PlayItem) {
        if (bufferedIndex == index) return // the kept stream just replaced it
        if (LiveBuffer.channel != item.key) {
            saveRecording()
            LiveBuffer.reset(item.key)
            setRoundLabel(recordView, getString(R.string.record), active = false)
            pauseRecordView.visibility = View.VISIBLE
        }
        LiveBuffer.copyLive(true)
    }

    /** The second of the channel at the player's time 0, playing from what was kept. */
    private var keptStart = Double.NaN

    /**
     * The second of the channel on screen, by its own clock: where the player's time 0 is, plus its
     * position (the player reads some seconds ahead of the picture, so not what came in last).
     */
    private fun screenTime(): Double {
        val p = player ?: return LiveBuffer.newestTime()
        // A playlist (HLS) has its own times: not counted from the start of the connection.
        val hls = p.currentMediaItem?.localConfiguration?.uri?.path?.endsWith(".m3u8", true) == true
        val start = if (bufferedIndex >= 0) keptStart else if (hls) Double.NaN else LiveBuffer.playerStartTime()
        if (!start.isNaN()) return start + p.currentPosition / 1000.0
        val ahead = (p.bufferedPosition - p.currentPosition).coerceAtLeast(0)
        return LiveBuffer.newestTime() - ahead / 1000.0
    }

    /** Where in the kept stream the picture on screen is. */
    private fun currentOffset(): Long = LiveBuffer.offsetAt(screenTime() - LiveBuffer.leadSeconds())

    /** Plays the kept stream from [offset] (the player's time 0 is then that second of the channel). */
    private fun playKept(index: Int, item: PlayItem, offset: Long) {
        keptStart = LiveBuffer.startTimeFrom(offset)
        player?.replaceMediaItem(index, mediaItem(item, LiveBuffer.uriAt(offset).toString()))
    }

    /** Plays the kept stream from [offset] while the channel goes on into it. */
    private fun enterBuffered(offset: Long, play: Boolean) {
        val p = player ?: return
        val index = p.currentMediaItemIndex
        val item = items.getOrNull(index) ?: return
        if (!item.isLive || LiveBuffer.channel != item.key || !LiveBuffer.ready()) return
        LiveBuffer.copyLive(false)
        bufferedIndex = index
        stopLiveRetry()
        // Receiving on its own from now (retrying until the player's connection has closed).
        LiveBuffer.startReading(item.url)
        playKept(index, item, offset)
        p.prepare()
        p.playWhenReady = play
        updateLiveView()
        Log.i(TAG, "live: playing kept stream from $offset of ${LiveBuffer.written} (second ${"%.1f".format(keptStart)} of ${"%.1f".format(LiveBuffer.newestTime())}, rate ${LiveBuffer.byteRate().toLong()} B/s), play=$play")
    }

    /** Back (or, behind live, forward) [seconds] in the channel; forward past live is live. */
    private fun replay(seconds: Int) {
        val p = player ?: return
        val item = items.getOrNull(p.currentMediaItemIndex) ?: return
        if (!item.isLive || LiveBuffer.channel != item.key || !LiveBuffer.ready()) {
            hint(getString(R.string.replay_not_yet))
            return
        }
        val time = screenTime() + seconds
        if (seconds > 0 && LiveBuffer.newestTime() - time < 6) {
            backToLive()
            return
        }
        val target = LiveBuffer.offsetAt(time - LiveBuffer.leadSeconds())
        if (bufferedIndex >= 0) {
            playKept(bufferedIndex, item, target)
            p.prepare()
            p.play()
        } else {
            enterBuffered(target, play = true)
        }
    }

    private fun backToLive() {
        val p = player ?: return
        val index = bufferedIndex
        if (index < 0) return
        bufferedIndex = -1
        LiveBuffer.stopReading()
        updateLiveView()
        val item = items.getOrNull(index) ?: return
        LiveBuffer.copyLive(true)
        p.replaceMediaItem(index, mediaItem(item, item.url))
        p.prepare()
        p.play()
    }

    private fun toggleRecording() {
        if (LiveBuffer.recording) {
            saveRecording()
            return
        }
        val p = player ?: return
        val item = items.getOrNull(p.currentMediaItemIndex) ?: return
        if (!item.isLive || LiveBuffer.channel != item.key) return
        // From the picture on screen (a second back, so it starts with a whole picture), and as
        // long as it runs (in picture, not in what happened to be downloaded meanwhile).
        recordStart = screenTime() - 1
        val from = LiveBuffer.offsetAt(recordStart - LiveBuffer.leadSeconds())
        recordStartedAt = SystemClock.elapsedRealtime()
        LiveBuffer.startRecording(from)
        Log.i(TAG, "live: recording from second ${"%.1f".format(recordStart)} of ${"%.1f".format(LiveBuffer.newestTime())} (byte $from of ${LiveBuffer.written}, kept=${bufferedIndex >= 0})")
        pauseRecordView.visibility = View.GONE
        recordingTitle = item.title
        recordingImage = item.image
        recordingAccount = item.accountId
        setRoundLabel(recordView, getString(R.string.stop_recording), active = true, red = true)
        hint(getString(R.string.recording_started))
    }

    /** Pauses the picture and records from it: watch on later from here, or from Downloads. */
    private fun pauseAndRecord() {
        if (!LiveBuffer.recording) toggleRecording()
        if (!LiveBuffer.recording) return
        player?.let { if (it.playWhenReady) it.pause() }
    }

    /** The second of the channel the recording starts at: it ends as many seconds later as it ran. */
    private var recordStart = 0.0
    private var recordStartedAt = 0L
    private val TAG = "ShashaTV"
    private var recordingTitle = ""
    private var recordingImage: String? = null
    private var recordingAccount = ""

    /** The recording so far goes to Downloads (copied in the background). */
    private fun saveRecording() {
        if (!LiveBuffer.recording) return
        val seconds = (SystemClock.elapsedRealtime() - recordStartedAt) / 1000.0 + 1
        val end = LiveBuffer.offsetAt(recordStart + seconds - LiveBuffer.leadSeconds())
        val part = LiveBuffer.takeRecording(end)
        Log.i(TAG, "live: recording ends at $end of ${LiveBuffer.written} (${seconds.toInt()} s) → ${if (part == null) "nothing" else "saving"}")
        if (::recordView.isInitialized) setRoundLabel(recordView, getString(R.string.record), active = false)
        if (::pauseRecordView.isInitialized && player?.let { items.getOrNull(it.currentMediaItemIndex)?.isLive } == true) {
            pauseRecordView.visibility = View.VISIBLE
        }
        if (part == null) {
            hint(getString(R.string.recording_failed))
            return
        }
        val stamp = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date())
        val title = "$recordingTitle — $stamp"
        val image = recordingImage
        val account = recordingAccount
        val app = applicationContext
        LiveBuffer.saving.launch {
            val file = Downloads.recordingFile()
            val ok = file != null && part.copyTo(file)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                Log.i(TAG, "live: recording copied=$ok to ${file?.path}")
                if (ok && file != null) Downloads.addRecording(file, title, image, account)
                else file?.delete()
                Toast.makeText(app, if (ok) app.getString(R.string.recording_saved) else app.getString(R.string.recording_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ------------------------------------------------------------------ errors

    private fun handleError(error: PlaybackException) {
        val p = player ?: return
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            p.seekToDefaultPosition()
            p.prepare()
            return
        }

        // Playing the kept stream failed: back to the channel itself.
        if (bufferedIndex >= 0 && p.currentMediaItemIndex == bufferedIndex) {
            backToLive()
            return
        }
        // Live channel failed or dropped: keep trying for a while (TS and HLS in turn).
        val item = items.getOrNull(p.currentMediaItemIndex)
        if (item != null && item.isLive && scheduleLiveRetry()) return

        val status = (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
        val message = when {
            item?.isLive == true && status == 503 -> getString(R.string.err_channel_off)
            else -> errorMessage(error)
        }
        // A live channel that never came back: the reason stays on screen, not a passing toast.
        if (item?.isLive == true) showReconnecting(true, failed = message)
        else Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    /** Another try at the live channel after a short wait; false once the tries are used up. */
    private fun scheduleLiveRetry(): Boolean {
        val p = player ?: return false
        val index = p.currentMediaItemIndex
        if (index != liveRetryIndex) {
            liveRetryIndex = index
            liveRetries = 0
        }
        if (liveRetries > LIVE_RETRY_DELAYS.size) {
            showReconnecting(false)
            return false
        }
        Downloads.liveDropped()
        // A single drop (the provider closing the connection) reconnects at once, quietly: the ring
        // and "Reconnecting…" only if it isn't back within a few seconds.
        val first = liveRetries == 0
        val delay = if (first) 300L else LIVE_RETRY_DELAYS[liveRetries - 1]
        liveRetries++
        if (first) {
            handler.removeCallbacks(showReconnectingLater)
            handler.postDelayed(showReconnectingLater, 3_000)
        } else showReconnecting(true)
        handler.removeCallbacks(liveRetryRunnable)
        handler.postDelayed(liveRetryRunnable, delay)
        return true
    }

    private fun retryLive() {
        val p = player ?: return
        val index = p.currentMediaItemIndex
        val item = items.getOrNull(index) ?: return
        if (!item.isLive || index != liveRetryIndex) return
        // Odd tries in the other format: one of them often works when the other doesn't.
        val url = if (liveRetries % 2 == 0) otherLiveFormat(item.url) ?: item.url else item.url
        p.replaceMediaItem(index, mediaItem(item, url))
        p.prepare()
        p.play()
    }

    /**
     * On a live channel the player tries a failed request once more, not 3 to 6 times: the
     * reconnecting above takes over sooner, and gives up after about 30 s instead of a minute.
     */
    private val liveErrorPolicy = object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            if (playingLive && info.errorCount > 1) return C.TIME_UNSET
            return super.getRetryDelayMsFor(info)
        }
    }

    private fun otherLiveFormat(url: String): String? = when {
        url.endsWith(".m3u8") -> url.dropLast(5) + ".ts"
        url.endsWith(".ts") -> url.dropLast(3) + ".m3u8"
        else -> null
    }

    private fun stopLiveRetry() {
        handler.removeCallbacks(liveRetryRunnable)
        handler.removeCallbacks(liveSteadyRunnable)
        liveRetryIndex = -1
        liveRetries = 0
        if (::reconnectView.isInitialized) showReconnecting(false)
    }

    /** The ring and "Reconnecting…" under the play button; with [failed], that reason instead. */
    private val showReconnectingLater = Runnable { if (liveRetryIndex >= 0 && player?.isPlaying != true) showReconnecting(true) }

    private fun showReconnecting(on: Boolean, failed: String? = null) {
        handler.removeCallbacks(showReconnectingLater)
        if (on) {
            reconnectSpinner.visibility = if (failed == null) View.VISIBLE else View.GONE
            reconnectText.text = failed ?: getString(R.string.reconnecting)
            reconnectText.isSingleLine = failed == null
            reconnectText.maxWidth = dp(440)
            reconnectText.gravity = Gravity.CENTER
            placeReconnecting()
            // The play button may not be laid out yet (controls hidden): again once it is.
            reconnectView.post { placeReconnecting() }
        }
        reconnectView.visibility = if (on) View.VISIBLE else View.GONE
    }

    /**
     * The ring centred on the play button and a little bigger (on TV, bigger than the button
     * zoomed in when the remote is on it), the words under it. Placed from the button's layout
     * position, which the zoom doesn't move; with the controls hidden, the middle, where it shows.
     */
    private fun placeReconnecting() {
        val play = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)
        val box = reconnectView
        val buttonSize = play?.width?.takeIf { it > 0 } ?: dp(56)
        val size = (buttonSize * (if (isTv) 1.18f else 1f)).toInt() + dp(14)
        if (reconnectSpinner.layoutParams.width != size) {
            reconnectSpinner.layoutParams = (reconnectSpinner.layoutParams as FrameLayout.LayoutParams).apply {
                width = size
                height = size
            }
        }
        var dx = 0f
        var dy = 0f
        if (play != null && play.isShown && play.width > 0 && box.width > 0) {
            // The button's centre in the box, from the layout positions up to their shared parent.
            var x = play.width / 2f
            var y = play.height / 2f
            var v: View = play
            val common = box.parent as? View
            while (v !== common) {
                x += v.left + v.translationX
                y += v.top + v.translationY
                val parent = v.parent as? View ?: break
                x -= parent.scrollX
                y -= parent.scrollY
                v = parent
            }
            if (v === common) {
                dx = x - (box.left + box.width / 2f)
                dy = y - (box.top + box.height / 2f)
            }
        }
        reconnectSpinner.translationX = dx
        reconnectSpinner.translationY = dy
        reconnectText.translationX = dx
        reconnectText.translationY = dy + size / 2f + dp(22)
    }

    private fun errorMessage(error: PlaybackException): String {
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> getString(R.string.err_stream_refused)
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> getString(R.string.err_stream_network)
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> getString(R.string.err_stream_format)
            else -> getString(R.string.err_stream_generic, error.errorCodeName)
        }
    }

    // ------------------------------------------------------------------ picture-in-picture

    private fun pipSupported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !pipSupported()) return
        runCatching { enterPictureInPictureMode(pipParams()) }
    }

    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !pipSupported()) return
        runCatching { setPictureInPictureParams(pipParams()) }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun pipParams(): PictureInPictureParams {
        val p = player
        val builder = PictureInPictureParams.Builder()

        val size = p?.videoSize
        val ratio = if (size != null && size.width > 0 && size.height > 0) {
            val raw = size.width * size.pixelWidthHeightRatio / size.height
            when {
                raw > 2.39f -> Rational(239, 100)
                raw < 1 / 2.39f -> Rational(100, 239)
                else -> Rational((raw * 1000).toInt(), 1000)
            }
        } else {
            Rational(16, 9)
        }
        builder.setAspectRatio(ratio)

        val actions = ArrayList<RemoteAction>()
        if (items.size > 1) actions.add(pipAction(CMD_PREVIOUS, R.drawable.ic_pip_prev, getString(R.string.previous), 1))
        val playing = p?.isPlaying == true
        actions.add(
            pipAction(
                CMD_PLAY_PAUSE,
                if (playing) R.drawable.ic_pip_pause else R.drawable.ic_pip_play,
                getString(if (playing) R.string.pause else R.string.play),
                2,
            )
        )
        if (items.size > 1) actions.add(pipAction(CMD_NEXT, R.drawable.ic_pip_next, getString(R.string.next), 3))
        builder.setActions(actions)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(Store.autoPip && playing)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun pipAction(command: String, icon: Int, label: String, requestCode: Int): RemoteAction {
        val intent = Intent(ACTION_PIP).setPackage(packageName).putExtra(EXTRA_COMMAND, command)
        val pending = PendingIntent.getBroadcast(
            this, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return RemoteAction(Icon.createWithResource(this, icon), label, label, pending)
    }

    private fun hideSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private companion object {
        /** Waits between tries at a live channel that failed: about half a minute in all. */
        private val LIVE_RETRY_DELAYS = longArrayOf(1_500, 2_500, 4_000, 6_000, 8_000, 10_000)
        /** A setting that's on, and progress. */
        val LIT = 0xFFD5D8DC.toInt()
        /** The record button while recording. */
        val RECORDING = 0xFFE53935.toInt()

        /** A button's fill when it isn't selected. */
        val FILL = 0x33FFFFFF
        /** Icons and text on it. */
        val DARK = 0xFF131416.toInt()
        const val ACTION_PIP = "com.azsaidi.shasha.PIP_CONTROL"
        const val EXTRA_COMMAND = "command"
        const val CMD_PLAY_PAUSE = "play_pause"
        const val CMD_NEXT = "next"
        const val CMD_PREVIOUS = "previous"
        const val UP_NEXT_MS = 15_000L
        private const val PLAYBACK_NOTIFICATION_ID = 4202
        private const val PLAYBACK_CHANNEL_ID = "playback"
    }
}

/** Spinning ring (the same on every Android version: the system spinner can't be made bigger on some). */
private class LoadingRing(context: Context, color: Int, private val stroke: Float) : View(context) {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = android.graphics.Paint.Cap.ROUND
        this.color = color
    }
    private val oval = android.graphics.RectF()
    private val spin = android.animation.ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 900
        repeatCount = android.animation.ValueAnimator.INFINITE
        interpolator = android.view.animation.LinearInterpolator()
        addUpdateListener { invalidate() }
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        val half = stroke / 2
        oval.set(half, half, width - half, height - half)
        canvas.drawArc(oval, spin.animatedValue as Float - 90f, 260f, false, paint)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) { if (!spin.isStarted) spin.start() } else spin.cancel()
    }

    override fun onDetachedFromWindow() {
        spin.cancel()
        super.onDetachedFromWindow()
    }
}
