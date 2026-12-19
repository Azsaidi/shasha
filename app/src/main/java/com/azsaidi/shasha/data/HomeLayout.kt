package com.azsaidi.shasha.data

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.azsaidi.shasha.R
import java.text.Collator

/** The rows on the Home tab. Which ones show, and their order, is chosen in Settings. */
enum class HomeRow(@StringRes val title: Int) {
    CONTINUE(R.string.continue_watching),
    DOWNLOADS(R.string.tab_downloads),
    FAVOURITE_CHANNELS(R.string.favourite_channels),
    FAVOURITE_VOD(R.string.favourite_vod),
    RECENT_CHANNELS(R.string.recent_channels),
    NEW_MOVIES(R.string.new_movies),
    NEW_SERIES(R.string.new_series),
}

/** How favourites are listed (Favourites tab, the Home rows and the TV home screen). */
enum class FavouriteSort(@StringRes val label: Int) {
    NAME(R.string.sort_name),
    NAME_DESC(R.string.sort_name_desc),
    NEWEST(R.string.sort_fav_newest),
    OLDEST(R.string.sort_fav_oldest),
}

/** Home row order and favourites order, kept in [Store] and observed by the screens. */
object HomeLayout {
    /** Favourites straight after Continue watching. */
    val DEFAULT_ROWS = HomeRow.entries.toList()

    var rows by mutableStateOf(load())
        private set

    /** Rows the person doesn't want on Home. */
    var hidden by mutableStateOf(rowsOf(Store.homeHidden).toSet())
        private set

    var favouriteSort by mutableStateOf(
        FavouriteSort.entries.firstOrNull { it.name == Store.favouriteSort } ?: FavouriteSort.NAME,
    )
        private set

    /** "CONTINUE,NEW_MOVIES" → the rows. */
    fun rowsOf(text: String): List<HomeRow> = text.split(',').mapNotNull { name -> HomeRow.entries.firstOrNull { it.name == name } }

    private fun load(): List<HomeRow> {
        val saved = rowsOf(Store.homeRows.orEmpty())
        return withNewRows(saved)
    }

    /**
     * A saved order from before Downloads was a row: it goes after Continue watching (where it always
     * showed); other rows added in later versions go to the end.
     */
    private fun withNewRows(saved: List<HomeRow>): List<HomeRow> {
        val list = saved.toMutableList()
        if (list.isNotEmpty() && HomeRow.DOWNLOADS !in list) list.add(list.indexOf(HomeRow.CONTINUE) + 1, HomeRow.DOWNLOADS)
        return (list + DEFAULT_ROWS).distinct()
    }

    /** Moves [row] up (-1) or down (+1). */
    fun move(row: HomeRow, delta: Int) {
        val list = rows.toMutableList()
        val from = list.indexOf(row)
        val to = from + delta
        if (from < 0 || to !in list.indices) return
        list.removeAt(from)
        list.add(to, row)
        save(list)
    }

    fun show(row: HomeRow, shown: Boolean) = hiddenSynced(if (shown) hidden - row else hidden + row)

    /** Also for a choice made on another device. */
    fun hiddenSynced(rows: Set<HomeRow>) {
        hidden = rows
        Store.homeHidden = hiddenText
    }

    val hiddenText: String get() = HomeRow.entries.filter { it in hidden }.joinToString(",") { it.name }

    fun reset() {
        save(DEFAULT_ROWS)
        hiddenSynced(emptySet())
    }

    /** The order chosen on another device. */
    fun rowsSynced(list: List<HomeRow>) = save(withNewRows(list))

    private fun save(list: List<HomeRow>) {
        rows = list
        Store.homeRows = list.joinToString(",") { it.name }
    }

    fun sortFavouritesBy(sort: FavouriteSort) {
        favouriteSort = sort
        Store.favouriteSort = sort.name
        WatchNext.requestSync()
    }
}

/**
 * Favourites in the chosen order. [Session.favorites] keeps the newest first; names compare the
 * way people read them (accents and Arabic included), ignoring case.
 */
fun List<StreamItem>.sortedFavourites(sort: FavouriteSort = HomeLayout.favouriteSort): List<StreamItem> {
    val collator = Collator.getInstance().apply { strength = Collator.SECONDARY }
    return when (sort) {
        FavouriteSort.NAME -> sortedWith { a, b -> collator.compare(a.name.trim(), b.name.trim()) }
        FavouriteSort.NAME_DESC -> sortedWith { a, b -> collator.compare(b.name.trim(), a.name.trim()) }
        FavouriteSort.NEWEST -> this
        FavouriteSort.OLDEST -> reversed()
    }
}
