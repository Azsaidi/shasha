package com.azsaidi.shasha.ui

import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Star
import com.azsaidi.shasha.data.Person
import com.azsaidi.shasha.data.People
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import android.content.Context
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.azsaidi.shasha.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.azsaidi.shasha.data.ContentType
import com.azsaidi.shasha.data.Episode
import com.azsaidi.shasha.data.Session
import com.azsaidi.shasha.data.SeriesInfo
import com.azsaidi.shasha.data.SkipTimes
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.foundation.background
import com.azsaidi.shasha.data.StreamItem
import com.azsaidi.shasha.data.VodInfo
import com.azsaidi.shasha.data.WatchEntry
import com.azsaidi.shasha.data.WatchKind
import com.azsaidi.shasha.data.tidyEpisodeTitle
import com.azsaidi.shasha.data.yearLabel
import com.azsaidi.shasha.player.Playback
import com.azsaidi.shasha.player.DownloadActions
import com.azsaidi.shasha.data.DownloadItem
import com.azsaidi.shasha.data.Downloads
import androidx.compose.material.icons.filled.Download
import androidx.compose.ui.focus.focusProperties
import kotlinx.coroutines.CancellationException

/** Screens at least this wide (TVs, tablets) have the trailer beside the title instead of above it. */
private const val WIDE = 720

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailScaffold(
    title: String,
    onBack: () -> Unit,
    onBackFocused: () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    // TV: going up to it shows the page from the top (poster and title), not where it was scrolled.
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .onFocusChanged { if (it.isFocused) onBackFocused() }
                            .focusRing(CircleShape),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
        content = content,
    )
}

@Composable
private fun FavoriteButton(item: StreamItem?, modifier: Modifier = Modifier) {
    if (item == null) return
    val favorite = Session.isFavorite(item)
    OutlinedButton(onClick = { Session.toggleFavorite(item) }, modifier = modifier.fillMaxWidth().focusRing(ButtonShape)) {
        Icon(
            if (favorite) Icons.Filled.Star else Icons.Filled.StarBorder,
            contentDescription = null,
            tint = if (favorite) FavoriteYellow else MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(8.dp))
        Text(stringResource(if (favorite) R.string.in_favourites else R.string.add_favourite))
    }
}

@Composable
private fun MetaText(parts: List<String?>) {
    val text = parts.filterNotNull().filter { it.isNotBlank() }.joinToString("  ·  ")
    if (text.isNotEmpty()) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Which parts the player can skip (intro, recap, end credits), known for this title. */
@Composable
private fun SkipsBadge(parts: List<SkipTimes.Part>) {
    val kinds = parts.map { it.kind }.toSet()
    if (kinds.isEmpty()) return
    val names = listOfNotNull(
        stringResource(R.string.skips_recap).takeIf { SkipTimes.Kind.RECAP in kinds },
        stringResource(R.string.skips_intro).takeIf { SkipTimes.Kind.INTRO in kinds },
        stringResource(R.string.skips_credits).takeIf { SkipTimes.Kind.CREDITS in kinds },
    )
    Row(
        Modifier
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.FastForward, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text(names.joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ExpandableText(text: String, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        maxLines = if (expanded) Int.MAX_VALUE else 4,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .focusRing(RoundedCornerShape(6.dp))
            .clickable { expanded = !expanded }
            // On TV, room for the outline around it.
            .then(if (rememberIsTv()) Modifier.padding(horizontal = 8.dp, vertical = 6.dp) else Modifier),
    )
}

@Composable
private fun PlayButton(label: String, focus: FocusRequester, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .height(50.dp)
            .focusRequester(focus)
            .focusRing(ButtonShape),
    ) {
        Icon(Icons.Filled.PlayArrow, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun MovieScreen(id: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val item = remember(id) { Session.findItem(ContentType.MOVIE, id) }
    var info by remember { mutableStateOf<VodInfo?>(null) }
    val isTv = rememberIsTv()
    val playFocus = remember { FocusRequester() }
    val memory = rememberFocusMemory("movie-$id")
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val trailer = rememberTrailer(info?.trailer, playFocus)
    val wide = LocalConfiguration.current.screenWidthDp >= WIDE
    var people by remember { mutableStateOf<List<Person>>(emptyList()) }
    var skips by remember { mutableStateOf<List<SkipTimes.Part>>(emptyList()) }

    LaunchedEffect(id) {
        info = try {
            Session.requireApi().vodInfo(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val i = info
        people = People.film(i?.tmdbId, i?.cast, i?.director, context.getString(R.string.director_role))
        skips = i?.tmdbId?.let { SkipTimes.lookUp(it) }.orEmpty()
    }
    if (isTv) LaunchedEffect(Unit) { if (!memory.isPending) runCatching { playFocus.requestFocus() } }

    // Reads the history state list, so this updates when you come back from the player.
    val entry = Session.historyEntry(WatchKind.MOVIE, id)
    val resumeAt = entry?.takeIf { !it.finished && it.position > 10_000 }?.position ?: 0L
    val title = item?.name ?: info?.name ?: stringResource(R.string.movie)
    val image = info?.cover ?: item?.icon
    // Name and description in the app's language when they're in the other one.
    val titleTranslated = translatedTitle(title)
    val plotTranslated = translated(info?.plot)
    val genreTranslated = translated(info?.genre)
    var original by rememberSaveable { mutableStateOf(false) }
    val shownTitle = if (original) title else titleTranslated ?: title

    fun play(fromStart: Boolean) {
        memory.opened("play")
        Playback.movie(context, id, title, item?.icon ?: image, info?.extension ?: item?.extension, fromStart)
    }

    TrailerPage { DetailScaffold(shownTitle, onBack, onBackFocused = { scope.launch { scroll.animateScrollTo(0) } }) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!wide) TrailerVideo(trailer)
            Row {
                Thumb(
                    image,
                    title,
                    Modifier
                        .width(130.dp)
                        .aspectRatio(2f / 3f),
                    crop = true,
                    corner = 12.dp,
                )
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(shownTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    MetaText(listOf(yearLabel(info?.releaseDate, title), info?.duration, ratingLabel(info?.rating, item?.rating)))
                    info?.genre?.let {
                        Text(if (original) it else genreTranslated ?: it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    SkipsBadge(skips)
                    if (entry?.finished == true) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.watched), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
                if (wide) TrailerVideo(trailer, Modifier.padding(start = 16.dp).width(360.dp))
            }

            PlayButton(
                if (resumeAt > 0) stringResource(R.string.resume_from, formatTime(resumeAt)) else stringResource(R.string.play),
                playFocus,
                Modifier.remembered(memory, "play"),
            ) { play(fromStart = false) }
            if (resumeAt > 0 && entry != null && entry.duration > 0) {
                WatchBar(entry.progress, Modifier.fillMaxWidth().height(4.dp))
            }
            if (resumeAt > 0) {
                TextButton(onClick = { play(fromStart = true) }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) {
                    Text(stringResource(R.string.start_over))
                }
            }
            TrailerButton(trailer)
            FavoriteButton(item)
            MovieDownloadButton(
                onDownload = { DownloadActions.movie(context, id, title, item?.icon ?: image, info?.extension ?: item?.extension) },
                item = Downloads.find(WatchKind.MOVIE, id),
            )

            info?.plot?.let { ExpandableText(if (original) it else plotTranslated ?: it) }
            if (titleTranslated != null || plotTranslated != null || genreTranslated != null) TranslatedNote(original) { original = !original }
            if (people.isNotEmpty()) CastRow(people, original)
        }
    } }
}

/** What the big button on a series page should do. */
internal data class SeriesAction(val label: String, val season: Int, val index: Int, val fromStart: Boolean)

internal fun seriesAction(context: Context, info: SeriesInfo, latest: WatchEntry?): SeriesAction? {
    val seasons = info.seasons.filterValues { it.isNotEmpty() }
    val first = seasons.entries.firstOrNull() ?: return null
    fun code(ep: Episode) = context.getString(R.string.episode_code, ep.season, ep.number)
    if (latest != null) {
        for ((season, episodes) in seasons) {
            val index = episodes.indexOfFirst { it.id == latest.streamId }
            if (index < 0) continue
            val ep = episodes[index]
            if (!latest.finished) {
                val label = if (latest.position > 10_000) {
                    context.getString(R.string.resume_ep, code(ep), formatTime(latest.position))
                } else {
                    context.getString(R.string.play_ep, code(ep))
                }
                return SeriesAction(label, season, index, fromStart = false)
            }
            // Finished: move on to the next episode, crossing into the next season if needed.
            if (index + 1 < episodes.size) {
                return SeriesAction(context.getString(R.string.play_next_ep, code(episodes[index + 1])), season, index + 1, fromStart = true)
            }
            val keys = seasons.keys.toList()
            val nextSeason = keys.getOrNull(keys.indexOf(season) + 1)
            if (nextSeason != null) {
                val next = seasons.getValue(nextSeason).first()
                return SeriesAction(context.getString(R.string.play_next_ep, code(next)), nextSeason, 0, fromStart = true)
            }
            return SeriesAction(context.getString(R.string.watch_again, code(first.value[0])), first.key, 0, fromStart = true)
        }
    }
    return SeriesAction(context.getString(R.string.play_ep, code(first.value[0])), first.key, 0, fromStart = true)
}

@Composable
fun SeriesScreen(id: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val item = remember(id) { Session.findItem(ContentType.SERIES, id) }
    var state by remember { mutableStateOf<Load<SeriesInfo>>(Load.Loading) }
    var retry by remember { mutableIntStateOf(0) }
    var selectedSeason by rememberSaveable { mutableIntStateOf(-1) }
    val isTv = rememberIsTv()
    val playFocus = remember { FocusRequester() }
    val memory = rememberFocusMemory("series-$id")
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Up/Down past the Season chips: the remote skipped them (only Left/Right reached them).
    // These link the chips to the controls above and below them.
    val seasonFocus = remember { FocusRequester() }
    val aboveSeasons = remember { FocusRequester() }
    val belowSeasons = remember { FocusRequester() }
    var people by remember { mutableStateOf<List<Person>>(emptyList()) }
    LaunchedEffect(id) { people = People.series(item?.name ?: return@LaunchedEffect) }

    LaunchedEffect(id, retry) {
        state = Load.Loading
        state = try {
            Load.Ready(Session.requireApi().seriesInfo(id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Load.Failed(friendlyError(context, e))
        }
    }

    val title = item?.name ?: (state as? Load.Ready<SeriesInfo>)?.value?.name ?: stringResource(R.string.tab_series)
    val titleTranslated = translatedTitle(title)
    val plotTranslated = translated((state as? Load.Ready<SeriesInfo>)?.value?.plot)
    val genreTranslated = translated((state as? Load.Ready<SeriesInfo>)?.value?.genre)
    var original by rememberSaveable { mutableStateOf(false) }
    val shownTitle = if (original) title else titleTranslated ?: title
    val trailer = rememberTrailer((state as? Load.Ready<SeriesInfo>)?.value?.trailer, playFocus)
    val wide = LocalConfiguration.current.screenWidthDp >= WIDE

    TrailerPage { DetailScaffold(shownTitle, onBack, onBackFocused = { scope.launch { listState.animateScrollToItem(0) } }) { padding ->
        when (val s = state) {
            is Load.Loading -> Column(Modifier.padding(padding)) { LoadingView(stringResource(R.string.loading_episodes)) }
            is Load.Failed -> Column(Modifier.padding(padding)) {
                MessageView(stringResource(R.string.couldnt_load_series), s.message, stringResource(R.string.try_again)) { retry++ }
            }
            is Load.Ready -> {
                val info = s.value
                val cover = info.cover ?: item?.icon
                val latest = Session.latestEpisode(id)
                val action = seriesAction(context, info, latest)
                // Skippable parts of the episode the big button plays (as known for that episode).
                val target = action?.let { info.seasons[it.season]?.getOrNull(it.index) }
                var skips by remember(id) { mutableStateOf<List<SkipTimes.Part>>(emptyList()) }
                LaunchedEffect(id, target?.season, target?.number) {
                    skips = target?.let { SkipTimes.lookUpEpisode(title, it.season, it.number) }.orEmpty()
                }
                val seasons = info.seasons.keys.toList()
                val season = when {
                    selectedSeason in seasons -> selectedSeason
                    action != null -> action.season
                    else -> seasons.firstOrNull() ?: -1
                }
                val episodes = info.seasons[season].orEmpty()

                fun playSeason(seasonNumber: Int, index: Int, fromStart: Boolean) {
                    val list = info.seasons[seasonNumber].orEmpty()
                    if (list.isEmpty()) return
                    Playback.episodes(context, id, title, cover, list, index, fromStart)
                }

                if (isTv) LaunchedEffect(Unit) { if (!memory.isPending) runCatching { playFocus.requestFocus() } }

                LazyColumn(Modifier.padding(padding), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
                    item {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (!wide) TrailerVideo(trailer)
                            SeriesHeader(item, info, title, shownTitle, if (original) info.genre else genreTranslated ?: info.genre, skips) {
                                if (wide) TrailerVideo(trailer, Modifier.padding(start = 16.dp).width(360.dp))
                            }
                            if (action != null) {
                                PlayButton(action.label, playFocus, Modifier.remembered(memory, "play")) {
                                    memory.opened("play")
                                    playSeason(action.season, action.index, action.fromStart)
                                }
                            }
                            TrailerButton(trailer)
                            val plot = info.plot
                            val chips = isTv && seasons.size > 1
                            // Down from the last control here goes to the Season chips.
                            val toChips = if (chips) Modifier.focusProperties { down = seasonFocus } else Modifier
                            // The last control before the seasons takes the link to the Season chips
                            // (Down from it goes there), so "Show original" can't be skipped.
                            val note = titleTranslated != null || plotTranslated != null || genreTranslated != null
                            val linked = Modifier.focusRequester(aboveSeasons).then(toChips)
                            // With a cast row, that's the last control (every photo goes Down to the chips).
                            val last = if (people.isEmpty()) linked else Modifier
                            FavoriteButton(item, if (plot == null && !note) last else Modifier)
                            plot?.let { ExpandableText(if (original) it else plotTranslated ?: it, if (note) Modifier else last) }
                            if (note) TranslatedNote(original, last) { original = !original }
                            if (people.isNotEmpty()) CastRow(people, original, first = Modifier.focusRequester(aboveSeasons), each = toChips)
                        }
                    }
                    if (seasons.isEmpty()) {
                        item { MessageView(stringResource(R.string.no_episodes)) }
                    } else {
                        if (seasons.size > 1) {
                            item {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    items(seasons) { number ->
                                        FilterChip(
                                            selected = number == season,
                                            onClick = { selectedSeason = number },
                                            label = { Text(stringResource(R.string.season_n, number)) },
                                            modifier = Modifier
                                                // Coming from above or below lands on the season shown.
                                                .then(if (number == season) Modifier.focusRequester(seasonFocus) else Modifier)
                                                .then(
                                                    if (isTv) {
                                                        Modifier.focusProperties {
                                                            // Nothing above to link to without a plot or favourite button.
                                                            up = if (info.plot != null || item != null) aboveSeasons else FocusRequester.Default
                                                            down = belowSeasons
                                                        }
                                                    } else {
                                                        Modifier
                                                    },
                                                )
                                                .focusRing(RoundedCornerShape(8.dp)),
                                        )
                                    }
                                }
                            }
                        } else {
                            item {
                                Text(
                                    stringResource(R.string.season_n, season),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                        }
                        item {
                            OutlinedButton(
                                onClick = { DownloadActions.episodes(context, id, title, cover, episodes) },
                                modifier = Modifier
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                                    .fillMaxWidth()
                                    .focusRequester(belowSeasons)
                                    .then(if (isTv && seasons.size > 1) Modifier.focusProperties { up = seasonFocus } else Modifier)
                                    .focusRing(ButtonShape),
                            ) {
                                Icon(Icons.Filled.Download, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.download_season, season))
                            }
                        }
                        itemsIndexed(episodes) { index, episode ->
                            val watch = Session.historyEntry(WatchKind.EPISODE, episode.id)
                            val play = {
                                memory.opened("ep-${episode.id}")
                                playSeason(season, index, fromStart = false)
                            }
                            EpisodeRow(
                                episode,
                                cover,
                                watch,
                                Modifier.remembered(memory, "ep-${episode.id}"),
                                seriesName = title,
                                original = original,
                                download = Downloads.find(WatchKind.EPISODE, episode.id),
                                onDownload = { DownloadActions.episodes(context, id, title, cover, listOf(episode)) },
                                onLongClick = { showEpisodeMenu(context, episode, id, title, cover, play) },
                                onClick = play,
                            )
                        }
                    }
                }
            }
        }
    } }
}

@Composable
private fun SeriesHeader(item: StreamItem?, info: SeriesInfo, title: String, shownTitle: String, genre: String?, skips: List<SkipTimes.Part>, beside: @Composable () -> Unit) {
    Row {
        Thumb(
            info.cover ?: item?.icon,
            title,
            Modifier
                .width(120.dp)
                .aspectRatio(2f / 3f),
            crop = true,
            corner = 12.dp,
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(shownTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            MetaText(
                listOf(
                    yearLabel(info.releaseDate, title),
                    LocalContext.current.resources.getQuantityString(R.plurals.seasons, info.seasons.size, info.seasons.size),
                    ratingLabel(info.rating, item?.rating),
                )
            )
            genre?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SkipsBadge(skips)
        }
        beside()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EpisodeRow(
    episode: Episode,
    fallbackImage: String?,
    watch: WatchEntry?,
    modifier: Modifier,
    seriesName: String,
    original: Boolean,
    download: DownloadItem?,
    onDownload: () -> Unit,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
) {
    val rowFocus = remember { FocusRequester() }
    val downloadFocus = remember { FocusRequester() }
    ListItem(
        headlineContent = {
            val tidy = tidyEpisodeTitle(episode.title, seriesName)
            val name = if (original) tidy else tidy?.let { translatedTitle(it) ?: it }
            // "3. Name", or "Episode 3" when it has no name of its own (not "3. Episode 3").
            Text(
                if (name != null) "${episode.number}. $name" else stringResource(R.string.episode_n, episode.number),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            val details = listOfNotNull(
                episode.duration,
                when {
                    watch == null -> null
                    watch.finished -> stringResource(R.string.watched)
                    watch.position > 10_000 -> stringResource(R.string.stopped_at, formatTime(watch.position))
                    else -> null
                },
                episode.plot?.let { if (original) it else translated(it) ?: it },
            ).joinToString(" · ")
            if (details.isNotEmpty()) Text(details, maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = {
            Box {
                Thumb(
                    episode.image ?: fallbackImage,
                    "${episode.number}",
                    Modifier.size(width = 104.dp, height = 58.dp),
                    crop = true,
                )
                if (watch != null && !watch.finished && watch.progress > 0f) {
                    WatchBar(
                        watch.progress,
                        Modifier
                            .align(Alignment.BottomCenter)
                            .width(104.dp)
                            .height(3.dp),
                    )
                }
                if (watch?.finished == true) {
                    Icon(
                        Icons.Filled.CheckCircle,
                        contentDescription = stringResource(R.string.watched),
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .size(18.dp),
                    )
                }
            }
        },
        trailingContent = {
            EpisodeDownloadIcon(
                download,
                onDownload,
                Modifier
                    .focusRequester(downloadFocus)
                    .focusProperties { start = rowFocus },
            )
        },
        modifier = modifier
            .focusRequester(rowFocus)
            .focusProperties { end = downloadFocus }
            .focusRing(RoundedCornerShape(10.dp))
            .clip(RoundedCornerShape(10.dp))
            .pressable(onClick = onClick, onLongClick = onLongClick),
    )
}

/** "★ 7.4" from the first real rating; null when there is none (providers send 0 for "no rating"). */
private fun ratingLabel(vararg ratings: String?): String? =
    ratings.firstNotNullOfOrNull { r -> r?.trim()?.toDoubleOrNull()?.takeIf { it > 0 } }
        ?.let { String.format(java.util.Locale.US, "★ %.1f", it) }
