package com.azsaidi.shasha.ui

import android.content.Context
import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.azsaidi.shasha.R
import kotlinx.coroutines.delay

/** The buttons drawn on the remote. */
enum class RemoteKey { UP, DOWN, LEFT, RIGHT, OK, BACK, HOME, PLAY, VOL_UP, VOL_DOWN, CH_UP, CH_DOWN }

private fun remoteKeyOf(code: Int): RemoteKey? = when (code) {
    KeyEvent.KEYCODE_DPAD_UP -> RemoteKey.UP
    KeyEvent.KEYCODE_DPAD_DOWN -> RemoteKey.DOWN
    KeyEvent.KEYCODE_DPAD_LEFT -> RemoteKey.LEFT
    KeyEvent.KEYCODE_DPAD_RIGHT -> RemoteKey.RIGHT
    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> RemoteKey.OK
    KeyEvent.KEYCODE_BACK -> RemoteKey.BACK
    KeyEvent.KEYCODE_HOME -> RemoteKey.HOME
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> RemoteKey.PLAY
    KeyEvent.KEYCODE_VOLUME_UP -> RemoteKey.VOL_UP
    KeyEvent.KEYCODE_VOLUME_DOWN -> RemoteKey.VOL_DOWN
    KeyEvent.KEYCODE_CHANNEL_UP -> RemoteKey.CH_UP
    KeyEvent.KEYCODE_CHANNEL_DOWN -> RemoteKey.CH_DOWN
    else -> null
}

private enum class ControlsMode(@StringRes val label: Int, val icon: ImageVector) {
    WATCHING(R.string.controls_watching, Icons.Filled.Movie),
    LIVE(R.string.controls_live, Icons.Filled.LiveTv),
    BROWSING(R.string.controls_browsing, Icons.Filled.GridView),
}

/** One line of the list: which buttons ([label] names them) and what they do. */
private class Tip(val keys: Set<RemoteKey>, @StringRes val label: Int, @StringRes val text: Int)

private val arrowsUpDown = setOf(RemoteKey.UP, RemoteKey.DOWN)
private val arrowsLeftRight = setOf(RemoteKey.LEFT, RemoteKey.RIGHT)
private val volume = setOf(RemoteKey.VOL_UP, RemoteKey.VOL_DOWN)

private fun tipsFor(mode: ControlsMode): List<Tip> = when (mode) {
    ControlsMode.WATCHING -> listOf(
        Tip(setOf(RemoteKey.OK), R.string.key_ok, R.string.tip_watch_ok),
        Tip(arrowsLeftRight, R.string.key_left_right, R.string.tip_watch_seek),
        Tip(arrowsUpDown, R.string.key_up_down, R.string.tip_watch_up_down),
        Tip(setOf(RemoteKey.BACK), R.string.key_back, R.string.tip_watch_back),
        Tip(setOf(RemoteKey.RIGHT, RemoteKey.DOWN), R.string.key_right_down, R.string.tip_watch_next),
        Tip(setOf(RemoteKey.OK), R.string.key_ok, R.string.tip_watch_skip),
        Tip(volume, R.string.key_volume, R.string.tip_volume),
    )
    ControlsMode.LIVE -> listOf(
        Tip(arrowsUpDown, R.string.key_up_down, R.string.tip_live_zap),
        Tip(setOf(RemoteKey.CH_UP, RemoteKey.CH_DOWN), R.string.key_channel, R.string.tip_live_zap),
        Tip(setOf(RemoteKey.OK), R.string.key_ok, R.string.tip_live_ok),
        Tip(setOf(RemoteKey.BACK), R.string.key_back, R.string.tip_watch_back),
        Tip(volume, R.string.key_volume, R.string.tip_volume),
    )
    ControlsMode.BROWSING -> listOf(
        Tip(arrowsUpDown + arrowsLeftRight, R.string.key_arrows, R.string.tip_browse_move),
        Tip(setOf(RemoteKey.OK), R.string.key_ok, R.string.tip_browse_open),
        Tip(setOf(RemoteKey.OK), R.string.key_hold_ok, R.string.tip_browse_hold),
        Tip(setOf(RemoteKey.BACK), R.string.key_back, R.string.tip_browse_back),
        Tip(setOf(RemoteKey.HOME), R.string.key_home, R.string.tip_home),
    )
}

/** What [key] does in [mode], for the line under the title when it's pressed. */
@StringRes
private fun explain(mode: ControlsMode, key: RemoteKey): Int =
    tipsFor(mode).firstOrNull { key in it.keys }?.text ?: when (key) {
        RemoteKey.HOME -> R.string.tip_home
        RemoteKey.PLAY -> R.string.tip_play
        RemoteKey.VOL_UP, RemoteKey.VOL_DOWN -> R.string.tip_volume
        else -> R.string.tip_unused
    }

/** The remote paired with the TV (Bluetooth), by its name; null for the TV's own infrared one. */
private fun connectedRemote(context: Context): String? = runCatching {
    InputDevice.getDeviceIds().toList()
        .mapNotNull { InputDevice.getDevice(it) }
        .filter { device ->
            !device.isVirtual &&
                (device.sources and InputDevice.SOURCE_DPAD == InputDevice.SOURCE_DPAD ||
                    device.sources and InputDevice.SOURCE_KEYBOARD == InputDevice.SOURCE_KEYBOARD) &&
                (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || device.isExternal)
        }
        .map { it.name.trim() }
        .firstOrNull { name -> name.isNotEmpty() && listOf("virtual", "gpio", "hdmi", "cec", "uinput").none { name.contains(it, ignoreCase = true) } }
}.getOrNull()

/**
 * Settings → Controls (TV): a remote drawn on the left, and what its buttons do while watching,
 * on live TV and while browsing. Moving onto a line lights its buttons up; pressing a button on
 * the real remote lights it up and says what it does.
 */
@Composable
fun ControlsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val remoteName = remember { connectedRemote(context) }
    var mode by remember { mutableStateOf(ControlsMode.WATCHING) }
    var focusedTip by remember { mutableStateOf<Tip?>(null) }
    var pressed by remember { mutableStateOf<RemoteKey?>(null) }
    var presses by remember { mutableStateOf(0) }
    var explained by remember { mutableStateOf<RemoteKey?>(null) }
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
    // A pressed button stays lit for a moment.
    LaunchedEffect(presses) {
        if (pressed != null) {
            delay(450)
            pressed = null
        }
    }
    val tips = tipsFor(mode)
    val lit = focusedTip?.keys ?: tips.flatMap { it.keys }.toSet()

    Row(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                    remoteKeyOf(event.nativeKeyEvent.keyCode)?.let {
                        pressed = it
                        explained = it
                        presses++
                    }
                }
                false // the press still does what it does (moving, going back)
            }
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(40.dp),
    ) {
        Column(
            Modifier.width(220.dp).fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            RemoteDrawing(lit, pressed)
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.SettingsRemote, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    remoteName ?: stringResource(R.string.controls_tv_remote),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }

        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.focusRing(CircleShape)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                }
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.controls), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            }
            // What the last pressed button does here.
            val pressedKey = explained
            Text(
                if (pressedKey == null) stringResource(R.string.controls_press_hint)
                else stringResource(explain(mode, pressedKey)),
                style = MaterialTheme.typography.titleMedium,
                color = if (pressedKey == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(start = 8.dp, top = 6.dp, bottom = 16.dp).height(48.dp),
                maxLines = 2,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ControlsMode.entries.forEachIndexed { i, m ->
                    TvGlassPill(
                        stringResource(m.label),
                        m.icon,
                        onClick = { mode = m },
                        modifier = Modifier
                            .then(if (i == 0) Modifier.focusRequester(firstFocus) else Modifier)
                            .onFocusChanged { if (it.isFocused) { mode = m; focusedTip = null } },
                        selected = mode == m,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                tips.forEach { tip -> TipRow(tip, highlighted = explained != null && explained in tip.keys) { focused -> focusedTip = if (focused) tip else if (focusedTip == tip) null else focusedTip } }
            }
        }
    }
}

@Composable
private fun TipRow(tip: Tip, highlighted: Boolean, onFocus: (Boolean) -> Unit) {
    val background by animateColorAsState(
        if (highlighted) Color.White.copy(alpha = 0.08f) else Color.Transparent,
        label = "tip",
    )
    Row(
        Modifier
            .fillMaxWidth()
            .onFocusChanged { onFocus(it.isFocused) }
            .focusRing(RoundedCornerShape(12.dp))
            .focusable()
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .widthIn(min = 120.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White.copy(alpha = 0.10f))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(tip.label), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.width(16.dp))
        Text(stringResource(tip.text), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
    }
}

// ---- The remote ----

// Clear steps on a dark remote: unused buttons dark, the ones that do something here mid-grey,
// the one just pressed white.
private val RemoteBody = Color(0xFF121214)
private val KeyIdle = Color(0xFF2A2A2E)
private val KeyLit = Color(0xFF6E6E76)

@Composable
private fun keyFill(key: RemoteKey, lit: Set<RemoteKey>, pressed: RemoteKey?): Color {
    val target = when {
        pressed == key -> Color.White
        key in lit -> KeyLit
        else -> KeyIdle
    }
    return animateColorAsState(target, label = "key").value
}

@Composable
private fun keyContent(key: RemoteKey, lit: Set<RemoteKey>, pressed: RemoteKey?): Color = animateColorAsState(
    when {
        pressed == key -> Color.Black
        key in lit -> Color.White
        else -> Color.White.copy(alpha = 0.35f)
    },
    label = "keyText",
).value

@Composable
private fun RemoteDrawing(lit: Set<RemoteKey>, pressed: RemoteKey?) {
    val shape = RoundedCornerShape(80.dp)
    Box(
        Modifier
            .width(160.dp)
            .height(420.dp)
            .clip(shape)
            .background(RemoteBody)
            .background(GlassLight)
            .border(1.5.dp, Color.White.copy(alpha = 0.22f), shape),
    ) {
        Column(
            Modifier.fillMaxSize().padding(vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // The power light (just for looks).
            Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFFE53935).copy(alpha = 0.8f)))
            DPad(lit, pressed)
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                RoundKey(RemoteKey.BACK, Icons.AutoMirrored.Filled.ArrowBack, lit, pressed)
                RoundKey(RemoteKey.HOME, Icons.Filled.Home, lit, pressed)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Rocker(RemoteKey.VOL_UP, RemoteKey.VOL_DOWN, "VOL", lit, pressed)
                Rocker(RemoteKey.CH_UP, RemoteKey.CH_DOWN, "CH", lit, pressed)
            }
        }
    }
}

@Composable
private fun RoundKey(key: RemoteKey, icon: ImageVector, lit: Set<RemoteKey>, pressed: RemoteKey?) {
    val scale by animateFloatAsState(if (pressed == key) 1.15f else 1f, label = "keyScale")
    Box(
        Modifier.size(42.dp).scale(scale).clip(CircleShape).background(keyFill(key, lit, pressed)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = keyContent(key, lit, pressed), modifier = Modifier.size(22.dp))
    }
}

/** A volume or channel rocker: + at the top, − at the bottom. */
@Composable
private fun Rocker(up: RemoteKey, down: RemoteKey, label: String, lit: Set<RemoteKey>, pressed: RemoteKey?) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.width(40.dp).clip(RoundedCornerShape(20.dp)),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(Modifier.fillMaxWidth().height(38.dp).background(keyFill(up, lit, pressed)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null, tint = keyContent(up, lit, pressed), modifier = Modifier.size(20.dp))
            }
            Box(Modifier.fillMaxWidth().height(38.dp).background(keyFill(down, lit, pressed)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = keyContent(down, lit, pressed), modifier = Modifier.size(20.dp))
            }
        }
        Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = Color.White.copy(alpha = 0.7f), modifier = Modifier.padding(top = 6.dp))
    }
}

/** The ring of arrows with OK in the middle. */
@Composable
private fun DPad(lit: Set<RemoteKey>, pressed: RemoteKey?) {
    val right = keyFill(RemoteKey.RIGHT, lit, pressed)
    val down = keyFill(RemoteKey.DOWN, lit, pressed)
    val left = keyFill(RemoteKey.LEFT, lit, pressed)
    val up = keyFill(RemoteKey.UP, lit, pressed)
    val ok = keyFill(RemoteKey.OK, lit, pressed)
    val arrowColors = listOf(RemoteKey.RIGHT, RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.UP).map { keyContent(it, lit, pressed) }
    val okText = keyContent(RemoteKey.OK, lit, pressed)
    val body = RemoteBody
    val okScale by animateFloatAsState(if (pressed == RemoteKey.OK) 1.1f else 1f, label = "okScale")
    Box(contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(124.dp)) {
            val gap = 4f
            // Right, down, left, up: a quarter each, centred on its direction (0° is to the right).
            listOf(right, down, left, up).forEachIndexed { i, color ->
                drawArc(color, startAngle = -45f + i * 90f + gap / 2, sweepAngle = 90f - gap, useCenter = true)
            }
            drawCircle(body, radius = size.minDimension * 0.29f)
            arrowColors.forEachIndexed { i, color -> drawArrow(i * 90f, color) }
        }
        Box(
            Modifier.size(56.dp).scale(okScale).clip(CircleShape).background(ok),
            contentAlignment = Alignment.Center,
        ) {
            Text("OK", color = okText, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
    }
}

/** A small arrow near the ring's edge, pointing at [degrees] (0: right, 90: down). */
private fun DrawScope.drawArrow(degrees: Float, color: Color) {
    val c = center
    val r = size.minDimension / 2
    rotate(degrees, c) {
        val tip = Offset(c.x + r * 0.86f, c.y)
        val back = r * 0.13f
        val path = Path().apply {
            moveTo(tip.x, tip.y)
            lineTo(tip.x - back, tip.y - back)
            lineTo(tip.x - back, tip.y + back)
            close()
        }
        drawPath(path, color)
    }
}
