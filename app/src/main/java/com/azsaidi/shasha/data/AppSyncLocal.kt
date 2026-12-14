package com.azsaidi.shasha.data

import com.azsaidi.shasha.player.ClaritySettings
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** This device's data as rows of the Shasha account, and back. The row format is in supabase/SYNC.md. */
internal class AppSyncLocal : SyncLocal {
    /** Changes from the account are being put in: saving them isn't a change made here. */
    var applying = false
        private set

    override fun accounts(state: SyncState): List<Account>? =
        // Nothing saved at all is normal on a new device, but not once playlists have synced.
        Store.readableAccounts() ?: if (Store.hasAccounts || state.profiles.isNotEmpty()) null else emptyList()

    override fun snapshot(state: SyncState): List<SyncItem>? {
        val items = ArrayList<SyncItem>()
        for (acc in accounts(state) ?: return null) {
            val rid = state.profiles[acc.id] ?: continue
            items.add(
                SyncItem(
                    "profile:$rid",
                    JSONObject().with("name", acc.name).with("server", acc.server).with("username", acc.username).with("password", acc.password),
                    1,
                ),
            )
            // Lost here but not in the account: fetch it again instead of deleting it there.
            fun lost(saved: Boolean, prefix: String) = !saved && state.rows.keys.any { it.startsWith("$prefix:$rid:") }
            if (lost(Store.hasFavorites(acc.id), "fav") || lost(Store.hasHidden(acc.id), "hide") || lost(Store.hasHistory(acc.id), "hist")) SyncEngine.reset(state)
            val open = Session.account?.id == acc.id
            (if (open) Session.favorites else Store.favorites(acc.id)).forEach { items.add(SyncItem(favId(rid, it), favData(it), 0)) }
            (if (open) Session.hidden else Store.hidden(acc.id)).forEach { items.add(SyncItem(hideId(rid, it), favData(it), 0)) }
            (if (open) Session.history else Store.history(acc.id)).forEach {
                items.add(SyncItem(histId(rid, it), histData(it), maxOf(2, it.updatedAt)))
            }
        }
        Store.searches().forEach { items.add(SyncItem(searchId(it), JSONObject().with("text", it), 0)) }
        Store.allClarity().forEach { (key, s) -> items.add(SyncItem("clarity:$key", clarityData(s), 1)) }

        // One never touched isn't sent, so it can't override a choice made on another device.
        fun setting(name: String, value: Any, normal: Any) {
            val id = "setting:$name"
            if (value != normal || id in state.rows) items.add(SyncItem(id, JSONObject().put("value", value), 1))
        }
        setting("hideAdult", Store.hideAdult, false)
        setting("downloadWhileWatching", Store.downloadWhileWatching, true)
        setting("autoRefreshDays", Store.autoRefreshDays, 7)
        setting("autoPip", Store.autoPip, true)
        setting("autoTrailers", Store.autoTrailers, true)
        setting("favouriteSort", HomeLayout.favouriteSort.name, FavouriteSort.NAME.name)
        setting("homeRows", rowText(HomeLayout.rows), rowText(HomeLayout.DEFAULT_ROWS))
        setting("homeHidden", HomeLayout.hiddenText, "")
        return items
    }

    private fun rowText(rows: List<HomeRow>) = rows.joinToString(",") { it.name }
    private fun favId(rid: String, f: StreamItem) = "fav:$rid:${f.type.name}:${f.id}"
    private fun hideId(rid: String, f: StreamItem) = "hide:$rid:${f.type.name}:${f.id}"
    private fun histId(rid: String, h: WatchEntry) = "hist:$rid:${h.kind.name}:${h.streamId}"
    private fun searchId(q: String) = "search:" + q.lowercase(Locale.ROOT)

    private fun favData(f: StreamItem) = JSONObject()
        .with("name", f.name).with("icon", f.icon).with("categoryId", f.categoryId).with("ext", f.extension).with("rating", f.rating)
        .apply {
            if ((f.added ?: 0) > 0) put("added", f.added)
            if ((f.year ?: 0) > 0) put("year", f.year)
        }

    // Positions are milliseconds in this app and seconds in the account.
    private fun histData(h: WatchEntry) = JSONObject()
        .with("title", h.title).with("subtitle", h.subtitle).with("image", h.image).with("ext", h.extension)
        .with("seriesId", h.seriesId).with("seriesName", h.seriesName)
        .put("pos", h.position / 1000.0).put("dur", h.duration / 1000.0)
        .put("finished", h.finished).put("upNext", h.upNext).put("at", h.updatedAt)

    private fun clarityData(s: ClaritySettings?): JSONObject {
        if (s == null) return JSONObject().put("off", true)
        fun round(v: Float) = (v * 1000.0).roundToInt() / 1000.0
        return JSONObject()
            .put("dialogue", round(s.dialogue)).put("air", round(s.air)).put("treble", round(s.treble)).put("mud", round(s.mud))
            .put("focus", round(s.focus)).put("tame", round(s.tame)).put("balance", round(s.balance))
    }

    override fun apply(rows: List<CloudRow>, state: SyncState) {
        applying = true
        try {
            val before = state.profiles.size
            val edited = applyProfiles(rows, state)
            val added = state.profiles.size > before
            state.profiles.toMap().forEach { (localId, rid) -> applyData(localId, rid, rows, state) }
            edited?.let { Session.accountEdited(it, null) }
            applySearches(rows, state)
            applySettings(rows)
            // Signed in on a device with nothing on it: open the playlist that just arrived.
            if (added && Session.account == null) Store.accounts().singleOrNull()?.let { Session.open(it) }
            if (rows.any { it.id.startsWith("profile:") }) Cloud.playlistsChanged()
        } finally {
            applying = false
        }
    }

    /** Adds, edits and removes playlists. Returns the open one if its details changed. */
    private fun applyProfiles(rows: List<CloudRow>, state: SyncState): Account? {
        var edited: Account? = null
        for (r in rows) {
            if (!r.id.startsWith("profile:")) continue
            val rid = r.id.removePrefix("profile:")
            val localId = state.profiles.entries.firstOrNull { it.value == rid }?.key
            if (r.deleted) {
                SyncEngine.dropProfile(state, rid)
                if (localId == null) continue
                val open = Session.account?.id == localId
                Store.removeAccount(localId)
                if (open) Store.accounts().firstOrNull()?.let { Session.open(it) } ?: Session.close()
                continue
            }
            val data = r.data ?: continue
            val account = Account(
                id = localId ?: UUID.randomUUID().toString(),
                name = data.text("name") ?: data.text("server").orEmpty(),
                server = data.text("server") ?: continue,
                username = data.text("username") ?: continue,
                password = data.text("password").orEmpty(),
            )
            state.profiles[account.id] = rid
            Store.addAccount(account)
            if (Session.account?.id == account.id) edited = account
        }
        return edited
    }

    private fun applyData(localId: String, rid: String, rows: List<CloudRow>, state: SyncState) {
        val favRows = rows.filter { it.id.startsWith("fav:$rid:") }.associateBy { it.id }
        val hideRows = rows.filter { it.id.startsWith("hide:$rid:") }.associateBy { it.id }
        val histRows = rows.filter { it.id.startsWith("hist:$rid:") }.associateBy { it.id }
        if (favRows.isNotEmpty()) {
            val list = Store.favorites(localId).filter { favId(rid, it) !in favRows } + favRows.values.mapNotNull { title(it, "fav:$rid:") }
            Session.favoritesSynced(localId, list.sortedByDescending { state.rows[favId(rid, it)]?.at ?: 0L })
        }
        if (hideRows.isNotEmpty()) {
            val list = Store.hidden(localId).filter { hideId(rid, it) !in hideRows } + hideRows.values.mapNotNull { title(it, "hide:$rid:") }
            Session.hiddenSynced(localId, list.sortedByDescending { state.rows[hideId(rid, it)]?.at ?: 0L })
        }
        if (histRows.isNotEmpty()) {
            val list = Store.history(localId).filter { histId(rid, it) !in histRows } + histRows.values.mapNotNull { history(it, rid) }
            Session.historySynced(localId, list.sortedByDescending { it.updatedAt })
        }
    }

    override fun openAccount(): String? = Session.account?.id ?: Store.lastAccountId

    override fun merge(keep: Account, other: Account, rid: String, take: Set<String>, drop: Set<String>, state: SyncState) {
        applying = true
        try {
            fun <T> both(mine: List<T>, theirs: List<T>, id: (T) -> String) =
                mine.filter { id(it) !in take && id(it) !in drop } + theirs.filter { id(it) in take }
            fun newest(list: List<StreamItem>, id: (StreamItem) -> String) = list.sortedByDescending { state.rows[id(it)]?.at ?: 0L }
            Session.favoritesSynced(keep.id, newest(both(Store.favorites(keep.id), Store.favorites(other.id)) { favId(rid, it) }) { favId(rid, it) })
            Session.hiddenSynced(keep.id, newest(both(Store.hidden(keep.id), Store.hidden(other.id)) { hideId(rid, it) }) { hideId(rid, it) })
            Session.historySynced(keep.id, both(Store.history(keep.id), Store.history(other.id)) { histId(rid, it) }.sortedByDescending { it.updatedAt })
            Downloads.accountMerged(other.id, keep.id)
            Store.addAccount(keep)
            Store.removeAccount(other.id)
            Session.accountEdited(keep, null)
            Cloud.playlistsChanged()
        } finally {
            applying = false
        }
    }

    /** A favourite or a title hidden from Home. */
    private fun title(r: CloudRow, prefix: String): StreamItem? {
        val d = r.data
        if (r.deleted || d == null) return null
        val (kind, id) = split(r.id.removePrefix(prefix)) ?: return null
        return StreamItem(
            id = id,
            name = d.text("name").orEmpty(),
            icon = d.text("icon"),
            categoryId = d.text("categoryId"),
            type = ContentType.entries.firstOrNull { it.name == kind } ?: return null,
            extension = d.text("ext"),
            rating = d.text("rating"),
            added = d.optLong("added", 0L).takeIf { it > 0 },
            year = d.optInt("year", 0).takeIf { it > 0 },
        )
    }

    private fun history(r: CloudRow, rid: String): WatchEntry? {
        val d = r.data
        if (r.deleted || d == null) return null
        val (kind, id) = split(r.id.removePrefix("hist:$rid:")) ?: return null
        return WatchEntry(
            kind = WatchKind.entries.firstOrNull { it.name == kind } ?: return null,
            streamId = id,
            title = d.text("title").orEmpty(),
            subtitle = d.text("subtitle"),
            image = d.text("image"),
            extension = d.text("ext"),
            seriesId = d.text("seriesId"),
            seriesName = d.text("seriesName"),
            position = (d.optDouble("pos", 0.0) * 1000).roundToLong(),
            duration = (d.optDouble("dur", 0.0) * 1000).roundToLong(),
            finished = d.optBoolean("finished"),
            upNext = d.optBoolean("upNext"),
            updatedAt = d.optLong("at", r.changedAt),
        )
    }

    /** "MOVIE:123" → its two parts. */
    private fun split(rest: String): Pair<String, String>? {
        val colon = rest.indexOf(':')
        return if (colon > 0 && colon < rest.lastIndex) rest.take(colon) to rest.substring(colon + 1) else null
    }

    private fun applySearches(rows: List<CloudRow>, state: SyncState) {
        val changed = rows.filter { it.id.startsWith("search:") }.associateBy { it.id }
        if (changed.isEmpty()) return
        val list = Store.searches().filter { searchId(it) !in changed } + changed.values.filter { !it.deleted }.mapNotNull { it.data?.text("text") }
        Session.searchesSynced(list.sortedByDescending { state.rows[searchId(it)]?.at ?: 0L }.take(10))
    }

    private fun applySettings(rows: List<CloudRow>) {
        for (r in rows) {
            val d = r.data
            if (r.deleted || d == null) continue
            if (r.id.startsWith("clarity:")) {
                fun f(key: String) = d.optDouble(key, 0.0).toFloat()
                val s = if (d.optBoolean("off")) {
                    null
                } else {
                    ClaritySettings(f("dialogue"), f("air"), f("treble"), f("mud"), f("focus"), f("tame"), f("balance"))
                }
                Store.setClarity(r.id.removePrefix("clarity:"), s)
                continue
            }
            if (!d.has("value")) continue
            when (r.id) {
                "setting:hideAdult" -> Session.updateHideAdult(d.optBoolean("value", Store.hideAdult))
                "setting:downloadWhileWatching" -> Store.downloadWhileWatching = d.optBoolean("value", Store.downloadWhileWatching)
                "setting:autoPip" -> Store.autoPip = d.optBoolean("value", Store.autoPip)
                "setting:autoTrailers" -> Store.autoTrailers = d.optBoolean("value", Store.autoTrailers)
                "setting:autoRefreshDays" -> Store.autoRefreshDays = d.optInt("value", Store.autoRefreshDays)
                "setting:favouriteSort" -> FavouriteSort.entries.firstOrNull { it.name == d.text("value") }?.let(HomeLayout::sortFavouritesBy)
                "setting:homeRows" -> {
                    val order = HomeLayout.rowsOf(d.text("value").orEmpty())
                    if (order.isNotEmpty()) HomeLayout.rowsSynced(order)
                }
                // (Empty when every row shows again.)
                "setting:homeHidden" -> HomeLayout.hiddenSynced(HomeLayout.rowsOf(d.text("value").orEmpty()).toSet())
            }
        }
    }

    companion object {
        /** What [Store] calls the things that sync (some are the start of a key). */
        val SYNCED_KEYS = listOf(
            "accounts", "fav:", "history:", "hidden:", "searches", "claritySettings:",
            "hide_adult", "download_while_watching", "auto_refresh_days", "auto_pip", "auto_trailers", "favourite_sort", "home_rows", "home_hidden",
        )

        /** A text field, or null when it's missing or empty. */
        private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).ifEmpty { null }

        /** Adds a field unless it's empty. */
        private fun JSONObject.with(key: String, value: String?): JSONObject {
            if (!value.isNullOrEmpty()) put(key, value.replace("\u0000", ""))
            return this
        }
    }
}
