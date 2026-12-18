package com.azsaidi.shasha.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material3.RadioButton
import com.azsaidi.shasha.data.AutoTranslate
import com.azsaidi.shasha.data.Connectivity
import com.azsaidi.shasha.data.Downloads
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.azsaidi.shasha.data.FavouriteSort
import com.azsaidi.shasha.data.HomeLayout
import com.azsaidi.shasha.data.SearchQuery
import com.azsaidi.shasha.data.HomeRow
import com.azsaidi.shasha.data.sortedFavourites
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import com.azsaidi.shasha.BuildConfig
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material.icons.filled.SystemUpdate
import com.azsaidi.shasha.data.Updater
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import com.azsaidi.shasha.R
import com.azsaidi.shasha.data.Category
import com.azsaidi.shasha.data.ContentType
import com.azsaidi.shasha.data.Language
import com.azsaidi.shasha.data.Library
import com.azsaidi.shasha.data.Session
import com.azsaidi.shasha.data.Store
import com.azsaidi.shasha.data.StreamItem
import com.azsaidi.shasha.player.MultiView
import com.azsaidi.shasha.player.Playback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.runtime.CompositionLocalProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.exp

internal enum class HomeTab(@StringRes val label: Int, val icon: ImageVector) {
    HOME(R.string.tab_home, Icons.Filled.Home),
    LIVE(R.string.tab_live, Icons.Filled.LiveTv),
    MOVIES(R.string.tab_movies, Icons.Filled.Movie),
    SERIES(R.string.tab_series, Icons.Filled.VideoLibrary),
    LIBRARY(R.string.library, Icons.Filled.CollectionsBookmark),
    SETTINGS(R.string.tab_settings, Icons.Filled.Settings);

    companion object {
        /** The floating bar on phones (Settings is at the top right). */
        val phone = listOf(HOME, LIVE, MOVIES, SERIES, LIBRARY)

        /** The side menu on TVs: the same, and Settings. */
        val tv = phone + SETTINGS
    }
}

enum class SortOrder(@StringRes val label: Int) {
    DEFAULT(R.string.sort_default),
    ADDED(R.string.sort_added),
    RELEASE_NEW(R.string.sort_release_new),
    RELEASE_OLD(R.string.sort_release_old),
    RATING(R.string.sort_rating),
    NAME(R.string.sort_name),
    NAME_DESC(R.string.sort_name_desc),
    FAVOURITES(R.string.sort_favourites),
}

internal val ButtonShape = RoundedCornerShape(24.dp)

/** A filled button that isn't the page's main one: it has to stand out from the dark page, on a TV too. */
@Composable
internal fun SoftButton(onClick: () -> Unit, modifier: Modifier = Modifier, danger: Boolean = false, content: @Composable RowScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        modifier = modifier,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (danger) colors.error.copy(alpha = 0.16f) else colors.primary.copy(alpha = 0.18f),
            contentColor = if (danger) colors.error else colors.onSurface,
        ),
        content = content,
    )
}
internal val FavoriteYellow = Color(0xFFFFC107)
internal val FavoritePink = Color(0xFFFF5A79)

internal fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Adds or removes a favourite and says so, for long-press on TV and phones. */
internal fun toggleFavouriteWithToast(context: Context, item: StreamItem) {
    val wasFavourite = Session.isFavorite(item)
    Session.toggleFavorite(item)
    val text = context.getString(if (wasFavourite) R.string.removed_from_favourites else R.string.added_to_favourites, item.name)
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun HomeScreen(
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
    onSwitchAccount: () -> Unit,
    onEditAccount: (String) -> Unit,
    onAccountRemoved: () -> Unit,
    onCloud: (signUp: Boolean) -> Unit,
    onCloudPage: (route: String) -> Unit,
    onProfile: () -> Unit,
) = CompositionLocalProvider(LocalOpenProfile provides onProfile) {
    val context = LocalContext.current
    var tab by rememberSaveable { mutableStateOf(HomeTab.HOME) }
    val holder = rememberSaveableStateHolder()
    val homeAsked = remember { intArrayOf(GoHome.requests) }
    LaunchedEffect(GoHome.requests) {
        if (homeAsked[0] != GoHome.requests) {
            homeAsked[0] = GoHome.requests
            tab = HomeTab.HOME
        }
    }

    val open: (StreamItem, List<StreamItem>) -> Unit = { item, list ->
        when (item.type) {
            ContentType.LIVE -> {
                val channels = list.filter { it.type == ContentType.LIVE }
                Playback.channels(context, channels, channels.indexOf(item).coerceAtLeast(0))
            }
            ContentType.MOVIE -> onOpenMovie(item.id)
            ContentType.SERIES -> onOpenSeries(item.id)
        }
    }

    val isTv = rememberIsTv()
    // Phones and tablets.
    var showSettings by rememberSaveable { mutableStateOf(false) }
    // Which half of the Library shows.
    var libraryDownloads by rememberSaveable { mutableStateOf(false) }
    val railFocus = remember { FocusRequester() }
    var railFocused by remember { mutableStateOf(false) }
    // TV: if the focused item goes away (removed, lists reloaded), focus goes back into the page
    // instead of being left on nothing (the next press then landed on the side menu).
    val contentFocus = remember { FocusRequester() }
    var contentFocused by remember { mutableStateOf(false) }
    val pageTop = remember { PageTop() }
    val focusScope = rememberCoroutineScope()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle

    // TV: Back from a page goes to the side menu, then to Home, and only then leaves the app
    // (it used to leave the app straight away from anywhere).
    if (isTv) {
        BackHandler(enabled = !(railFocused && tab == HomeTab.HOME)) {
            if (railFocused) {
                tab = HomeTab.HOME
            } else {
                runCatching { railFocus.requestFocus() }
            }
        }
    }

    val content: @Composable () -> Unit = {
        Column(
            Modifier
                .fillMaxSize()
                .then(
                    if (isTv) {
                        Modifier
                            .focusRequester(contentFocus)
                            .onFocusChanged { state ->
                                val had = contentFocused
                                contentFocused = state.hasFocus
                                if (had && !state.hasFocus) focusScope.launch {
                                    // Give a deliberate move (to the side menu, a neighbour) time to land.
                                    delay(300)
                                    // Not when an item was just opened: focus is on its page now. Pulling
                                    // it back here (the screen is still there while the page slides in)
                                    // scrolled the list up a row, and the page lost focus on Play.
                                    if (!contentFocused && !railFocused && !FocusMemory.hasPending() &&
                                        lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                                    ) runCatching { contentFocus.requestFocus() }
                                }
                            }
                            // Coming back from the side menu lands on the item you were on (e.g.
                            // halfway down Settings); the first time on a page: the cards, or the
                            // first setting (not whatever is level with the menu button). Not
                            // focusRestorer: on Compose 1.7.0 it crashed the app ("Release should
                            // only be called once").
                            .focusProperties { enter = { pageTop.target() } }
                            .focusGroup()
                    } else {
                        Modifier
                    },
                )
        ) {
            OfflineBanner(showButton = !(tab == HomeTab.LIBRARY && libraryDownloads)) {
                libraryDownloads = true
                tab = HomeTab.LIBRARY
            }
            RefreshBanner()
            SplitScreenBanner()
            // The one page without a row of buttons at the top.
            if (isTv && tab == HomeTab.SETTINGS) {
                Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(tab.label),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    ProfileButton()
                }
            }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                holder.SaveableStateProvider(tab.name) {
                    CompositionLocalProvider(LocalPageTop provides pageTop) {
                    when (tab) {
                        HomeTab.HOME -> HomePage(open)
                        HomeTab.LIVE -> ContentTab(ContentType.LIVE, open)
                        HomeTab.MOVIES -> ContentTab(ContentType.MOVIE, open)
                        HomeTab.SERIES -> ContentTab(ContentType.SERIES, open)
                        HomeTab.SETTINGS -> SettingsTab(onSwitchAccount, onEditAccount, onAccountRemoved, onCloud, onCloudPage)
                        HomeTab.LIBRARY -> LibraryTab(libraryDownloads, { libraryDownloads = it }) { FavouritesTab(open) }
                    }
                    }
                }
            }
        }
    }

    if (!isTv) {
        PhoneHome(
            tab = tab,
            onTab = { tab = it },
            settingsOpen = showSettings,
            onSettings = { showSettings = it },
            settings = { SettingsTab(onSwitchAccount, onEditAccount, onAccountRemoved, onCloud, onCloudPage) },
            page = content,
        )
    } else {
        // TV: side rail, reached with the remote's left button. Tabs change on OK,
        // not on focus, so coming back from the player never jumps to another tab.
        Scaffold { padding ->
            Row(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 12.dp)
            ) {
                SideMenu(
                    tab = tab,
                    onTab = { tab = it },
                    current = railFocus,
                    page = contentFocus,
                    modifier = Modifier
                        .onFocusChanged { railFocused = it.hasFocus }
                        // Left from the page lands on the current tab (it went to whatever
                        // button was level, e.g. Home from the top of Settings).
                        .focusProperties { enter = { railFocus } }
                        .focusGroup(),
                )
                // (Room between the menu and the outline of a row as wide as the page.)
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(start = 6.dp)
                ) { content() }
            }
        }
        LaunchedEffect(Unit) {
            if (!FocusMemory.hasPending()) runCatching { railFocus.requestFocus() }
        }
    }
}

/** Throws away cached lists and downloads them again (progress shows in [RefreshBanner]). */
internal fun refreshContent() {
    Session.refreshAll()
}

/** No internet: say so and point to the downloads, which still play. */
@Composable
private fun OfflineBanner(showButton: Boolean, onDownloads: () -> Unit) {
    if (Connectivity.online) return
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.CloudOff, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.offline_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                Text(stringResource(R.string.offline_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
            }
            if (showButton && Downloads.items.isNotEmpty()) {
                Button(onClick = onDownloads, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.go_downloads))
                }
            }
        }
    }
}

/** Shown while streams are picked for split screen: how many, Watch and Clear. */
@Composable
private fun SplitScreenBanner() {
    val items = MultiView.items.toList()
    if (items.isEmpty()) return
    val context = LocalContext.current
    val max = Session.auth?.maxConnections?.toIntOrNull()
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.GridView, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.split_banner, items.size), style = MaterialTheme.typography.titleSmall)
                Text(
                    items.joinToString(" · ") { it.title },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (max != null && items.size > max) {
                    Text(
                        stringResource(R.string.split_connections, max.toString()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            TextButton(onClick = { MultiView.clear() }, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                Text(stringResource(R.string.clear))
            }
            Button(onClick = { MultiView.open(context) }, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                Text(stringResource(R.string.watch))
            }
        }
    }
}

@Composable
private fun RefreshBanner() {
    val state = Session.refresh ?: return
    val context = LocalContext.current
    val bytes = Session.downloadBytes[state.type] ?: 0L
    // Byte totals usually aren't known, so ease towards the end of each step as data arrives.
    val partial = if (state.done) 1f else (1 - exp(-bytes / 4_000_000.0)).toFloat() * 0.95f
    val target = if (state.done) 1f else ((state.step - 1) + partial) / state.total
    val progress by animateFloatAsState(target, label = "refreshProgress")
    val error = state.error
    val text = when {
        state.done && error != null -> stringResource(R.string.refresh_failed, friendlyError(context, error))
        state.done -> stringResource(R.string.refresh_done)
        else -> stringResource(R.string.refresh_progress, stringResource(state.type.titleRes), state.step, state.total) +
            " · " + stringResource(R.string.downloaded_mb, megabytes(bytes))
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.size(8.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(2.dp)),
            )
        }
    }
}

@Composable
private fun ContentTab(type: ContentType, onOpen: (StreamItem, List<StreamItem>) -> Unit) {
    val context = LocalContext.current
    var state by remember(type) {
        mutableStateOf<Load<Library>>(Session.cached(type)?.let { Load.Ready(it) } ?: Load.Loading)
    }
    var retry by remember { mutableIntStateOf(0) }
    val version = Session.cacheVersion

    LaunchedEffect(type, version, retry) {
        val cached = Session.cached(type)
        if (cached != null) {
            state = Load.Ready(cached)
            return@LaunchedEffect
        }
        state = Load.Loading
        state = try {
            Load.Ready(Session.load(type))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Load.Failed(friendlyError(context, e))
        }
    }

    val noun = stringResource(type.nounRes)
    when (val s = state) {
        is Load.Loading -> {
            val bytes = Session.downloadBytes[type] ?: 0L
            LoadingView(
                stringResource(R.string.loading_x, noun),
                if (bytes > 0) stringResource(R.string.downloaded_mb, megabytes(bytes)) else null,
            )
        }
        is Load.Failed -> MessageView(stringResource(R.string.couldnt_load_x, noun), s.message, stringResource(R.string.try_again)) { retry++ }
        is Load.Ready -> {
            val hideAdult = Session.hideAdult
            val library = remember(s.value, hideAdult) { Session.visible(s.value) }
            Browser(type, library.first, library.second, onOpen)
        }
    }
}

internal fun List<StreamItem>.ordered(order: SortOrder): List<StreamItem> = when (order) {
    SortOrder.DEFAULT -> this
    SortOrder.ADDED -> sortedByDescending { it.added ?: 0L }
    // Titles without a known year go to the end either way.
    SortOrder.RELEASE_NEW -> sortedWith(compareBy<StreamItem> { it.year == null }.thenByDescending { it.year ?: 0 }.thenByDescending { it.added ?: 0L })
    SortOrder.RELEASE_OLD -> sortedWith(compareBy<StreamItem> { it.year == null }.thenBy { it.year ?: 0 })
    SortOrder.RATING -> sortedByDescending { it.rating?.toDoubleOrNull() ?: 0.0 }
    SortOrder.NAME -> sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    SortOrder.NAME_DESC -> sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.name })
    SortOrder.FAVOURITES -> {
        val favourites = Session.favorites.map { "${it.type}:${it.id}" }.toHashSet()
        sortedBy { if ("${it.type}:${it.id}" in favourites) 0 else 1 }
    }
}

/** Search box for phones, with recent searches shown while it is focused and empty. */
@Composable
internal fun PhoneSearchField(
    query: String,
    hint: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier) {
        TextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.clear_search))
                    }
                }
            },
            singleLine = true,
            shape = CircleShape,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { Session.rememberSearch(query) }),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused },
        )
        if (focused && query.isEmpty() && Session.searches.isNotEmpty()) {
            RecentSearchChips(onPick = onQueryChange)
        }
    }
}

@Composable
private fun RecentSearchChips(onPick: (String) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(Session.searches.toList()) { q ->
            AssistChip(
                onClick = { onPick(q) },
                label = { Text(q, maxLines = 1) },
                leadingIcon = { Icon(Icons.Filled.History, contentDescription = null, modifier = Modifier.size(16.dp)) },
            )
        }
        item {
            TextButton(onClick = { Session.clearSearches() }) { Text(stringResource(R.string.clear)) }
        }
    }
}

@Composable
private fun Browser(
    type: ContentType,
    categories: List<Category>,
    items: List<StreamItem>,
    onOpen: (StreamItem, List<StreamItem>) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var categoryId by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(SortOrder.DEFAULT) }
    var showCategories by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    val isTv = rememberIsTv()
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val memory = rememberFocusMemory("browser-${type.name}")
    val noun = stringResource(type.nounRes)
    // TV: up from the list goes to Search, not to whichever button is nearest (often Refresh).
    val searchFocus = remember { FocusRequester() }
    // TV: Back while scrolling the list goes up to the category filter (the list stays where it
    // was), so a filter is one press away; Back again goes to the side menu.
    val categoryFocus = remember { FocusRequester() }
    var listFocused by remember { mutableStateOf(false) }
    if (isTv) {
        BackHandler(enabled = listFocused) { runCatching { categoryFocus.requestFocus() } }
    }
    val listFocusWatch = Modifier.onFocusChanged { listFocused = it.hasFocus }
    // TV: down from the filters lands on the item you were on, not the one nearest the filters.
    val lastFocus = remember(categoryId, query, sort) { if (isTv) LastFocus() else null }

    val sortOptions = if (type == ContentType.LIVE) {
        listOf(SortOrder.DEFAULT, SortOrder.NAME, SortOrder.NAME_DESC, SortOrder.FAVOURITES)
    } else {
        SortOrder.entries.toList()
    }
    var showSort by remember { mutableStateOf(false) }
    // On phones the Sort button is at the top of the screen, outside this page.
    val phoneTop = LocalPhoneTop.current
    if (phoneTop != null) {
        DisposableEffect(phoneTop) {
            phoneTop.canSort = true
            onDispose { phoneTop.canSort = false }
        }
        SideEffect { phoneTop.sorted = sort != SortOrder.DEFAULT }
    }

    val counts = remember(items) { items.groupingBy { it.categoryId ?: "" }.eachCount() }
    val categoryList = remember(categories, counts) {
        categories.mapNotNull { c -> counts[c.id]?.let { c to it } }
    }
    val filtered = remember(items, query, categoryId, sort) {
        val q = SearchQuery(query)
        items.filter {
            (categoryId.isEmpty() || it.categoryId == categoryId) && (q.isEmpty || q.matches(it.name))
        }.ordered(sort)
    }
    val categoryName = categories.firstOrNull { it.id == categoryId }?.name ?: stringResource(R.string.all_x, noun)

    fun scrollTop() {
        scope.launch {
            if (type == ContentType.LIVE) listState.scrollToItem(0) else gridState.scrollToItem(0)
        }
    }

    val openItem: (StreamItem) -> Unit = { item ->
        if (query.isNotBlank()) Session.rememberSearch(query)
        onOpen(item, filtered)
    }

    Column(Modifier.fillMaxSize()) {
        if (!isTv) {
            PhoneSearchField(
                query = query,
                hint = stringResource(R.string.search_x, noun),
                onQueryChange = { query = it; scrollTop() },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            CategoryChips(categoryList.map { it.first }, stringResource(R.string.all_x, noun), categoryId, onAll = { showCategories = true }) {
                categoryId = it
                scrollTop()
            }
        } else Row(Modifier.padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) { LazyRow(
            Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // A text field would pop the TV keyboard every time focus passed over it,
            // so on TV search opens in a dialog instead.
            item {
                FilterChip(
                    selected = query.isNotEmpty(),
                    onClick = { showSearch = true },
                    label = { Text(query.ifEmpty { stringResource(R.string.search) }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier
                        .focusRequester(searchFocus)
                        .focusRing(RoundedCornerShape(8.dp)),
                )
            }
            if (query.isNotEmpty()) {
                item {
                    IconButton(onClick = { query = ""; scrollTop() }, modifier = Modifier.focusRing(CircleShape)) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.clear_search))
                    }
                }
            }
            item {
                FilterChip(
                    selected = categoryId.isNotEmpty(),
                    onClick = { showCategories = true },
                    label = {
                        Text(categoryName, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp))
                    },
                    leadingIcon = { Icon(Icons.Filled.FilterList, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null) },
                    modifier = Modifier
                        .focusRequester(categoryFocus)
                        .focusRing(RoundedCornerShape(8.dp)),
                )
            }
            item {
                FilterChip(
                    selected = sort != SortOrder.DEFAULT,
                    onClick = { showSort = true },
                    label = { Text(stringResource(sort.label), maxLines = 1) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier.focusRing(RoundedCornerShape(8.dp)),
                )
            }
            item {
                IconButton(onClick = { refreshContent() }, modifier = Modifier.focusRing(CircleShape)) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh_content))
                }
            }
            item {
                Text(
                    "${filtered.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
            ProfileButton()
        }

        if (filtered.isEmpty()) {
            MessageView(
                if (items.isEmpty()) stringResource(R.string.no_x_on_account, noun) else stringResource(R.string.nothing_matches),
                if (items.isEmpty()) null else stringResource(R.string.try_different),
            )
        } else if (type == ContentType.LIVE) {
            CompositionLocalProvider(LocalLastFocus provides lastFocus) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().returnsToLastFocused(lastFocus, memory).upExitTo(if (isTv) searchFocus else null).pageTop().then(listFocusWatch),
                contentPadding = PaddingValues(bottom = LocalTabBarRoom.current),
            ) {
                items(filtered) { item -> LiveRow(item, memory) { openItem(item) } }
            }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(112.dp),
                state = gridState,
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = if (isTv) 12.dp else 2.dp, bottom = 12.dp + LocalTabBarRoom.current),
                // Room around each poster so the focused one can grow without covering others.
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize().returnsToLastFocused(lastFocus, memory).upExitTo(if (isTv) searchFocus else null).pageTop().then(listFocusWatch),
            ) {
                items(filtered.size) { index ->
                    val item = filtered[index]
                    CompositionLocalProvider(LocalLastFocus provides lastFocus) {
                        PosterCard(item, memory = memory) { openItem(item) }
                    }
                }
            }
        }
    }

    if (showSort || phoneTop?.showSort == true) {
        val close: () -> Unit = {
            showSort = false
            phoneTop?.showSort = false
        }
        SortDialog(
            options = sortOptions,
            selected = sort,
            onSelect = {
                sort = it
                close()
                scrollTop()
            },
            onDismiss = close,
        )
    }

    if (showSearch) {
        SearchDialog(
            initial = query,
            hint = stringResource(R.string.search_x, noun),
            onSearch = {
                query = it
                showSearch = false
                scrollTop()
            },
            onDismiss = { showSearch = false },
        )
    }

    if (showCategories) {
        CategoryDialog(
            categories = categoryList,
            total = items.size,
            allLabel = stringResource(R.string.all_x, noun),
            showFilter = !isTv,
            selected = categoryId,
            onSelect = {
                categoryId = it
                showCategories = false
                scrollTop()
            },
            onDismiss = { showCategories = false },
        )
    }
}

/** Phones: every category one tap away, and Categories for the whole list with a search in it. */
@Composable
private fun CategoryChips(categories: List<Category>, allLabel: String, selected: String, onAll: () -> Unit, onSelect: (String) -> Unit) {
    val state = rememberLazyListState()
    // A category picked from the full list scrolls into view here.
    LaunchedEffect(selected) {
        if (selected.isEmpty()) return@LaunchedEffect
        val index = categories.indexOfFirst { it.id == selected } + 2
        if (index >= 2 && state.layoutInfo.visibleItemsInfo.none { it.index == index }) state.animateScrollToItem(index)
    }
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { PhoneChip(stringResource(R.string.categories), selected = false, icon = Icons.Filled.FilterList, onClick = onAll) }
        item { PhoneChip(allLabel, selected = selected.isEmpty()) { onSelect("") } }
        items(categories) { c -> PhoneChip(c.name, selected = c.id == selected) { onSelect(c.id) } }
    }
}

/**
 * Search box in a dialog (for TV), with a button to clear it and recent searches underneath.
 *
 * With recent searches to pick from, the box opens without the on-screen keyboard (which takes
 * over the remote, so the list couldn't be reached): OK on the box brings the keyboard up, Down
 * goes to the list, Right to the clear button.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SearchDialog(initial: String, hint: String, onSearch: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val focus = remember { FocusRequester() }
    var typing by remember { mutableStateOf(Session.searches.isEmpty()) }
    var wasFocused by remember { mutableStateOf(false) }
    val submit: (String) -> Unit = { q ->
        Session.rememberSearch(q)
        onSearch(q.trim())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.search)) },
        text = {
            // These belong to the dialog's own window: read outside it, they move the focus (and
            // open the keyboard) on the page behind.
            val focusManager = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            LaunchedEffect(typing) {
                if (typing) {
                    kotlinx.coroutines.delay(80)
                    keyboard?.show()
                }
            }
            // Also after clearing or removing a search: the row that had the focus is gone.
            LaunchedEffect(Session.searches.size) { runCatching { focus.requestFocus() } }
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        placeholder = { Text(hint) },
                        singleLine = true,
                        readOnly = !typing,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submit(text.text) }),
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focus)
                            .onFocusChanged {
                                if (wasFocused && !it.isFocused) typing = false
                                wasFocused = it.isFocused
                            }
                            .onPreviewKeyEvent { e ->
                                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (e.key) {
                                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (!typing) {
                                        typing = true
                                        true
                                    } else {
                                        false
                                    }
                                    Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
                                    // Towards the clear button, which is on the left in Arabic.
                                    if (rtl) Key.DirectionLeft else Key.DirectionRight ->
                                        text.selection.end >= text.text.length &&
                                            focusManager.moveFocus(if (rtl) FocusDirection.Left else FocusDirection.Right)
                                    else -> false
                                }
                            },
                    )
                    if (text.text.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                text = TextFieldValue("")
                                runCatching { focus.requestFocus() }
                            },
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .focusRing(CircleShape),
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.clear_search))
                        }
                    }
                }
                val recent = Session.searches.toList()
                if (recent.isNotEmpty()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.recent_searches),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { Session.clearSearches() }, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                            Text(stringResource(R.string.clear))
                        }
                    }
                    LazyColumn(Modifier.heightIn(max = 240.dp)) {
                        items(recent) { q ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .focusRing(RoundedCornerShape(8.dp))
                                    .clip(RoundedCornerShape(8.dp))
                                    .pressable(
                                        onClick = { submit(q) },
                                        onLongClick = {
                                            ItemMenu.show(q, listOf(MenuAction(context.getString(R.string.remove_search), Icons.Filled.Delete) { Session.removeSearch(q) }))
                                        },
                                    )
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Filled.History, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(q, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { submit(text.text) }, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                Text(stringResource(R.string.search))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun SortDialog(options: List<SortOrder>, selected: SortOrder, onSelect: (SortOrder) -> Unit, onDismiss: () -> Unit) {
    val firstFocus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sort_by)) },
        text = {
            Column {
                options.forEach { option ->
                    val isSelected = option == selected
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .then(if (isSelected) Modifier.focusRequester(firstFocus) else Modifier)
                            .focusRing(RoundedCornerShape(8.dp))
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelect(option) }
                            .padding(horizontal = 8.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = isSelected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            stringResource(option.label),
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                Text(stringResource(R.string.close))
            }
        },
    )
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
}

@Composable
private fun CategoryDialog(
    categories: List<Pair<Category, Int>>,
    total: Int,
    allLabel: String,
    showFilter: Boolean,
    selected: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var filter by remember { mutableStateOf("") }
    val shown = remember(categories, filter) {
        val f = filter.trim()
        if (f.isEmpty()) categories else SearchQuery(f).let { q -> categories.filter { q.matches(it.first.name) } }
    }
    val listState = rememberLazyListState()
    val selectedFocus = remember { FocusRequester() }
    // Row of the selected category ("All ..." is the first row).
    val selectedRow = remember { if (selected.isEmpty()) 0 else categories.indexOfFirst { it.first.id == selected } + 1 }
    LaunchedEffect(Unit) {
        runCatching { listState.scrollToItem(maxOf(selectedRow, 0)) }
        repeat(10) {
            if (runCatching { selectedFocus.requestFocus() }.isSuccess) return@LaunchedEffect
            delay(50)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                Text(stringResource(R.string.close))
            }
        },
        title = { Text(stringResource(R.string.categories)) },
        text = {
            Column {
                if (showFilter) {
                    OutlinedTextField(
                        value = filter,
                        onValueChange = { filter = it },
                        placeholder = { Text(stringResource(R.string.find_category)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.size(8.dp))
                }
                LazyColumn(Modifier.heightIn(max = 420.dp), state = listState) {
                    if (filter.isBlank()) {
                        item { CategoryRow(allLabel, total, selected.isEmpty(), if (selected.isEmpty()) selectedFocus else null) { onSelect("") } }
                    }
                    items(shown) { (category, count) ->
                        val isSelected = selected == category.id
                        CategoryRow(category.name, count, isSelected, if (isSelected) selectedFocus else null) { onSelect(category.id) }
                    }
                }
            }
        },
    )
}

@Composable
private fun CategoryRow(name: String, count: Int, selected: Boolean, focus: FocusRequester? = null, onClick: () -> Unit) {
    val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .focusRing(RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            name,
            color = color,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text("$count", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * A channel row. OK plays it; the remote's right button moves to the star; press-and-hold
 * (or tapping the star) adds or removes it from favourites.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LiveRow(item: StreamItem, memory: FocusMemory? = null, onUnfavourite: (() -> Unit)? = null, onClick: () -> Unit) {
    val context = LocalContext.current
    val favorite = Session.isFavorite(item)
    val rowFocus = remember { FocusRequester() }
    val starFocus = remember { FocusRequester() }
    val key = "live-${item.id}"
    ListItem(
        headlineContent = { Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        leadingContent = { Thumb(item.icon, item.name, Modifier.size(width = 64.dp, height = 44.dp)) },
        trailingContent = {
            IconButton(
                onClick = {
                    if (favorite) onUnfavourite?.invoke()
                    Session.toggleFavorite(item)
                },
                modifier = Modifier
                    .focusRequester(starFocus)
                    .focusProperties { start = rowFocus }
                    .focusRing(CircleShape),
            ) {
                Icon(
                    if (favorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                    contentDescription = stringResource(if (favorite) R.string.remove_favourite else R.string.add_favourite),
                    tint = if (favorite) FavoriteYellow else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        modifier = Modifier
            .remembered(memory, key)
            .focusRequester(rowFocus)
            .focusProperties { end = starFocus }
            .focusRing(RoundedCornerShape(10.dp))
            .clip(RoundedCornerShape(10.dp))
            .pressable(
                onClick = {
                    memory?.opened(key)
                    onClick()
                },
                onLongClick = {
                    showStreamItemMenu(
                        context,
                        item,
                        onOpen = {
                            memory?.opened(key)
                            onClick()
                        },
                        onUnfavourite = onUnfavourite,
                    )
                },
            ),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PosterCard(
    item: StreamItem,
    modifier: Modifier = Modifier,
    memory: FocusMemory? = null,
    onUnfavourite: (() -> Unit)? = null,
    onHidden: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val favorite = Session.isFavorite(item)
    val key = "${item.type.name}-${item.id}"
    Column(
        modifier
            .remembered(memory, key)
            .focusRing(RoundedCornerShape(12.dp), focusedScale = 1.05f)
            .clip(RoundedCornerShape(12.dp))
            .pressable(
                onClick = {
                    memory?.opened(key)
                    onClick()
                },
                onLongClick = {
                    showStreamItemMenu(
                        context,
                        item,
                        onOpen = {
                            memory?.opened(key)
                            onClick()
                        },
                        onUnfavourite = onUnfavourite,
                        onHidden = onHidden,
                    )
                },
            )
            .padding(cardPadding())
    ) {
        Box {
            Thumb(
                item.icon,
                item.name,
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f),
                crop = true,
                corner = 10.dp,
            )
            if (favorite) {
                Icon(
                    Icons.Filled.Favorite,
                    contentDescription = null,
                    tint = FavoritePink,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(18.dp),
                )
            }
            val rating = item.rating?.toDoubleOrNull()
            if (rating != null && rating > 0) {
                Text(
                    String.format(Locale.US, "★ %.1f", rating),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .background(Color(0xAA000000), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        // Always two lines tall, so every poster in a row is the same height and the grid
        // doesn't nudge up and down as focus moves sideways.
        Text(
            autoName(item.name),
            style = MaterialTheme.typography.labelMedium,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 6.dp),
        )
    }
}

@Composable
private fun FavouritesTab(onOpen: (StreamItem, List<StreamItem>) -> Unit) {
    val isTv = rememberIsTv()
    val sort = HomeLayout.favouriteSort
    val favourites = Session.favorites.toList().sortedFavourites(sort)
    val memory = rememberFocusMemory("favourites")
    val sortFocus = remember { FocusRequester() }
    var showSort by remember { mutableStateOf(false) }
    if (favourites.isEmpty()) {
        MessageView(stringResource(R.string.no_favourites), stringResource(R.string.no_favourites_hint))
        return
    }
    val channels = favourites.filter { it.type == ContentType.LIVE }
    val movies = favourites.filter { it.type == ContentType.MOVIE }
    val series = favourites.filter { it.type == ContentType.SERIES }
    val channelsTitle = stringResource(R.string.tab_live)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = if (isTv) 8.dp else 4.dp)) {
            FilterChip(
                selected = sort != FavouriteSort.NAME,
                onClick = { showSort = true },
                label = { Text(stringResource(sort.label), maxLines = 1) },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier
                    .focusRequester(sortFocus)
                    .focusRing(RoundedCornerShape(8.dp)),
            )
        }
        LazyColumn(
            Modifier.fillMaxSize().upExitTo(if (isTv) sortFocus else null).pageTop(),
            contentPadding = PaddingValues(bottom = 24.dp + LocalTabBarRoom.current),
        ) {
            if (movies.isNotEmpty()) {
                val keys = movies.map { "${it.type.name}-${it.id}" }
                shelf(R.string.tab_movies) {
                    items(movies, key = { "m-${it.id}" }) { item ->
                        PosterCard(
                            item,
                            Modifier.width(118.dp),
                            memory,
                            onUnfavourite = { memory.moveTo(neighbourKey(keys, "${item.type.name}-${item.id}")) },
                        ) { onOpen(item, movies) }
                    }
                }
            }
            if (series.isNotEmpty()) {
                val keys = series.map { "${it.type.name}-${it.id}" }
                shelf(R.string.tab_series) {
                    items(series, key = { "s-${it.id}" }) { item ->
                        PosterCard(
                            item,
                            Modifier.width(118.dp),
                            memory,
                            onUnfavourite = { memory.moveTo(neighbourKey(keys, "${item.type.name}-${item.id}")) },
                        ) { onOpen(item, series) }
                    }
                }
            }
            if (channels.isNotEmpty()) {
                val keys = channels.map { "live-${it.id}" }
                item(key = "channels-title") { SectionTitle(channelsTitle) }
                items(channels, key = { "c-${it.id}" }) { item ->
                    LiveRow(
                        item,
                        memory,
                        onUnfavourite = { memory.moveTo(neighbourKey(keys, "live-${item.id}")) },
                    ) { onOpen(item, channels) }
                }
            }
        }
    }
    if (showSort) {
        ChoiceDialog(
            title = stringResource(R.string.sort_by),
            options = FavouriteSort.entries.map { it to stringResource(it.label) },
            selected = sort,
            onSelect = {
                HomeLayout.sortFavouritesBy(it)
                showSort = false
            },
            onDismiss = { showSort = false },
        )
    }
}

/** A list of choices with the current one marked (focus starts on it). */
@Composable
internal fun <T> ChoiceDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    val selectedFocus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { (value, label) ->
                    val isSelected = value == selected
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .then(if (isSelected) Modifier.focusRequester(selectedFocus) else Modifier)
                            .focusRing(RoundedCornerShape(8.dp))
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelect(value) }
                            .padding(horizontal = 8.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = isSelected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            label,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                Text(stringResource(R.string.close))
            }
        },
    )
    LaunchedEffect(Unit) { runCatching { selectedFocus.requestFocus() } }
}

/**
 * The Home rows: shown or not, with Move up / Move down. Focus stays on the button that was
 * pressed as the row moves, so a row can be walked up or down with repeated presses.
 */
@Composable
private fun HomeRowsDialog(onDismiss: () -> Unit) {
    val rows = HomeLayout.rows
    val firstFocus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.home_rows)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                rows.forEachIndexed { index, row ->
                    key(row) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val shown = row !in HomeLayout.hidden
                            Row(
                                Modifier
                                    .weight(1f)
                                    .then(if (index == 0) Modifier.focusRequester(firstFocus) else Modifier)
                                    .focusRing(RoundedCornerShape(10.dp))
                                    .clip(RoundedCornerShape(10.dp))
                                    .toggleable(shown, role = Role.Checkbox) { HomeLayout.show(row, it) }
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = shown, onCheckedChange = null)
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    stringResource(row.title),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    color = if (shown) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = { HomeLayout.move(row, -1) },
                                enabled = index > 0,
                                modifier = Modifier.focusRing(CircleShape),
                            ) {
                                Icon(Icons.Filled.ArrowUpward, contentDescription = stringResource(R.string.move_up))
                            }
                            IconButton(
                                onClick = { HomeLayout.move(row, 1) },
                                enabled = index < rows.lastIndex,
                                modifier = Modifier.focusRing(CircleShape),
                            ) {
                                Icon(Icons.Filled.ArrowDownward, contentDescription = stringResource(R.string.move_down))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                Text(stringResource(R.string.close))
            }
        },
        dismissButton = {
            TextButton(onClick = { HomeLayout.reset() }, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                Text(stringResource(R.string.reset_order))
            }
        },
    )
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
}

/** Titles kept off Home, each with a button that brings it back. */
@Composable
private fun HiddenTitlesDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val items = Session.hidden.toList()
    LaunchedEffect(items.isEmpty()) { if (items.isEmpty()) onDismiss() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.hidden_titles)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(items, key = { "${it.type}-${it.id}" }) { item ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(item.name, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.width(8.dp))
                        IconButton(
                            onClick = {
                                Session.setHidden(item, false)
                                Toast.makeText(context, context.getString(R.string.shown_on_home, item.name), Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.focusRing(CircleShape),
                        ) {
                            Icon(Icons.Filled.Visibility, contentDescription = stringResource(R.string.show_on_home))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                Text(stringResource(R.string.close))
            }
        },
    )
}

/** A button as wide as the settings page. */
@Composable
private fun SettingButton(icon: ImageVector, text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    SoftButton(onClick = onClick, modifier = modifier.fillMaxWidth().focusRing(ButtonShape)) {
        Icon(icon, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(text)
    }
}

@Composable
private fun SettingHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SettingsHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 12.dp),
    )
}

@Composable
internal fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
    )
}

@Composable
private fun SettingsTab(
    onSwitchAccount: () -> Unit,
    onEditAccount: (String) -> Unit,
    onAccountRemoved: () -> Unit,
    onCloud: (signUp: Boolean) -> Unit,
    onCloudPage: (route: String) -> Unit,
) {
    val context = LocalContext.current
    val account = Session.account
    if (account == null) {
        MessageView(stringResource(R.string.no_account_open), null, stringResource(R.string.choose_account), onSwitchAccount)
        return
    }
    val auth = Session.auth
    var format by remember { mutableStateOf(Store.liveFormat) }
    var autoPip by remember { mutableStateOf(Store.autoPip) }
    val language = remember { Language.current(context) }
    var confirmRemove by remember { mutableStateOf(false) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    var showPassword by remember { mutableStateOf(false) }
    var autoRefresh by remember { mutableIntStateOf(Store.autoRefreshDays) }
    var confirmClearSearches by remember { mutableStateOf(false) }
    var arrangeRows by remember { mutableStateOf(false) }
    var showHidden by remember { mutableStateOf(false) }
    var autoCheckUpdates by remember { mutableStateOf(Store.autoCheckUpdates) }
    var autoInstallUpdates by remember { mutableStateOf(Store.autoInstallUpdates) }
    var downloadWhileWatching by remember { mutableStateOf(Store.downloadWhileWatching) }
    var autoTrailers by remember { mutableStateOf(Store.autoTrailers) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .padding(bottom = LocalTabBarRoom.current),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // The same sections, in the same order, as the iPhone and Windows apps.
        // (The remote comes in from the side menu to the first one.)
        Column(Modifier.fillMaxWidth().pageTop().focusGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsHeader(stringResource(R.string.cloud_account))
            CloudSettings(onCloud, onCloudPage)
        }

        SettingsHeader(stringResource(R.string.settings_playlists))
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(account.name, style = MaterialTheme.typography.titleLarge)
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                InfoLine(stringResource(R.string.server), account.server)
                InfoLine(stringResource(R.string.username), account.username)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.password),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(110.dp),
                    )
                    Text(
                        if (showPassword) account.password else "•".repeat(account.password.length.coerceIn(6, 12)),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    IconButton(onClick = { showPassword = !showPassword }, modifier = Modifier.focusRing(CircleShape)) {
                        Icon(
                            if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = stringResource(if (showPassword) R.string.hide_password else R.string.show_password),
                        )
                    }
                }
                InfoLine(stringResource(R.string.status), auth?.status?.let { statusText(it) } ?: stringResource(R.string.checking))
                InfoLine(
                    stringResource(R.string.expires),
                    when {
                        auth == null -> stringResource(R.string.checking)
                        auth.expDate == null -> stringResource(R.string.never)
                        else -> SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(auth.expDate * 1000))
                    },
                )
                if (auth != null) {
                    InfoLine(
                        stringResource(R.string.connections),
                        stringResource(R.string.connections_in_use, auth.activeConnections ?: "?", auth.maxConnections ?: "?"),
                    )
                }
            }
        }
        SettingButton(Icons.Filled.Edit, stringResource(R.string.edit_playlist)) { onEditAccount(account.id) }
        SettingButton(Icons.Filled.SwapHoriz, stringResource(R.string.switch_account)) { onSwitchAccount() }
        SoftButton(
            onClick = { confirmRemove = true },
            danger = true,
            modifier = Modifier.fillMaxWidth().focusRing(ButtonShape),
        ) {
            Icon(Icons.Filled.Delete, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.remove_account))
        }

        SettingsHeader(stringResource(R.string.settings_home))
        SettingButton(Icons.Filled.ViewAgenda, stringResource(R.string.arrange_home_rows)) { arrangeRows = true }
        if (Session.hidden.isNotEmpty()) {
            SettingButton(Icons.Filled.VisibilityOff, stringResource(R.string.hidden_titles) + " (${Session.hidden.size})") { showHidden = true }
        }
        SettingHint(stringResource(R.string.hide_hint))

        SettingsHeader(stringResource(R.string.settings_library))
        SettingSwitch(
            title = stringResource(R.string.hide_adult),
            checked = Session.hideAdult,
            onChange = { Session.updateHideAdult(it) },
        )
        Text(stringResource(R.string.auto_refresh), style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to R.string.refresh_off, 3 to R.string.refresh_3_days, 7 to R.string.refresh_week).forEach { (days, label) ->
                FilterChip(
                    selected = autoRefresh == days,
                    onClick = {
                        autoRefresh = days
                        Store.autoRefreshDays = days
                    },
                    label = { Text(stringResource(label)) },
                    modifier = Modifier.focusRing(RoundedCornerShape(8.dp)),
                )
            }
        }
        SettingButton(Icons.Filled.Refresh, stringResource(R.string.refresh_all)) { refreshContent() }

        SettingsHeader(stringResource(R.string.settings_playback))
        Text(stringResource(R.string.live_format), style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("auto" to stringResource(R.string.format_auto), "ts" to "TS", "m3u8" to "HLS").forEach { (value, label) ->
                FilterChip(
                    selected = format == value,
                    onClick = {
                        format = value
                        Store.liveFormat = value
                    },
                    label = { Text(label) },
                    modifier = Modifier.focusRing(RoundedCornerShape(8.dp)),
                )
            }
        }
        Text(
            stringResource(R.string.live_format_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SettingSwitch(
            title = stringResource(R.string.auto_pip),
            checked = autoPip,
            onChange = {
                autoPip = it
                Store.autoPip = it
            },
        )
        var autoSkip by remember { mutableStateOf(Store.autoSkip) }
        SettingSwitch(
            title = stringResource(R.string.auto_skip),
            checked = autoSkip,
            onChange = {
                autoSkip = it
                Store.autoSkip = it
            },
        )
        SettingSwitch(
            title = stringResource(R.string.auto_trailers),
            checked = autoTrailers,
            onChange = {
                autoTrailers = it
                Store.autoTrailers = it
            },
        )
        SettingSwitch(
            title = stringResource(R.string.auto_translate),
            checked = AutoTranslate.on.value,
            onChange = { AutoTranslate.set(it) },
        )
        if (AutoTranslate.on.value) {
            SettingSwitch(
                title = stringResource(R.string.translate_titles),
                checked = AutoTranslate.titles.value,
                onChange = { AutoTranslate.setTitles(it) },
            )
        }

        SettingsHeader(stringResource(R.string.tab_downloads))
        SettingSwitch(
            title = stringResource(R.string.download_while_watching),
            description = stringResource(R.string.download_while_watching_desc),
            checked = downloadWhileWatching,
            onChange = {
                downloadWhileWatching = it
                Store.downloadWhileWatching = it
            },
        )

        SettingsHeader(stringResource(R.string.history_section))
        SettingButton(Icons.Filled.History, stringResource(R.string.clear_watch_history)) { confirmClearHistory = true }
        SettingButton(Icons.Filled.Search, stringResource(R.string.clear_search_history)) { confirmClearSearches = true }

        SettingsHeader(stringResource(R.string.language))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                Language.SYSTEM to R.string.lang_system,
                Language.ENGLISH to R.string.lang_en,
                Language.ARABIC to R.string.lang_ar,
            ).forEach { (value, label) ->
                FilterChip(
                    selected = language == value,
                    onClick = {
                        if (language != value) {
                            Language.set(context, value)
                            context.findActivity()?.recreate()
                        }
                    },
                    label = { Text(stringResource(label)) },
                    modifier = Modifier.focusRing(RoundedCornerShape(8.dp)),
                )
            }
        }

        SettingsHeader(stringResource(R.string.settings_about))
        SettingSwitch(
            title = stringResource(R.string.auto_check_updates),
            checked = autoCheckUpdates,
            onChange = {
                autoCheckUpdates = it
                Store.autoCheckUpdates = it
            },
        )
        SettingSwitch(
            title = stringResource(R.string.auto_install_updates),
            checked = autoInstallUpdates,
            onChange = {
                autoInstallUpdates = it
                Store.autoInstallUpdates = it
            },
        )
        UpdateSection()
        SettingButton(Icons.Filled.Email, stringResource(R.string.contact_support)) {
            try {
                context.startActivity(
                    android.content.Intent(android.content.Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:support.shasha@gmail.com?subject=Shasha"))
                )
            } catch (_: Exception) {
                // No email app (most TVs).
                Toast.makeText(context, "support.shasha@gmail.com", Toast.LENGTH_LONG).show()
            }
        }
        SettingButton(Icons.Filled.PrivacyTip, stringResource(R.string.privacy_policy)) {
            try {
                context.startActivity(
                    android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://azsaidi.github.io/shasha/privacy.html"))
                )
            } catch (_: Exception) {
                // No browser (some TVs).
                Toast.makeText(context, "azsaidi.github.io/shasha/privacy.html", Toast.LENGTH_LONG).show()
            }
        }
        Text(
            stringResource(R.string.version_line, BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
    }

    if (arrangeRows) HomeRowsDialog { arrangeRows = false }
    if (showHidden) HiddenTitlesDialog { showHidden = false }

    if (confirmClearHistory) {
        ConfirmDialog(
            title = stringResource(R.string.clear_watch_history),
            body = stringResource(R.string.clear_watch_history_body),
            confirm = stringResource(R.string.clear),
            onConfirm = {
                Session.clearHistory()
                Toast.makeText(context, context.getString(R.string.history_cleared), Toast.LENGTH_SHORT).show()
            },
            onDismiss = { confirmClearHistory = false },
        )
    }
    if (confirmClearSearches) {
        ConfirmDialog(
            title = stringResource(R.string.clear_search_history),
            body = stringResource(R.string.clear_search_history_body),
            confirm = stringResource(R.string.clear),
            onConfirm = {
                Session.clearSearches()
                Toast.makeText(context, context.getString(R.string.searches_cleared), Toast.LENGTH_SHORT).show()
            },
            onDismiss = { confirmClearSearches = false },
        )
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.remove_account_title, account.name)) },
            text = { Text(stringResource(removeAccountBody())) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    Store.removeAccount(account.id)
                    Session.close()
                    onAccountRemoved()
                }, modifier = Modifier.focusRing(ButtonShape)) { Text(stringResource(R.string.remove)) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }, modifier = Modifier.focusRing(ButtonShape)) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
internal fun ConfirmDialog(title: String, body: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onConfirm()
                },
                modifier = Modifier.focusRing(RoundedCornerShape(20.dp)),
            ) { Text(confirm) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun SettingSwitch(title: String, checked: Boolean, description: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .focusRing(RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .clickable { onChange(!checked) }
            .padding(vertical = 8.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (description != null) Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(110.dp),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/** "Check for updates": looks at the latest GitHub release and installs it over this app (data is kept). */
@Composable
private fun UpdateSection() {
    val scope = rememberCoroutineScope()
    val state = Updater.state

    SoftButton(
        // Stays enabled while checking: a disabled button loses focus, which then jumped to
        // the side menu. Presses while it is busy are ignored instead.
        onClick = {
            if (state !is Updater.State.Checking && state !is Updater.State.Downloading) {
                scope.launch { Updater.check() }
            }
        },
        modifier = Modifier.fillMaxWidth().focusRing(ButtonShape),
    ) {
        if (state is Updater.State.Checking) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
            Icon(Icons.Filled.SystemUpdate, contentDescription = null)
        }
        Spacer(Modifier.width(8.dp))
        Text(stringResource(if (state is Updater.State.Checking) R.string.checking_updates else R.string.check_updates))
    }
    when (state) {
        is Updater.State.UpToDate -> Text(
            stringResource(R.string.up_to_date, state.version),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.secondary,
        )
        is Updater.State.Failed -> Text(
            stringResource(R.string.update_failed, state.message),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        else -> Unit
    }
}

/** "Update available", the download and the install permission, over whichever screen is open. */
@Composable
fun UpdateDialogs() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val state = Updater.state

    when (state) {
        is Updater.State.Available -> AlertDialog(
            onDismissRequest = { Updater.dismiss() },
            icon = { Icon(Icons.Filled.SystemUpdate, contentDescription = null) },
            title = { Text(stringResource(R.string.update_available)) },
            text = { Text(stringResource(R.string.update_available_body, state.release.version, Updater.currentVersion)) },
            confirmButton = {
                TextButton(
                    onClick = { job = scope.launch { Updater.download(context.applicationContext, state.release) } },
                    modifier = Modifier.focusRing(ButtonShape),
                ) { Text(stringResource(R.string.update_install)) }
            },
            dismissButton = {
                TextButton(onClick = { Updater.dismiss() }, modifier = Modifier.focusRing(ButtonShape)) {
                    Text(stringResource(R.string.update_later))
                }
            },
        )
        is Updater.State.Downloading -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.update_available)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.update_downloading, ((state.fraction ?: 0f) * 100).toInt()))
                    val fraction = state.fraction
                    if (fraction != null) {
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        job?.cancel()
                        Updater.dismiss()
                    },
                    modifier = Modifier.focusRing(ButtonShape),
                ) { Text(stringResource(R.string.cancel)) }
            },
        )
        is Updater.State.Ready -> AlertDialog(
            onDismissRequest = { Updater.dismiss() },
            icon = { Icon(Icons.Filled.SystemUpdate, contentDescription = null) },
            title = { Text(stringResource(R.string.update_ready)) },
            text = { Text(stringResource(R.string.update_ready_body, state.version)) },
            confirmButton = {
                TextButton(onClick = { Updater.install(context, state.file) }, modifier = Modifier.focusRing(ButtonShape)) {
                    Text(stringResource(R.string.install))
                }
            },
            dismissButton = {
                TextButton(onClick = { Updater.dismiss() }, modifier = Modifier.focusRing(ButtonShape)) {
                    Text(stringResource(R.string.update_later))
                }
            },
        )
        is Updater.State.NeedsPermission -> AlertDialog(
            onDismissRequest = { Updater.dismiss() },
            title = { Text(stringResource(R.string.update_permission_title)) },
            text = { Text(stringResource(R.string.update_permission_body)) },
            confirmButton = {
                TextButton(onClick = { Updater.install(context, state.file) }, modifier = Modifier.focusRing(ButtonShape)) {
                    Text(stringResource(R.string.install))
                }
            },
            dismissButton = {
                TextButton(onClick = { Updater.openInstallPermission(context) }, modifier = Modifier.focusRing(ButtonShape)) {
                    Text(stringResource(R.string.open_settings))
                }
            },
        )
        else -> Unit
    }
}

/** The provider's word for the account (Active, Expired…) in the app's language. */
@Composable
private fun statusText(status: String): String = when (status.lowercase()) {
    "active" -> stringResource(R.string.status_active)
    "expired" -> stringResource(R.string.status_expired)
    "banned" -> stringResource(R.string.status_banned)
    "disabled" -> stringResource(R.string.status_disabled)
    else -> status.replaceFirstChar { it.uppercase() }
}
