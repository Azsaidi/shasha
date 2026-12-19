package com.azsaidi.shasha.ui

import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.focus.onFocusChanged
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.azsaidi.shasha.R
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.azsaidi.shasha.data.ContentType
import com.azsaidi.shasha.data.HomeLayout
import com.azsaidi.shasha.data.PeopleSearch
import com.azsaidi.shasha.data.PersonWorks
import com.azsaidi.shasha.data.searchBy
import com.azsaidi.shasha.data.Downloads
import com.azsaidi.shasha.data.HomeRow
import com.azsaidi.shasha.data.sortedFavourites
import com.azsaidi.shasha.data.Library
import com.azsaidi.shasha.data.Session
import com.azsaidi.shasha.data.StreamItem
import com.azsaidi.shasha.data.WatchKind
import com.azsaidi.shasha.data.WatchEntry
import com.azsaidi.shasha.data.displaySubtitle
import com.azsaidi.shasha.player.Playback
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The Home tab: continue watching, favourites, recent channels, new arrivals (in the order chosen in Settings) and search across everything. */
@Composable
fun HomePage(onOpen: (StreamItem, List<StreamItem>) -> Unit) {
    val isTv = rememberIsTv()
    var query by rememberSaveable { mutableStateOf("") }
    var showSearch by remember { mutableStateOf(false) }
    // Up from the first row goes here (not to the side menu, which is nearer).
    val searchFocus = remember { FocusRequester() }

    // Catalogues used for "Recently added" and search; usually instant from the disk cache.
    val libraries = remember { mutableStateMapOf<ContentType, Library>() }
    val version = Session.cacheVersion
    LaunchedEffect(version) {
        libraries.clear()
        for (type in listOf(ContentType.MOVIE, ContentType.SERIES, ContentType.LIVE)) {
            runCatching { Session.load(type) }.getOrNull()?.let { libraries[type] = it }
        }
    }
    val hideAdult = Session.hideAdult
    fun itemsOf(type: ContentType): List<StreamItem> =
        libraries[type]?.let { if (hideAdult) Session.visible(it).second else it.second }.orEmpty()

    // Opening something from search results also saves the search.
    val openFromHome: (StreamItem, List<StreamItem>) -> Unit = { item, list ->
        if (query.isNotBlank()) Session.rememberSearch(query)
        onOpen(item, list)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = if (isTv) 8.dp else 16.dp, top = if (isTv) 8.dp else 0.dp, bottom = if (isTv) 10.dp else 0.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(if (isTv) 8.dp else 0.dp),
        ) {
            if (isTv) {
                Text(
                    Session.account?.name ?: stringResource(R.string.tab_home),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .widthIn(max = 360.dp)
                        .align(Alignment.CenterVertically),
                )
                Spacer(Modifier.width(8.dp))
                TvGlassPill(
                    query.ifEmpty { stringResource(R.string.search_everything) },
                    Icons.Filled.Search,
                    onClick = { showSearch = true },
                    selected = query.isNotEmpty(),
                    modifier = Modifier
                        .weight(1f)
                        .align(Alignment.CenterVertically)
                        .focusRequester(searchFocus),
                )
                if (query.isNotEmpty()) {
                    TvGlassButton(Icons.Filled.Close, stringResource(R.string.clear_search), { query = "" }, Modifier.align(Alignment.CenterVertically))
                }
            } else {
                PhoneSearchField(
                    query = query,
                    hint = stringResource(R.string.home_search_hint),
                    onQueryChange = { query = it },
                    modifier = Modifier.weight(1f),
                )
            }
            // On phones it is at the top left of the screen.
            if (isTv) {
                TvGlassButton(Icons.Filled.Refresh, stringResource(R.string.refresh_content), { refreshContent() }, Modifier.align(Alignment.CenterVertically))
                Box(Modifier.align(Alignment.CenterVertically)) { ProfileButton() }
            }
        }

        val q = query.trim()
        if (q.length >= 2) {
            SearchResults(q, itemsOf(ContentType.LIVE), itemsOf(ContentType.MOVIE), itemsOf(ContentType.SERIES), libraries.size < 3, if (isTv) searchFocus else null, openFromHome)
        } else {
            HomeShelves(
                movies = itemsOf(ContentType.MOVIE),
                series = itemsOf(ContentType.SERIES),
                upTarget = if (isTv) searchFocus else null,
                onOpen = onOpen,
            )
        }
    }

    if (showSearch) {
        SearchDialog(
            initial = query,
            hint = stringResource(R.string.home_search_hint),
            onSearch = {
                query = it
                showSearch = false
            },
            onDismiss = { showSearch = false },
        )
    }
}

@Composable
private fun HomeShelves(
    movies: List<StreamItem>,
    series: List<StreamItem>,
    upTarget: FocusRequester?,
    onOpen: (StreamItem, List<StreamItem>) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val memory = rememberFocusMemory("home")

    // Reading the state lists here makes the page update as soon as something is watched.
    val history = Session.history.toList()
    val hidden = Session.hidden.toList()
    val continueWatching = remember(history, hidden) { Session.continueWatching().filterNot(Session::isHidden) }
    val recentChannels = remember(history, hidden) { Session.recentChannels().filterNot(Session::isHidden) }
    val sort = HomeLayout.favouriteSort
    val favorites = Session.favorites.filterNot(Session::isHidden).sortedFavourites(sort)
    val favoriteChannels = favorites.filter { it.type == ContentType.LIVE }
    val favoriteVod = favorites.filter { it.type != ContentType.LIVE }
    val newMovies = remember(movies, hidden) { movies.filter { (it.added ?: 0) > 0 && !Session.isHidden(it) }.sortedByDescending { it.added }.take(20) }
    val newSeries = remember(series, hidden) { series.filter { (it.added ?: 0) > 0 && !Session.isHidden(it) }.sortedByDescending { it.added }.take(20) }
    val rows = HomeLayout.rows.filterNot { it in HomeLayout.hidden }
    // The card you were on (coming back from what you opened, or from another tab): its row and the
    // page are scrolled to it, so focus can go back to it (else it went to the side menu).
    val returning = memory.lastKey
    val cardKeys: Map<HomeRow, List<String>> = buildMap {
        for (row in rows) put(
            row,
            when (row) {
                HomeRow.CONTINUE -> continueWatching.map { "cw-${it.key}" }
                HomeRow.RECENT_CHANNELS -> recentChannels.map { "rc-${it.key}" }
                HomeRow.FAVOURITE_CHANNELS -> favoriteChannels.map { "fc-${it.id}" }
                HomeRow.FAVOURITE_VOD -> favoriteVod.map { "${it.type.name}-${it.id}" }
                HomeRow.NEW_MOVIES -> newMovies.map { "${it.type.name}-${it.id}" }
                HomeRow.NEW_SERIES -> newSeries.map { "${it.type.name}-${it.id}" }
            },
        )
    }
    val shownRows = rows.filter { cardKeys[it].orEmpty().isNotEmpty() }
    // What's downloaded or downloading: after Continue watching (first with that row hidden),
    // only when there is something.
    val downloads = Downloads.items.sortedByDescending { it.addedAt }
    val downloadKeys = downloads.map { "dl-${it.key}" }
    val downloadsAfterContinue = HomeRow.CONTINUE in shownRows
    val pageState = rememberLazyListState()
    // (The films and series rows can come a moment after the page: once, when the card's row is there.)
    val returningRow = shownRows.indexOfFirst { returning in cardKeys[it].orEmpty() }
    val scrolledToReturning = remember { booleanArrayOf(false) }
    LaunchedEffect(returningRow) {
        if (returningRow < 0 || scrolledToReturning[0]) return@LaunchedEffect
        scrolledToReturning[0] = true
        // After the expiry banner (and the downloads row when it comes before).
        val downloadsBefore = downloads.isNotEmpty() && (!downloadsAfterContinue || shownRows.indexOf(HomeRow.CONTINUE) < returningRow)
        val index = 1 + returningRow + (if (downloadsBefore) 1 else 0)
        snapshotFlow { pageState.layoutInfo.totalItemsCount }.first { it > index }
        if (pageState.layoutInfo.visibleItemsInfo.none { it.index == index && it.offset >= 0 }) pageState.scrollToItem(index)
    }
    fun focusIndex(row: HomeRow) = cardKeys[row].orEmpty().indexOf(returning)

    // TV: back from the side menu or another tab, focus goes to the card you were on.
    LazyColumn(
        Modifier.fillMaxSize().returnsToLastFocused(null, memory).upExitTo(upTarget).pageTop(),
        state = pageState,
        contentPadding = PaddingValues(bottom = 24.dp + LocalTabBarRoom.current),
    ) {
        item { ExpiryBanner() }

        fun LazyListScope.downloadsRow() {
            if (downloads.isEmpty()) return
            shelf(R.string.tab_downloads, downloadKeys.indexOf(returning)) {
                items(downloads, key = { it.key }) { item ->
                    DownloadCard(item, Modifier.width(118.dp), memory)
                }
            }
        }
        if (!downloadsAfterContinue) downloadsRow()

        for (row in rows) when (row) {
            HomeRow.CONTINUE -> {
            if (continueWatching.isNotEmpty()) {
                val keys = continueWatching.map { "cw-${it.key}" }
                shelf(R.string.continue_watching, focusIndex(row)) {
                    items(continueWatching, key = { it.key }) { entry ->
                        val key = "cw-${entry.key}"
                        ContinueCard(
                            entry,
                            Modifier.remembered(memory, key).onFocusChanged { if (it.isFocused) memory.focused(key) },
                            onClick = {
                                memory.opened(key)
                                scope.launch { Playback.resume(context, entry) }
                            },
                            onLongClick = {
                                showHistoryMenu(
                                    context,
                                    entry,
                                    onOpen = {
                                        memory.opened(key)
                                        val item = if (entry.kind == WatchKind.EPISODE) {
                                            StreamItem(entry.seriesId ?: entry.streamId, entry.seriesName ?: entry.title, entry.image, null, ContentType.SERIES, null, null)
                                        } else {
                                            StreamItem(entry.streamId, entry.title, entry.image, null, ContentType.MOVIE, entry.extension, null)
                                        }
                                        onOpen(item, emptyList())
                                    },
                                    onRemoved = { memory.moveTo(neighbourKey(keys, key)) },
                                ) {
                                    memory.opened(key)
                                    scope.launch { Playback.resume(context, entry) }
                                }
                            },
                        )
                    }
                }
            }
            downloadsRow()
            }

            HomeRow.RECENT_CHANNELS -> if (recentChannels.isNotEmpty()) {
                val keys = recentChannels.map { "rc-${it.key}" }
                shelf(R.string.recent_channels, focusIndex(row)) {
                    itemsIndexed(recentChannels, key = { _, e -> e.key }) { index, entry ->
                        val key = "rc-${entry.key}"
                        ChannelTile(
                            entry.title,
                            entry.image,
                            Modifier.remembered(memory, key).onFocusChanged { if (it.isFocused) memory.focused(key) },
                            onClick = {
                                memory.opened(key)
                                Playback.recentChannels(context, recentChannels, index)
                            },
                            onLongClick = {
                                showHistoryMenu(context, entry, onRemoved = { memory.moveTo(neighbourKey(keys, key)) }) {
                                    memory.opened(key)
                                    Playback.recentChannels(context, recentChannels, index)
                                }
                            },
                        )
                    }
                }
            }

            HomeRow.FAVOURITE_CHANNELS -> if (favoriteChannels.isNotEmpty()) {
                val keys = favoriteChannels.map { "fc-${it.id}" }
                shelf(R.string.favourite_channels, focusIndex(row)) {
                    items(favoriteChannels, key = { it.id }) { item ->
                        val key = "fc-${item.id}"
                        ChannelTile(
                            item.name,
                            item.icon,
                            Modifier.remembered(memory, key).onFocusChanged { if (it.isFocused) memory.focused(key) },
                            onClick = {
                                memory.opened(key)
                                onOpen(item, favoriteChannels)
                            },
                            onLongClick = {
                                showStreamItemMenu(
                                    context,
                                    item,
                                    onOpen = {
                                        memory.opened(key)
                                        onOpen(item, favoriteChannels)
                                    },
                                    onUnfavourite = { memory.moveTo(neighbourKey(keys, key)) },
                                    onHidden = { memory.moveTo(neighbourKey(keys, key)) },
                                )
                            },
                        )
                    }
                }
            }

            HomeRow.FAVOURITE_VOD -> if (favoriteVod.isNotEmpty()) {
                val keys = favoriteVod.map { "${it.type.name}-${it.id}" }
                shelf(R.string.favourite_vod, focusIndex(row)) {
                    items(favoriteVod, key = { "${it.type}-${it.id}" }) { item ->
                        PosterCard(
                            item,
                            Modifier.width(118.dp),
                            memory,
                            onUnfavourite = { memory.moveTo(neighbourKey(keys, "${item.type.name}-${item.id}")) },
                            onHidden = { memory.moveTo(neighbourKey(keys, "${item.type.name}-${item.id}")) },
                        ) { onOpen(item, favoriteVod) }
                    }
                }
            }

            HomeRow.NEW_MOVIES -> if (newMovies.isNotEmpty()) {
                shelf(R.string.new_movies, focusIndex(row)) {
                    items(newMovies) { item ->
                        PosterCard(
                            item,
                            Modifier.width(118.dp),
                            memory,
                            onHidden = { memory.moveTo(neighbourKey(newMovies.map { "${it.type.name}-${it.id}" }, "${item.type.name}-${item.id}")) },
                        ) { onOpen(item, newMovies) }
                    }
                }
            }

            HomeRow.NEW_SERIES -> if (newSeries.isNotEmpty()) {
                shelf(R.string.new_series, focusIndex(row)) {
                    items(newSeries) { item ->
                        PosterCard(
                            item,
                            Modifier.width(118.dp),
                            memory,
                            onHidden = { memory.moveTo(neighbourKey(newSeries.map { "${it.type.name}-${it.id}" }, "${item.type.name}-${item.id}")) },
                        ) { onOpen(item, newSeries) }
                    }
                }
            }
        }
    }
}

/**
 * A titled row. [focusIndex]: the item focus is coming back to, scrolled into view if it moved in
 * the row (what you watched goes to the front of Continue watching and Recently watched channels,
 * off screen, so focus had nowhere to go).
 */
internal fun LazyListScope.shelf(@StringRes title: Int, focusIndex: Int = -1, content: LazyListScope.() -> Unit) =
    shelf("shelf-$title", { stringResource(title) }, focusIndex, content)

/** A row with a title worked out when shown (a person's name). */
internal fun LazyListScope.shelf(
    key: String,
    title: @Composable () -> String,
    focusIndex: Int = -1,
    content: LazyListScope.() -> Unit,
) {
    item(key = key) {
        val state = rememberLazyListState()
        LaunchedEffect(focusIndex) {
            if (focusIndex >= 0 && state.layoutInfo.visibleItemsInfo.none { it.index == focusIndex }) {
                state.scrollToItem(focusIndex)
            }
        }
        Column(Modifier.padding(top = 14.dp)) {
            Text(
                title(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            LazyRow(
                state = state,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                content = content,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueCard(entry: WatchEntry, modifier: Modifier, onClick: () -> Unit, onLongClick: () -> Unit) {
    Column(
        modifier
            .width(210.dp)
            .focusRing(RoundedCornerShape(12.dp), focusedScale = 1.04f)
            .clip(RoundedCornerShape(12.dp))
            .pressable(onClick = onClick, onLongClick = onLongClick)
            .padding(cardPadding())
    ) {
        Box {
            Thumb(
                entry.image,
                entry.title,
                Modifier
                    .fillMaxWidth()
                    .height(118.dp),
                crop = true,
                corner = 10.dp,
            )
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(42.dp)
                    .background(Color(0x99000000), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White)
            }
            if (entry.upNext) {
                Text(
                    stringResource(R.string.up_next),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.Black,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .background(MaterialTheme.colorScheme.secondary, RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        // Same layout for every card (bar and both text lines always present) so rows don't shift.
        run {
            WatchBar(
                if (entry.upNext) null else entry.progress,
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .height(3.dp),
            )
        }
        Text(
            autoName(entry.title),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        val remaining = if (!entry.upNext && entry.duration > 0) {
            stringResource(R.string.time_left, formatTime((entry.duration - entry.position).coerceAtLeast(0)))
        } else {
            null
        }
        val detail = listOfNotNull(entry.displaySubtitle(androidx.compose.ui.platform.LocalContext.current), remaining).joinToString(" · ")
        Text(
            detail.ifEmpty { " " },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChannelTile(name: String, logo: String?, modifier: Modifier, onClick: () -> Unit, onLongClick: () -> Unit) {
    Column(
        modifier
            .width(132.dp)
            .focusRing(RoundedCornerShape(12.dp), focusedScale = 1.04f)
            .clip(RoundedCornerShape(12.dp))
            .pressable(onClick = onClick, onLongClick = onLongClick)
            .padding(cardPadding()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Thumb(
            logo,
            name,
            Modifier
                .fillMaxWidth()
                .height(78.dp),
            corner = 10.dp,
        )
        Text(
            name,
            style = MaterialTheme.typography.labelMedium,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun ExpiryBanner() {
    val exp = Session.auth?.expDate ?: return
    val context = LocalContext.current
    val now = System.currentTimeMillis() / 1000
    val daysLeft = (exp - now) / 86_400
    if (daysLeft > 7) return
    val date = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(exp * 1000))
    val text = when {
        exp <= now -> stringResource(R.string.expired, date)
        daysLeft < 1 -> stringResource(R.string.expires_today, date)
        else -> context.resources.getQuantityString(R.plurals.expires_in, daysLeft.toInt(), daysLeft.toInt(), date)
    }
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Warning, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun SearchResults(
    query: String,
    channels: List<StreamItem>,
    movies: List<StreamItem>,
    series: List<StreamItem>,
    stillLoading: Boolean,
    upTarget: FocusRequester?,
    onOpen: (StreamItem, List<StreamItem>) -> Unit,
) {
    val memory = rememberFocusMemory("home-search")
    // Forgiving search (typos, word order, punctuation) over big catalogues: off the main thread,
    // once typing pauses.
    val found by produceState<Triple<List<StreamItem>, List<StreamItem>, List<StreamItem>>?>(null, query, channels, movies, series) {
        kotlinx.coroutines.delay(200)
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            Triple(
                channels.searchBy(query) { it.name }.take(40),
                movies.searchBy(query) { it.name }.take(40),
                series.searchBy(query) { it.name }.take(40),
            )
        }
    }
    // An actor or director: their films and series in the library (looked up online, so a moment later).
    val person by produceState<Pair<String, PersonWorks?>?>(null, query, movies, series) {
        value = null
        kotlinx.coroutines.delay(450)
        value = query to PeopleSearch.find(query, movies, series)
    }
    val personWorks = person?.second
    val lookingForPerson = person == null && PeopleSearch.looksUp(query)
    LaunchedEffect(movies, series) { PeopleSearch.warm(movies, series) }
    val listState = rememberLazyListState()
    // The person's row comes a moment after the rest: show it, unless the list was scrolled down meanwhile.
    LaunchedEffect(personWorks) {
        if (personWorks != null && listState.firstVisibleItemIndex <= 1) listState.scrollToItem(0)
    }
    val results = found
    if (results == null) {
        LoadingView(stringResource(R.string.searching))
        return
    }
    val (foundChannels, foundMovies, foundSeries) = results

    if (foundChannels.isEmpty() && foundMovies.isEmpty() && foundSeries.isEmpty() && personWorks == null) {
        val searching = stillLoading || person == null
        when {
            lookingForPerson -> LoadingView(stringResource(R.string.looking_for_people, query.trim()))
            searching -> LoadingView(stringResource(R.string.searching))
            else -> MessageView(stringResource(R.string.nothing_found, query))
        }
        return
    }

    val channelsTitle = stringResource(R.string.tab_live)
    LazyColumn(Modifier.fillMaxSize().upExitTo(upTarget).pageTop(), state = listState, contentPadding = PaddingValues(bottom = 24.dp + LocalTabBarRoom.current)) {
        if (lookingForPerson) {
            item(key = "person-looking") {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    Text(
                        stringResource(R.string.looking_for_people, query.trim()),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (personWorks != null) {
            shelf("person-${personWorks.name}", { stringResource(R.string.with_person, personWorks.name) }) {
                items(personWorks.items, key = { "${it.type}-${it.id}" }) { item ->
                    PosterCard(item, Modifier.width(118.dp), memory) { onOpen(item, personWorks.items) }
                }
            }
        }
        if (foundMovies.isNotEmpty()) {
            shelf(R.string.tab_movies) {
                items(foundMovies) { item ->
                    PosterCard(item, Modifier.width(118.dp), memory) { onOpen(item, foundMovies) }
                }
            }
        }
        if (foundSeries.isNotEmpty()) {
            shelf(R.string.tab_series) {
                items(foundSeries) { item ->
                    PosterCard(item, Modifier.width(118.dp), memory) { onOpen(item, foundSeries) }
                }
            }
        }
        if (foundChannels.isNotEmpty()) {
            item(key = "channels-title") { SectionTitle(channelsTitle) }
            items(foundChannels) { item ->
                LiveRow(item, memory) { onOpen(item, foundChannels) }
            }
        }
    }
}
