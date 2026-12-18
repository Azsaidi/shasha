package com.azsaidi.shasha.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.filled.Person
import com.azsaidi.shasha.R
import com.azsaidi.shasha.data.Session

/*
 * The phone and tablet layout, the same as on the iPhone: round buttons along the top, a large
 * title that shrinks as the page scrolls, and a floating glass tab bar the page scrolls behind.
 * TVs have the same tabs in the same glass, down the side.
 */

/** Room the last item of a page needs so it can scroll clear of the floating tab bar (0 on TV). */
val LocalTabBarRoom = staticCompositionLocalOf { 0.dp }

/** Links the Sort button at the top with the page that does the sorting (null on TV). */
class PhoneTop {
    /** The page on screen can be sorted (its list has loaded). */
    var canSort by mutableStateOf(false)

    /** It is in another order than usual. */
    var sorted by mutableStateOf(false)
    var showSort by mutableStateOf(false)
}

val LocalPhoneTop = staticCompositionLocalOf<PhoneTop?> { null }

/** What is behind the glass, so it can be drawn again, blurred, inside it. */
private class Backdrop(val layer: GraphicsLayer) {
    var origin = Offset.Zero

    /** Changes as the page scrolls, so the glass follows. */
    var moved by mutableIntStateOf(0)

    val scroll = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            moved++
            return Offset.Zero
        }
    }
}

/** Blurring needs Android 12; before that the glass is simply not see-through. */
private val canBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

private fun Modifier.behindGlass(backdrop: Backdrop): Modifier =
    if (!canBlur) {
        this
    } else {
        this
            .nestedScroll(backdrop.scroll)
            .onGloballyPositioned { backdrop.origin = it.positionInRoot() }
            .drawWithContent {
                backdrop.layer.record { this@drawWithContent.drawContent() }
                drawLayer(backdrop.layer)
            }
    }

/** Brighter at the top, where the light falls. */
internal val GlassEdge = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.26f), Color.White.copy(alpha = 0.07f)))
internal val GlassLight = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.10f), Color.Transparent))

/** A floating glass panel: what is behind it blurred, a dark tint, light along the top and a thin edge. */
private fun Modifier.glassPanel(shape: Shape, backdrop: Backdrop): Modifier = composed {
    val blurred = rememberGraphicsLayer()
    var position by remember { mutableStateOf(Offset.Zero) }
    val tint = MaterialTheme.colorScheme.surfaceContainerHigh
    this
        .shadow(18.dp, shape)
        .clip(shape)
        .onGloballyPositioned { position = it.positionInRoot() }
        .drawBehind {
            drawRect(tint)
            // Reading `moved` draws the glass again whenever the page has scrolled.
            if (canBlur && backdrop.moved >= 0) {
                val radius = 22.dp.toPx()
                blurred.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
                blurred.record {
                    translate(backdrop.origin.x - position.x, backdrop.origin.y - position.y) { drawLayer(backdrop.layer) }
                }
                drawLayer(blurred)
                drawRect(tint.copy(alpha = 0.66f))
            }
            drawRect(GlassLight)
        }
        .border(1.dp, GlassEdge, shape)
        // A tap between two buttons doesn't reach the page behind.
        .pointerInput(Unit) { detectTapGestures { } }
}

/** A round glass button, as along the top on the iPhone. */
@Composable
internal fun GlassButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .padding(horizontal = 5.dp)
            .size(44.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .background(GlassLight)
            .border(1.dp, GlassEdge, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp), tint = if (enabled) tint else tint.copy(alpha = 0.38f))
    }
}

@Composable
private fun RefreshButton() {
    val refreshing = Session.refresh?.done == false
    GlassButton(Icons.Filled.Refresh, stringResource(R.string.refresh_content), enabled = !refreshing) { refreshContent() }
}

/** The bar itself, the gap under it and a little air above. */
private val BAR_ROOM = 92.dp

/** The whole phone screen around the pages. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhoneHome(
    tab: HomeTab,
    onTab: (HomeTab) -> Unit,
    settingsOpen: Boolean,
    onSettings: (Boolean) -> Unit,
    settings: @Composable () -> Unit,
    page: @Composable () -> Unit,
) {
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { Backdrop(layer) }
    val top = remember(tab) { PhoneTop() }
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    val topAndSides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
    // Each tab starts with its large title showing.
    val scroll = key(tab) { TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState()) }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .behindGlass(backdrop)
                .background(MaterialTheme.colorScheme.background)
                .nestedScroll(scroll.nestedScrollConnection),
        ) {
            LargeTopAppBar(
                title = { Text(stringResource(tab.label), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { if (tab == HomeTab.HOME) RefreshButton() },
                actions = {
                    if (tab == HomeTab.LIVE || tab == HomeTab.MOVIES || tab == HomeTab.SERIES) {
                        GlassButton(
                            Icons.AutoMirrored.Filled.Sort,
                            stringResource(R.string.sort_by),
                            enabled = top.canSort,
                            tint = if (top.sorted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        ) { top.showSort = true }
                        RefreshButton()
                    }
                    GlassButton(Icons.Filled.Settings, stringResource(R.string.tab_settings)) { onSettings(true) }
                    GlassButton(
                        Icons.Filled.Person,
                        stringResource(R.string.cloud_account),
                        tint = if (cloudSignedIn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        onClick = LocalOpenProfile.current,
                    )
                    Spacer(Modifier.width(4.dp))
                },
                collapsedHeight = 60.dp,
                expandedHeight = 114.dp,
                windowInsets = topAndSides,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background,
                ),
                scrollBehavior = scroll,
            )
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .windowInsetsPadding(sides),
            ) {
                CompositionLocalProvider(LocalTabBarRoom provides BAR_ROOM + navigationBar, LocalPhoneTop provides top) { page() }
            }
        }
        FloatingTabBar(
            tab,
            onTab,
            backdrop,
            Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(sides)
                .navigationBarsPadding()
                .padding(bottom = 10.dp),
        )
        AnimatedVisibility(settingsOpen, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
            BackHandler(enabled = settingsOpen) { onSettings(false) }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column {
                    TopAppBar(
                        title = { Text(stringResource(R.string.tab_settings), fontWeight = FontWeight.Bold) },
                        actions = {
                            GlassButton(Icons.Filled.Close, stringResource(R.string.close)) { onSettings(false) }
                            Spacer(Modifier.width(4.dp))
                        },
                        windowInsets = topAndSides,
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    )
                    Box(
                        Modifier
                            .weight(1f)
                            .windowInsetsPadding(sides),
                    ) {
                        CompositionLocalProvider(LocalTabBarRoom provides navigationBar) { settings() }
                    }
                }
            }
        }
    }
}

/** The floating tab bar: five equal tabs on glass, the chosen one in a tinted pill. */
@Composable
private fun FloatingTabBar(tab: HomeTab, onTab: (HomeTab) -> Unit, backdrop: Backdrop, modifier: Modifier) {
    val tabs = HomeTab.phone
    val labels = tabs.map { stringResource(it.label) }
    val accent = MaterialTheme.colorScheme.primary
    val plain = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        // Equal widths; narrower on a narrow screen, so the bar never runs off the edges.
        val width = minOf(76.dp, (maxWidth - 12.dp - 2.dp * (tabs.size - 1)) / tabs.size)
        val style = fitAll(labels, MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp), width - 6.dp)
        Row(
            Modifier
                .glassPanel(RoundedCornerShape(34.dp), backdrop)
                .padding(6.dp)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            tabs.forEachIndexed { i, t ->
                val selected = t == tab
                val pill by animateColorAsState(accent.copy(alpha = if (selected) 0.20f else 0f), label = "pill")
                val color by animateColorAsState(if (selected) accent else plain, label = "tab")
                Column(
                    Modifier
                        .width(width)
                        .clip(CircleShape)
                        .background(pill)
                        .selectable(selected = selected, role = Role.Tab) { onTab(t) }
                        .padding(vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(t.icon, contentDescription = null, modifier = Modifier.size(24.dp), tint = color)
                    Spacer(Modifier.height(2.dp))
                    Text(labels[i], style = style, color = color, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/**
 * TV: the tabs and Settings down the side. The one the remote is on is filled in, so nothing is drawn
 * over its icon. [current] goes to the chosen tab; [page] is what's beside the menu.
 */
@Composable
internal fun SideMenu(tab: HomeTab, onTab: (HomeTab) -> Unit, current: FocusRequester, page: FocusRequester, modifier: Modifier) {
    val tabs = HomeTab.tv
    val labels = tabs.map { stringResource(it.label) }
    val accent = MaterialTheme.colorScheme.primary
    val plain = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)
    val width = 80.dp
    val shape = RoundedCornerShape(26.dp)
    val style = fitAll(labels, MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp), width - 10.dp)
    Column(modifier.fillMaxHeight().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        AppLogo(Modifier.size(44.dp))
        Spacer(Modifier.weight(1f))
        Column(
            Modifier
                .clip(RoundedCornerShape(32.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .background(GlassLight)
                .border(1.dp, GlassEdge, RoundedCornerShape(32.dp))
                .padding(6.dp)
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            tabs.forEachIndexed { i, t ->
                val selected = t == tab
                var focused by remember { mutableStateOf(false) }
                val fill by animateColorAsState(
                    if (focused) MaterialTheme.colorScheme.onBackground else accent.copy(alpha = if (selected) 0.20f else 0f),
                    label = "fill",
                )
                val color = if (focused) MaterialTheme.colorScheme.background else if (selected) accent else plain
                Column(
                    Modifier
                        .width(width)
                        .then(if (selected) Modifier.focusRequester(current) else Modifier)
                        // Into the page (towards the content, on either side in Arabic).
                        .focusProperties { end = page }
                        .onFocusChanged { focused = it.isFocused }
                        .clip(shape)
                        .background(fill)
                        .selectable(
                            selected = selected,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                        ) { onTab(t) }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(t.icon, contentDescription = null, modifier = Modifier.size(26.dp), tint = color)
                    Spacer(Modifier.height(3.dp))
                    Text(labels[i], style = style, color = color, maxLines = 1, softWrap = false)
                }
            }
        }
        Spacer(Modifier.weight(1f))
        // As tall as the logo, so the menu is in the middle.
        Spacer(Modifier.height(44.dp))
    }
}

/** [style], smaller if needed so every label fits in [width] (they all get the same size). */
@Composable
private fun fitAll(labels: List<String>, style: TextStyle, width: Dp): TextStyle {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(labels, style, width, density) {
        val room = with(density) { width.toPx() }
        val widest = labels.maxOf { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width }
        if (widest <= room) style else style.copy(fontSize = style.fontSize * (room / widest) * 0.98f)
    }
}

/** Favourites and Downloads on one page, as on the iPhone. */
@Composable
internal fun LibraryTab(showsDownloads: Boolean, onShowDownloads: (Boolean) -> Unit, favourites: @Composable () -> Unit) {
    if (rememberIsTv()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                LibrarySwitch(showsDownloads, onShowDownloads, Modifier.width(340.dp))
                Spacer(Modifier.weight(1f))
                ProfileButton()
            }
            Box(Modifier.weight(1f)) { if (showsDownloads) DownloadsTab() else favourites() }
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        LibrarySwitch(
            showsDownloads,
            onShowDownloads,
            Modifier
                .padding(horizontal = 16.dp)
                .padding(bottom = 8.dp)
                .fillMaxWidth(),
        )
        Box(Modifier.weight(1f)) { if (showsDownloads) DownloadsTab() else favourites() }
    }
}

@Composable
private fun LibrarySwitch(showsDownloads: Boolean, onShowDownloads: (Boolean) -> Unit, modifier: Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    Row(
        modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, GlassEdge, CircleShape)
            .padding(4.dp)
            .selectableGroup(),
    ) {
        for (downloads in listOf(false, true)) {
            val selected = downloads == showsDownloads
            Text(
                stringResource(if (downloads) R.string.tab_downloads else R.string.tab_favourites),
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) accent else MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier
                    .weight(1f)
                    .focusRing(CircleShape)
                    .clip(CircleShape)
                    .background(if (selected) accent.copy(alpha = 0.20f) else Color.Transparent)
                    .selectable(selected = selected, role = Role.Tab) { onShowDownloads(downloads) }
                    .padding(vertical = 9.dp),
            )
        }
    }
}

/** A category to tap in the row above a list. */
@Composable
internal fun PhoneChip(label: String, selected: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    val content = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .height(38.dp)
            .clip(CircleShape)
            .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
            .selectable(selected = selected, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = content)
        Text(label, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
    }
}
