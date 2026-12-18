package com.azsaidi.shasha.data

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * One thing on this device that syncs. [firstAt] is its change time when a device first joins an account:
 * 0 = now (keeping the order), 1 = the account's copy wins.
 */
class SyncItem(val id: String, val data: JSONObject, val firstAt: Long)

/** One row as the server has it. */
class CloudRow(val id: String, val data: JSONObject?, val deleted: Boolean, val changedAt: Long, val serverAt: String)

/** One change to send. */
class CloudChange(val id: String, val data: JSONObject?, val deleted: Boolean, val changedAt: Long)

/** [hash] is a fingerprint of the data, to notice changes; [at] when it changed (Unix ms). */
class SyncRow(var hash: String, var at: Long)

/** What this device knows about the account, kept between runs. */
class SyncState {
    /** Playlist id on this device → its id in the account. */
    val profiles = LinkedHashMap<String, String>()
    val rows = LinkedHashMap<String, SyncRow>()

    /** Changed here, not sent yet. */
    val dirty = LinkedHashSet<String>()

    /** Deleted here, not sent yet (id → when). */
    val gone = LinkedHashMap<String, Long>()

    /** The server time everything has been read up to; null until the first sync. */
    var cursor: String? = null

    /** A playlist was added here: rows of it that were skipped before (it may be one that comes back) are wanted now. */
    var readAll = false

    /** The [SyncEngine.FORMAT] of the app that last used this. */
    var format = 0

    fun toJson(): JSONObject = JSONObject()
        .put("profiles", JSONObject().also { o -> profiles.forEach { (k, v) -> o.put(k, v) } })
        .put("rows", JSONObject().also { o -> rows.forEach { (k, v) -> o.put(k, JSONArray().put(v.hash).put(v.at)) } })
        .put("dirty", JSONArray().also { a -> dirty.forEach { a.put(it) } })
        .put("gone", JSONObject().also { o -> gone.forEach { (k, v) -> o.put(k, v) } })
        .put("cursor", cursor ?: JSONObject.NULL)
        .put("readAll", readAll)
        .put("format", format)

    companion object {
        fun fromJson(o: JSONObject) = SyncState().apply {
            o.getJSONObject("profiles").let { p -> p.keys().forEach { profiles[it] = p.getString(it) } }
            o.getJSONObject("rows").let { r ->
                r.keys().forEach { id -> r.getJSONArray(id).let { rows[id] = SyncRow(it.getString(0), it.getLong(1)) } }
            }
            o.getJSONArray("dirty").let { a -> for (i in 0 until a.length()) dirty.add(a.getString(i)) }
            o.getJSONObject("gone").let { g -> g.keys().forEach { gone[it] = g.getLong(it) } }
            cursor = if (o.isNull("cursor")) null else o.getString("cursor")
            readAll = o.optBoolean("readAll")
            format = o.optInt("format")
        }
    }
}

/** The device's own data, as the engine needs it. */
interface SyncLocal {
    /** The playlists on this device, or null when they can't be read right now. */
    fun accounts(state: SyncState): List<Account>?

    /** Everything that syncs, or null when something can't be read right now. */
    fun snapshot(state: SyncState): List<SyncItem>?

    /** Puts changes from the account into the app's data. */
    fun apply(rows: List<CloudRow>, state: SyncState)

    /** The playlist that's open: the one to keep when two turn out to be the same. */
    fun openAccount(): String?

    /**
     * [other] is the same login as [keep]: takes over its things named in [take], drops [keep]'s own things named in
     * [take] or [drop], and removes [other]. Row ids are [rid]'s; [state] already has everything under it.
     * [keep] comes with the details it should have from now on.
     */
    fun merge(keep: Account, other: Account, rid: String, take: Set<String>, drop: Set<String>, state: SyncState)
}

interface SyncServer {
    suspend fun pull(since: String?, limit: Int): List<CloudRow>

    /** Sends changes; returns the rows the server took (it skips ones older than its own). */
    suspend fun push(changes: List<CloudChange>): List<CloudRow>
}

/**
 * Keeps the device and the account the same: finds what changed here by comparing with what was last synced,
 * and the newest change of each row wins. Same rules in the Windows and iPhone apps (supabase/SYNC.md).
 */
class SyncEngine(
    val state: SyncState,
    private val local: SyncLocal,
    private val server: SyncServer,
    private val now: () -> Long,
    private val save: () -> Unit,
) {
    /** Rows already handled, by server time: reading overlaps a little, so they come again. */
    private val seen = HashMap<String, String>()

    init {
        if (state.format < FORMAT) {
            state.readAll = true
            state.format = FORMAT
        }
    }

    val hasChanges: Boolean get() = state.dirty.isNotEmpty() || state.gone.isNotEmpty()

    /** All that's waiting is how far something was watched. */
    val onlyWatching: Boolean get() = state.gone.isEmpty() && state.dirty.all { it.startsWith("hist:") }

    /** Whether a row missing from this device means it was deleted here. */
    private fun owned(id: String): Boolean {
        val rid = profileOf(id) ?: return id.startsWith("search:")
        return state.profiles.containsValue(rid)
    }

    /** Notes what changed on this device since last time. False when the data couldn't be read. */
    fun scan(): Boolean = state.cursor != null && scan(first = false)

    private fun scan(first: Boolean): Boolean {
        val accounts = local.accounts(state) ?: return false
        for (acc in accounts) {
            if (state.profiles.containsKey(acc.id)) continue
            val base = profileId(acc.server, acc.username)
            var rid = base
            var n = 2
            while (state.profiles.containsValue(rid)) rid = "$base-${n++}"
            state.profiles[acc.id] = rid
            if (!first) state.readAll = true
        }
        val items = local.snapshot(state) ?: return false
        // This device's data turned out to be missing: start over from the account's copy.
        if (!first && state.cursor == null) return true

        val time = now()
        val here = HashSet<String>()
        var index = 0
        for (item in items) {
            if (item.id in here || item.id.length > 300) continue
            here.add(item.id)
            val json = item.data.toString()
            if (json.length > 15_000) continue
            val hash = hash(json)
            val row = state.rows[item.id]
            if (row != null) {
                if (row.hash == hash) continue
                row.hash = hash
                row.at = maxOf(time, row.at + 1)
            } else {
                // One ms apart, so lists ordered by time keep the order they have here.
                var at = if (first && item.firstAt > 0) minOf(item.firstAt, time) else time - index++
                state.gone.remove(item.id)?.let { at = maxOf(at, it + 1) }
                state.rows[item.id] = SyncRow(hash, at)
            }
            state.dirty.add(item.id)
        }
        for (id in state.rows.keys.filter { it !in here && owned(it) }) {
            state.gone[id] = maxOf(time, state.rows.getValue(id).at + 1)
            state.rows.remove(id)
            state.dirty.remove(id)
        }
        // Playlists removed here: their rows are marked as deleted above, so the link can go.
        val ids = accounts.mapTo(HashSet()) { it.id }
        state.profiles.keys.retainAll(ids)
        save()
        return true
    }

    /** Reads what's new in the account, then sends what's new here. False when local data couldn't be read. */
    suspend fun sync(): Boolean {
        // Changes made here get their time now, not after a slow download.
        if (state.cursor != null && !scan(first = false)) return false
        // (The scan may have found this device's data missing and started over.)
        val first = state.cursor == null

        var read = read(first || state.readAll)
        if (!first && !state.readAll && read.first.values.any(::isNewProfile)) read = read(true)
        val (rows, cursor) = read

        // No waiting from here until the changes are in, so nothing can change in between.
        state.readAll = false
        match(rows.values)
        if (!scan(first)) return false
        if (!first && state.cursor == null) return sync()
        val moved = followMerged(rows)
        accept(rows.values)
        if (!first && state.cursor == null) return sync()
        val merged = mergeSame() || moved
        state.cursor = cursor ?: CloudTime.format(now() - 60_000)
        save()

        while (hasChanges) {
            val batch = changes().take(PUSH_SIZE)
            if (batch.isEmpty()) break
            sent(batch, server.push(batch))
            save()
        }
        // Things from the other copy may have been deleted in this one long ago: the account knows.
        if (merged) {
            state.readAll = true
            return sync()
        }
        return true
    }

    /** The rows changed since last time, or all of them, and the server time they go up to. */
    private suspend fun read(all: Boolean): Pair<Map<String, CloudRow>, String?> {
        if (all) seen.clear()
        val rows = LinkedHashMap<String, CloudRow>()
        var cursor = state.cursor
        var since = if (all) null else cursor?.let { CloudTime.format(CloudTime.parse(it) - 10_000) }
        while (true) {
            val page = server.pull(since, PAGE_SIZE)
            page.forEach { rows[it.id] = it }
            page.lastOrNull()?.let { cursor = it.serverAt }
            if (page.size < PAGE_SIZE) return rows to cursor
            since = cursor
        }
    }

    /** A playlist this device doesn't have. */
    private fun isNewProfile(r: CloudRow) =
        !r.deleted && r.id.startsWith("profile:") && !state.profiles.containsValue(r.id.removePrefix("profile:"))

    /** Everything waiting to be sent. */
    fun changes(): List<CloudChange> {
        val list = state.gone.mapTo(ArrayList()) { CloudChange(it.key, null, true, it.value) }
        if (state.dirty.isNotEmpty()) {
            local.snapshot(state)?.forEach { item ->
                val row = state.rows[item.id]
                if (item.id in state.dirty && row != null) list.add(CloudChange(item.id, item.data, false, row.at))
            }
        }
        // Playlists first: the other devices need them for the rest.
        return list.sortedBy { if (it.id.startsWith("profile:")) 0 else 1 }
    }

    private fun sent(batch: List<CloudChange>, taken: List<CloudRow>) {
        taken.forEach { seen[it.id] = it.serverAt }
        for (c in batch) {
            // Changed again while it was being sent: it stays on the list.
            if (c.deleted) {
                if (state.gone[c.id] == c.changedAt) state.gone.remove(c.id)
            } else {
                val row = state.rows[c.id]
                if (row == null || row.at == c.changedAt) state.dirty.remove(c.id)
            }
        }
        // The server corrects times from a clock that runs ahead: keep the same time as the other devices.
        for (r in taken) if (r.id !in state.dirty && r.changedAt > 0) state.rows[r.id]?.at = r.changedAt
    }

    /** The same IPTV login on both sides is one playlist. */
    private fun match(rows: Collection<CloudRow>) {
        val accounts = local.accounts(state) ?: return
        for (r in rows) {
            val data = r.data ?: continue
            if (!isNewProfile(r)) continue
            val same = accounts.firstOrNull {
                !state.profiles.containsKey(it.id) && it.username == data.optString("username") && place(it.server) == place(data.optString("server"))
            } ?: continue
            state.profiles[same.id] = r.id.removePrefix("profile:")
        }
    }

    /**
     * The same IPTV login can be in the account twice, e.g. typed as "host" on one device and "host:80" on another.
     * Those are one playlist: everything goes to the one with the lowest id, which every device picks.
     */
    private fun mergeSame(): Boolean {
        var merged = false
        while (true) {
            val accounts = local.accounts(state)?.filter { state.profiles.containsKey(it.id) } ?: return merged
            val same = accounts.groupBy(::loginOf).values.firstOrNull { it.size > 1 }?.sortedBy { state.profiles.getValue(it.id) } ?: return merged
            merge(same[0], same[1])
            merged = true
        }
    }

    /**
     * Another device merged two copies, so one of them is deleted in the account. What was only here yet
     * goes along instead of being deleted with it.
     */
    private fun followMerged(rows: Map<String, CloudRow>): Boolean {
        var moved = false
        val accounts = local.accounts(state) ?: return false
        for (other in accounts) {
            val rid = state.profiles[other.id] ?: continue
            if (rows["profile:$rid"]?.deleted != true) continue
            fun live(id: String?) = id != null && id != rid && rows["profile:$id"]?.deleted != true
            val here = accounts.firstOrNull { it.id != other.id && live(state.profiles[it.id]) && loginOf(it) == loginOf(other) }
            val there = rows.values.firstOrNull {
                isNewProfile(it) && it.data != null && loginOf(it.data.optString("server"), it.data.optString("username"), it.data.optString("password")) == loginOf(other)
            }
            if (here != null) {
                merge(here, other)
            } else if (there != null) {
                rename(rid, there.id.removePrefix("profile:"))
                state.profiles[other.id] = there.id.removePrefix("profile:")
            } else {
                continue
            }
            moved = true
        }
        return moved
    }

    /** Puts everything of [other] into [into], the newest of each, and removes [other]. Call right after a scan. */
    private fun merge(into: Account, other: Account) {
        val rid = state.profiles.getValue(into.id)
        val otherRid = state.profiles.getValue(other.id)
        // The open one stays open: what's playing or being browsed goes on undisturbed.
        val stays = if (local.openAccount() == other.id) other else into
        val goes = if (stays === into) other else into
        val others = state.rows.keys.filter { profileOf(it) == otherRid && !it.startsWith("profile:") }.mapTo(HashSet()) { moved(it, rid) }
        val news = rename(otherRid, rid)
        val ids = state.rows.keys.filterTo(HashSet()) { profileOf(it) == rid && !it.startsWith("profile:") }
        // What [stays] has to get from [goes], and what it has that was deleted in the other copy since.
        val take = if (stays === into) news else ids - news
        val drop = if (stays === into) emptySet() else others - ids
        state.profiles.remove(goes.id)
        state.profiles[stays.id] = rid
        local.merge(into.copy(id = stays.id), goes, rid, take, drop, state)
        save()
    }

    /** Moves the rows of playlist [from] to [to], where they're newer. Returns the new ids of those. */
    private fun rename(from: String, to: String): Set<String> {
        val time = now()
        val news = HashSet<String>()
        for (id in state.rows.keys.filter { profileOf(it) == from }) {
            val row = state.rows.remove(id) ?: continue
            state.dirty.remove(id)
            state.gone[id] = maxOf(time, row.at + 1)
            if (id.startsWith("profile:")) continue
            val target = moved(id, to)
            if (row.at <= (state.rows[target]?.at ?: state.gone[target] ?: -1L)) continue
            state.gone.remove(target)
            state.rows[target] = row
            state.dirty.add(target)
            news.add(target)
        }
        return news
    }

    private fun moved(id: String, rid: String) = id.split(':', limit = 3).let { "${it[0]}:$rid:${it.getOrElse(2) { "" }}" }

    private fun accept(rows: Collection<CloudRow>) {
        val accepted = ArrayList<CloudRow>()
        for (r in rows) {
            if (seen[r.id] == r.serverAt) continue
            seen[r.id] = r.serverAt
            val mine = state.gone[r.id] ?: state.rows[r.id]?.at ?: -1L
            if (r.changedAt < mine) continue
            state.gone.remove(r.id)
            // Deleted there and not here anyway.
            if (r.deleted && !state.rows.containsKey(r.id)) continue
            state.dirty.remove(r.id)
            if (r.deleted) state.rows.remove(r.id) else state.rows[r.id] = SyncRow("", r.changedAt)
            accepted.add(r)
        }
        if (accepted.isEmpty()) return
        local.apply(accepted, state)

        // Remember each row as this device now has it. One it has no use for (an unknown setting, a playlist
        // that's gone) is forgotten; one that fell off a full list counts as deleted at the next scan.
        val here = local.snapshot(state)?.associateBy { it.id } ?: return
        for (r in accepted) {
            if (r.deleted) continue
            val row = state.rows[r.id] ?: continue
            val item = here[r.id]
            if (item != null) row.hash = hash(item.data.toString()) else if (!owned(r.id)) state.rows.remove(r.id)
        }
        scan(first = false)
    }

    companion object {
        private const val PAGE_SIZE = 1000
        private const val PUSH_SIZE = 200

        private fun sha256(text: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            // Lowercase hex, as "%02x" gave. Not String.format per byte: a sync hashes every row on the main
            // thread, and with thousands of rows that formatting alone froze the TV for seconds (ANR).
            val out = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                out[i * 2] = HEX[v ushr 4]
                out[i * 2 + 1] = HEX[v and 0x0F]
            }
            return String(out)
        }

        private val HEX = "0123456789abcdef".toCharArray()

        /**
         * Goes up when the app learns a new kind of row. Rows an older version had no use for are gone from its
         * notes, so after an update everything is read once more. 2: "hide:" and "setting:homeHidden". 3: "setting:autoTrailers".
         */
        private const val FORMAT = 3

        private fun hash(json: String) = sha256(json).take(20)

        /** A playlist's id in the account, the same on every device. */
        fun profileId(server: String, username: String): String = sha256(server.lowercase(Locale.ROOT) + "\n" + username).take(24)

        /** Where a playlist comes from, however it was typed: "http://Host:80/" and "host" are the same place. */
        fun place(server: String): String {
            val s = server.trim().lowercase(Locale.ROOT).trimEnd('/')
            val rest = s.substringAfter("://")
            val host = rest.substringBefore('/')
            return host.removeSuffix(if (s.startsWith("https://")) ":443" else ":80") + rest.substring(host.length)
        }

        fun loginOf(server: String, username: String, password: String) = place(server) + "\n" + username + "\n" + password

        fun loginOf(a: Account) = loginOf(a.server, a.username, a.password)

        /** The playlist part of a row id ("fav:RID:…"), or null for rows that aren't about a playlist. */
        fun profileOf(id: String): String? {
            val parts = id.split(':', limit = 3)
            return if (parts.size >= 2 && (parts[0] == "profile" || parts[0] == "fav" || parts[0] == "hist" || parts[0] == "hide")) parts[1] else null
        }

        /** Forgets a playlist that was removed from the account on another device. */
        fun dropProfile(state: SyncState, rid: String) {
            state.profiles.values.removeAll { it == rid }
            state.rows.keys.removeAll { profileOf(it) == rid }
            state.dirty.removeAll { profileOf(it) == rid }
            state.gone.keys.removeAll { profileOf(it) == rid }
        }

        /** Starts over from the account's copy (this device's own data was lost). */
        fun reset(state: SyncState) {
            state.rows.clear()
            state.dirty.clear()
            state.gone.clear()
            state.cursor = null
        }
    }
}

/** The server's times: "2026-12-13T10:00:00.123456+00:00" (always UTC). */
object CloudTime {
    private fun formatter() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    fun parse(text: String): Long {
        val seconds = formatter().parse(text.take(19))?.time ?: 0L
        if (text.getOrNull(19) != '.') return seconds
        return seconds + text.substring(20).takeWhile { it in '0'..'9' }.padEnd(3, '0').take(3).toLong()
    }

    fun format(ms: Long): String =
        formatter().format(Date(Math.floorDiv(ms, 1000L) * 1000)) + "." + Math.floorMod(ms, 1000L).toString().padStart(3, '0') + "Z"
}
