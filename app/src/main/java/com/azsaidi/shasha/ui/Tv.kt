package com.azsaidi.shasha.ui

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope
import android.view.KeyEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** True on Google TV / Android TV. */
fun Context.isTelevision(): Boolean {
    val manager = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    return manager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
}

@Composable
fun rememberIsTv(): Boolean {
    val context = LocalContext.current
    return remember { context.isTelevision() }
}

/** Around the picture and text of a card: on TV, room for [focusRing]. */
@Composable
internal fun cardPadding(): Dp = if (rememberIsTv()) 6.dp else 4.dp

/** Tells the page and list this sits in when it gets focus (see [PageTop], [LastFocus]). */
fun Modifier.reportsFocus(): Modifier = composed {
    // On a page: report this item when it gets focus, so coming back from the side menu lands on it.
    val page = LocalPageTop.current
    // In a list: the same, so coming down from the filters lands on it too.
    val list = LocalLastFocus.current
    val self = remember { FocusRequester() }
    if (page != null) {
        DisposableEffect(page) { onDispose { page.forget(self) } }
    }
    if (list != null) {
        DisposableEffect(list) { onDispose { list.forget(self) } }
    }
    this
        .then(if (page != null || list != null) Modifier.focusRequester(self) else Modifier)
        .onFocusChanged {
            if (it.isFocused) {
                page?.focused(self)
                list?.focused(self)
            }
        }
}

/**
 * Draws a bright outline (and optionally grows slightly) when this element has focus (not when a
 * button inside it does: that has its own). Focus only happens with a remote or keyboard, so phones never see it.
 * Put it before `clickable` in the modifier chain.
 *
 * The outline stays within the element, so it can't reach a neighbour however close that is. It
 * takes up 5dp at the edges: keep text and icons further in than that.
 */
fun Modifier.focusRing(
    shape: CornerBasedShape = RoundedCornerShape(10.dp),
    width: Dp = 3.dp,
    focusedScale: Float = 1f,
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    // Nearly white: easy to spot from across the room.
    val color = MaterialTheme.colorScheme.onBackground
    // A thin dark line within it, or the outline wouldn't show on a light button.
    val gap = MaterialTheme.colorScheme.background
    val scale by animateFloatAsState(if (focused) focusedScale else 1f, label = "focusScale")
    this
        .reportsFocus()
        .onFocusChanged { focused = it.isFocused }
        // Draw the focused item above its neighbours so the enlarged card isn't covered.
        .zIndex(if (focused) 1f else 0f)
        // Scale only when drawing. A graphicsLayer scale changes the item's measured bounds, so
        // lists kept re-scrolling to "bring it into view" while the zoom animated (the jitter).
        .drawWithContent {
            scale(scale) {
                this@drawWithContent.drawContent()
                if (focused) {
                    // [inset]: from the element's edge to the middle of the line.
                    fun line(color: Color, width: Float, inset: Float) = drawRoundRect(
                        color,
                        topLeft = Offset(inset, inset),
                        size = Size(size.width - inset * 2, size.height - inset * 2),
                        cornerRadius = CornerRadius((shape.topStart.toPx(size, this) - inset).coerceAtLeast(0f)),
                        style = Stroke(width),
                    )
                    val outline = width.toPx()
                    line(gap, 3.dp.toPx(), outline + 0.5.dp.toPx())
                    line(color, outline, outline / 2)
                }
            }
        }
}

/**
 * Remembers which item was opened on a screen, so that when you come back (from the player or a
 * detail page) the remote's focus lands on that same item instead of jumping to the menu.
 */
class FocusMemory internal constructor(private val screen: String) {
    val requester = FocusRequester()
    var key by mutableStateOf(saved[screen])
        private set

    /** [key], without making the screen redraw each time focus moves. */
    val lastKey: String? get() = androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { key }
    internal var scope: CoroutineScope? = null

    /** True while this screen is waiting to put focus back on the item that was opened. */
    val isPending: Boolean get() = screen in pending

    /** How many items carry [requester] right now (0: the remembered item isn't on screen). */
    internal var attached = 0

    /** The item last focused (or opened), when it's on screen: where focus coming back into the list goes. */
    fun target(): FocusRequester? = if (attached > 0) requester else null

    /**
     * The item with [itemKey] has focus: remembered by its key, so focus can go back to it after the list was
     * rebuilt (another tab and back: the list kept its place, but focus landed a few rows higher).
     */
    fun focused(itemKey: String) {
        if (key == itemKey) return
        key = itemKey
        saved[screen] = itemKey
    }

    fun opened(itemKey: String) {
        key = itemKey
        saved[screen] = itemKey
        pending.add(screen)
    }

    /**
     * Moves focus to [itemKey] now, e.g. to the neighbour of an item that was just removed, so the
     * remote doesn't end up on nothing (and then the side menu).
     */
    fun moveTo(itemKey: String?) {
        if (itemKey == null) return
        opened(itemKey)
        scope?.launch { restore() }
    }

    internal suspend fun restore() {
        if (screen !in pending) return
        // The item may take a moment to be laid out again (the page's lists loading); retry for a while.
        repeat(40) {
            try {
                requester.requestFocus()
                pending.remove(screen)
                return
            } catch (e: IllegalStateException) {
                delay(75)
            }
        }
        pending.remove(screen)
    }

    companion object {
        private val saved = HashMap<String, String>()
        private val pending = HashSet<String>()
        fun hasPending(): Boolean = pending.isNotEmpty()
    }
}

@Composable
fun rememberFocusMemory(screen: String): FocusMemory {
    val memory = remember(screen) { FocusMemory(screen) }
    val scope = rememberCoroutineScope()
    memory.scope = scope
    val isTv = rememberIsTv()
    // Only needed with a remote; on touch screens the scroll position is already kept.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (isTv) scope.launch { memory.restore() } }
    return memory
}

/**
 * The key to focus after the item with [removedKey] is taken out of [keys]: the next one, or the
 * one before it at the end of the row.
 */
fun neighbourKey(keys: List<String>, removedKey: String): String? {
    val i = keys.indexOf(removedKey)
    if (i < 0) return null
    return keys.getOrNull(i + 1) ?: keys.getOrNull(i - 1)
}

/**
 * Pressing up from the top of this list goes to [target] (the screen's search or sort button)
 * instead of whatever happens to be nearest, which was the side menu or the refresh button.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.upExitTo(target: FocusRequester?): Modifier =
    if (target == null) this
    else this
        .focusProperties { exit = { if (it == FocusDirection.Up) target else FocusRequester.Default } }
        .focusGroup()

/**
 * Where focus lands when it moves into a page from the side menu: the cards (the first one on
 * screen), or the first setting in Settings; not whatever happens to be level with the menu button.
 */
class PageTop {
    val requester = FocusRequester()
    /** True while a control on the current page carries [requester]. */
    var attached by mutableStateOf(false)
        internal set

    /** The item last focused on the page (null once it leaves the screen). */
    private var last: FocusRequester? = null

    internal fun focused(item: FocusRequester) { last = item }
    internal fun forget(item: FocusRequester) { if (last === item) last = null }

    /**
     * For focusProperties.enter: the item you were on (coming back from the side menu), else the
     * cards or first setting, else the normal choice.
     */
    fun target(): FocusRequester = last ?: if (attached) requester else FocusRequester.Default
}

val LocalPageTop = staticCompositionLocalOf<PageTop?> { null }

/**
 * The item last focused in a list or grid, so that moving back into it (down from the filters
 * above it) lands on that item, not on whichever one is nearest the filters (a few rows higher).
 */
class LastFocus {
    private var last: FocusRequester? = null

    internal fun focused(item: FocusRequester) { last = item }
    internal fun forget(item: FocusRequester) { if (last === item) last = null }

    fun target(): FocusRequester = last ?: FocusRequester.Default
}

/** Items with [focusRing] inside report to this; see [returnsToLastFocused]. */
val LocalLastFocus = staticCompositionLocalOf<LastFocus?> { null }

/**
 * Focus coming into this list goes to the item it was last on: [FocusMemory.target] (by key, so also after
 * the list was rebuilt), else [LastFocus].
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.returnsToLastFocused(tracker: LastFocus?, memory: FocusMemory? = null): Modifier =
    if (tracker == null && memory == null) this
    else this.focusProperties { enter = { memory?.target() ?: tracker?.target() ?: FocusRequester.Default } }

/** Marks the control focus goes to when entering the page from the side menu. */
fun Modifier.pageTop(): Modifier = composed {
    val top = LocalPageTop.current
    if (top == null) {
        Modifier
    } else {
        DisposableEffect(top) {
            top.attached = true
            onDispose { top.attached = false }
        }
        Modifier.focusRequester(top.requester)
    }
}.then(this)

/**
 * Attach to the item with [key] so [FocusMemory] can focus it again. Only the item that stops or
 * starts being the remembered one redraws when focus moves (reading [FocusMemory.key] in every
 * card redrew all cards on screen at each press of the remote: the stutter on slow TVs).
 */
fun Modifier.remembered(memory: FocusMemory?, key: String): Modifier =
    if (memory == null) {
        this
    } else {
        this.then(
            Modifier.composed {
                val mine by remember(memory, key) { derivedStateOf { memory.key == key } }
                if (mine) {
                    DisposableEffect(memory) {
                        memory.attached++
                        onDispose { memory.attached-- }
                    }
                    Modifier.focusRequester(memory.requester)
                } else {
                    Modifier
                }
            },
        )
    }

private class RemotePressState {
    var down = false
    var fired = false
    /** True only when this item itself has focus, not a button inside it (like a download icon). */
    var focused = false
}

/**
 * Click and long-press that also work with a TV remote: holding OK (D-pad centre / Enter)
 * for about half a second triggers [onLongClick]; a short press clicks. Touch works as usual.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.pressable(onClick: () -> Unit, onLongClick: (() -> Unit)? = null): Modifier = composed {
    val state = remember { RemotePressState() }
    val latestClick by rememberUpdatedState(onClick)
    val latestLongClick by rememberUpdatedState(onLongClick)
    this
        .onFocusChanged { state.focused = it.isFocused }
        .onPreviewKeyEvent { event ->
            // OK on a button inside the row (e.g. its download icon) belongs to that button.
            if (!state.focused) return@onPreviewKeyEvent false
            val key = event.nativeKeyEvent
            val isOk = key.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                key.keyCode == KeyEvent.KEYCODE_ENTER ||
                key.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
            val longClick = latestLongClick
            if (!isOk || longClick == null) return@onPreviewKeyEvent false
            when (key.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (key.repeatCount == 0) {
                        state.down = true
                        state.fired = false
                    } else if (state.down && !state.fired) {
                        // The remote repeats the key while it's held: that's a long press.
                        state.fired = true
                        longClick()
                    }
                    true
                }
                KeyEvent.ACTION_UP -> {
                    if (state.down && !state.fired) latestClick()
                    state.down = false
                    state.fired = false
                    true
                }
                else -> false
            }
        }
        .combinedClickable(onClick = onClick, onLongClick = onLongClick)
}
