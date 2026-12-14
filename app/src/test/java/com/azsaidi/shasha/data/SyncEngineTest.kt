package com.azsaidi.shasha.data

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.random.Random

/** Simulated devices syncing through a server with the rules of supabase/schema.sql. */
class SyncEngineTest {
    private var clock = 1_800_000_000_000L

    private inner class Server {
        val rows = LinkedHashMap<String, CloudRow>()
        private var micros = 0L
        var pushed = 0

        private fun stamp(): String {
            micros = maxOf(micros + 1, clock * 1000)
            return CloudTime.format(micros / 1000).dropLast(1) + (micros % 1000).toString().padStart(3, '0') + "+00:00"
        }

        private fun us(text: String) =
            CloudTime.parse(text) * 1000 + (text.substringAfter('.').takeWhile { it.isDigit() }.padEnd(6, '0').substring(3, 6)).toLong()

        fun pull(since: String?, limit: Int): List<CloudRow> {
            val from = since?.let(::us) ?: 0
            return rows.values.filter { us(it.serverAt) >= from }.sortedBy { us(it.serverAt) }.take(limit)
                .map { CloudRow(it.id, it.data?.let { d -> JSONObject(d.toString()) }, it.deleted, it.changedAt, it.serverAt) }
        }

        fun push(changes: List<CloudChange>): List<CloudRow> = changes.mapNotNull { c ->
            pushed++
            val at = minOf(c.changedAt, clock)
            if (at < (rows[c.id]?.changedAt ?: 0)) return@mapNotNull null
            CloudRow(c.id, c.data?.let { JSONObject(it.toString()) }, c.deleted, at, stamp()).also { rows[c.id] = it }
        }
    }

    private inner class Device(val server: Server, val skew: Long = 0) : SyncLocal, SyncServer {
        var online = true
        var unreadable = false

        /** An older app has no use for the "unknown" setting. */
        var updated = false
        var accounts = ArrayList<Account>()
        val history = HashMap<String, MutableMap<String, JSONObject>>()
        val favourites = HashMap<String, MutableList<String>>()
        var searches: List<String> = emptyList()
        val settings = sortedMapOf<String, String>()
        var state = SyncState()
        var engine = make()

        private fun make() = SyncEngine(state, this, this, { clock + skew }, {})

        fun restart() {
            state = SyncState.fromJson(JSONObject(state.toJson().toString()))
            engine = make()
        }

        fun add(server: String, password: String = "p"): Account {
            val a = Account(UUID.randomUUID().toString(), "tv", server, "u", password)
            accounts.add(a)
            history[a.id] = LinkedHashMap()
            favourites[a.id] = ArrayList()
            return a
        }

        fun remove(a: Account) {
            accounts.remove(a)
            history.remove(a.id)
            favourites.remove(a.id)
        }

        fun watch(a: Account, key: String, pos: Int) {
            history.getValue(a.id)[key] = JSONObject().put("title", key).put("pos", pos).put("at", clock)
        }

        override fun accounts(state: SyncState) = if (unreadable) null else accounts.toList()

        override fun snapshot(state: SyncState): List<SyncItem>? {
            if (unreadable) return null
            val out = ArrayList<SyncItem>()
            for (a in accounts) {
                val rid = state.profiles[a.id] ?: continue
                out.add(SyncItem("profile:$rid", JSONObject().put("server", a.server).put("username", a.username).put("password", a.password), 1))
                val entries = history[a.id]
                if (entries == null) {
                    if (state.rows.keys.any { it.startsWith("hist:$rid:") }) SyncEngine.reset(state)
                    continue
                }
                favourites.getValue(a.id).forEach { out.add(SyncItem("fav:$rid:$it", JSONObject().put("name", it), 0)) }
                entries.forEach { (k, d) -> out.add(SyncItem("hist:$rid:$k", d, d.getLong("at"))) }
            }
            searches.forEach { out.add(SyncItem("search:$it", JSONObject().put("text", it), 0)) }
            settings.forEach { (k, v) -> out.add(SyncItem("setting:$k", JSONObject().put("value", v), 1)) }
            return out
        }

        override fun apply(rows: List<CloudRow>, state: SyncState) {
            for (r in rows.filter { it.id.startsWith("profile:") }) {
                val rid = r.id.removePrefix("profile:")
                val id = state.profiles.entries.firstOrNull { it.value == rid }?.key
                if (r.deleted) {
                    SyncEngine.dropProfile(state, rid)
                    accounts.firstOrNull { it.id == id }?.let(::remove)
                    continue
                }
                val old = accounts.firstOrNull { it.id == id } ?: add("").also { state.profiles[it.id] = rid }
                accounts[accounts.indexOf(old)] =
                    old.copy(server = r.data!!.getString("server"), username = r.data!!.getString("username"), password = r.data!!.getString("password"))
            }
            for ((id, rid) in state.profiles) {
                val h = history.getOrPut(id) { LinkedHashMap() }
                val f = favourites.getOrPut(id) { ArrayList() }
                for (r in rows) {
                    if (r.id.startsWith("hist:$rid:")) r.id.removePrefix("hist:$rid:").let { if (r.deleted) h.remove(it) else h[it] = r.data!! }
                    if (r.id.startsWith("fav:$rid:")) {
                        val key = r.id.removePrefix("fav:$rid:")
                        f.remove(key)
                        if (!r.deleted) f.add(key)
                    }
                }
                f.sortByDescending { state.rows["fav:$rid:$it"]?.at ?: 0 }
            }
            val found = rows.filter { it.id.startsWith("search:") }.associateBy { it.id.removePrefix("search:") }
            searches = (searches.filter { it !in found } + found.filter { !it.value.deleted }.keys)
                .sortedByDescending { state.rows["search:$it"]?.at ?: 0 }.take(10)
            rows.filter { it.id.startsWith("setting:") && (updated || "unknown" !in it.id) }.forEach { settings[it.id.removePrefix("setting:")] = it.data!!.getString("value") }
        }

        var open: String? = null

        override fun openAccount() = open

        override fun merge(keep: Account, other: Account, rid: String, take: Set<String>, drop: Set<String>, state: SyncState) {
            val h = history.getValue(keep.id)
            val f = favourites.getValue(keep.id)
            (take + drop).forEach {
                h.remove(it.removePrefix("hist:$rid:"))
                f.remove(it.removePrefix("fav:$rid:"))
            }
            history.getValue(other.id).forEach { (k, d) -> if ("hist:$rid:$k" in take) h[k] = d }
            favourites.getValue(other.id).forEach { if ("fav:$rid:$it" in take) f.add(it) }
            f.sortByDescending { state.rows["fav:$rid:$it"]?.at ?: 0 }
            accounts[accounts.indexOfFirst { it.id == keep.id }] = keep
            remove(other)
        }

        override suspend fun pull(since: String?, limit: Int): List<CloudRow> {
            check(online) { "offline" }
            return server.pull(since, limit)
        }

        override suspend fun push(changes: List<CloudChange>): List<CloudRow> {
            check(online) { "offline" }
            return server.push(changes)
        }

        fun sync() = runBlocking {
            clock += 1000
            engine.sync()
            clock += 1000
        }

        fun change() {
            clock += 1000
            engine.scan()
        }

        /** Everything on the device; [order] = false ignores the order of lists. */
        fun dump(order: Boolean = true): String {
            fun list(l: List<String>) = (if (order) l else l.sorted()).joinToString(",")
            return accounts.sortedBy { it.server }.joinToString("\n") { a ->
                "${a.server}|${a.password}\nF ${list(favourites.getValue(a.id))}\nH " +
                    history.getValue(a.id).toSortedMap().map { "${it.key}@${it.value.get("pos")}" }.joinToString(",")
            } + "\nS ${list(searches)}\nT $settings"
        }
    }

    @Test
    fun `a new device gets everything and changes go both ways`() {
        val server = Server()
        val a = Device(server)
        val b = Device(server)
        val pa = a.add("http://x")
        a.favourites.getValue(pa.id).addAll(listOf("MOVIE:3", "LIVE:1", "SERIES:9"))
        repeat(1500) { a.watch(pa, "EPISODE:$it", it); clock += 10 }
        a.searches = listOf("b", "a")
        a.sync()
        b.sync()
        assertEquals(a.dump(), b.dump())

        val sent = server.pushed
        repeat(3) { a.sync(); b.sync() }
        a.restart(); b.restart(); a.sync(); b.sync()
        assertEquals("nothing is sent when nothing changed", sent, server.pushed)

        val pb = b.accounts[0]
        b.watch(pb, "EPISODE:7", 777); b.change(); b.sync(); a.sync()
        assertEquals(a.dump(), b.dump())
        assertEquals(sent + 1, server.pushed)

        b.history.getValue(pb.id).clear(); b.change(); b.sync(); a.sync()
        assertTrue(a.history.getValue(pa.id).isEmpty())

        a.remove(pa); a.change(); a.sync(); b.sync()
        assertTrue(b.accounts.isEmpty())
    }

    @Test
    fun `unreadable or lost data deletes nothing`() {
        val server = Server()
        val a = Device(server)
        val p = a.add("http://x")
        repeat(20) { a.watch(p, "MOVIE:$it", it); clock += 10 }
        a.sync()
        val before = a.dump()
        a.unreadable = true; a.change(); a.sync(); a.unreadable = false
        a.sync()
        assertTrue(server.rows.values.none { it.deleted })
        a.history.remove(p.id); a.favourites.remove(p.id); a.restart(); a.change(); a.sync()
        assertTrue(server.rows.values.none { it.deleted })
        assertEquals(before, a.dump())
    }

    @Test
    fun `the same login on two devices is one playlist`() {
        val server = Server()
        val a = Device(server)
        val b = Device(server)
        a.add("http://x", "new"); a.sync()
        b.watch(b.add("http://x/", "old"), "MOVIE:1", 5); b.sync(); a.sync()
        assertEquals(1, b.accounts.size)
        assertEquals("new", b.accounts[0].password)
        assertEquals(5, a.history.getValue(a.accounts[0].id).getValue("MOVIE:1").getInt("pos"))
    }

    @Test
    fun `the same login typed in two ways becomes one playlist with everything in it`() {
        for (openOnTv in listOf("http://x", "http://x:80")) {
            val server = Server()
            val phone = Device(server)
            val tv = Device(server)
            val old = Device(server)
            // As the apps before this left it: the account has both, each device uses one of them.
            val p80 = phone.add("http://x:80"); phone.add("http://x/", "other")
            phone.sync(); tv.sync(); old.sync()
            fun Device.of(s: String) = accounts.first { it.server.trimEnd('/') == s }
            tv.open = tv.of(openOnTv).id
            tv.watch(tv.of("http://x"), "EPISODE:5", 1776); tv.favourites.getValue(tv.of("http://x").id).add("LIVE:1")
            tv.watch(tv.of("http://x"), "EPISODE:4", 462); tv.change(); tv.sync()
            phone.watch(p80, "EPISODE:5", 3000); phone.watch(p80, "EPISODE:6", 0); phone.change(); phone.sync()
            old.online = false
            old.watch(old.of("http://x"), "MOVIE:9", 9); old.change()
            assertEquals("different passwords stay apart", 2, phone.accounts.size)

            listOf(phone, tv, old).forEach { d -> d.accounts.replaceAll { it.copy(password = "p") }; d.change() }
            phone.sync()
            assertEquals(1, phone.accounts.size)
            tv.sync(); phone.sync()
            assertEquals("the open one stays open", tv.open, tv.accounts.single().id)
            assertEquals(phone.dump(), tv.dump())
            val h = tv.history.getValue(tv.open!!)
            assertEquals(listOf(462, 3000, 0), listOf("EPISODE:4", "EPISODE:5", "EPISODE:6").map { h.getValue(it).getInt("pos") })
            assertEquals(listOf("LIVE:1"), phone.favourites.getValue(phone.accounts.single().id))

            // One that was offline brings what it had.
            old.online = true; old.sync(); phone.sync(); tv.sync()
            assertEquals(9, phone.history.getValue(phone.accounts.single().id).getValue("MOVIE:9").getInt("pos"))
            assertEquals(phone.dump(), old.dump()); assertEquals(phone.dump(), tv.dump())
            val sent = server.pushed
            listOf(phone, tv, old, phone).forEach { it.restart(); it.sync() }
            assertEquals("and then it's quiet", sent, server.pushed)
            assertEquals(1, server.rows.values.count { it.id.startsWith("profile:") && !it.deleted })
        }
    }

    @Test
    fun `rows an older app didn't know arrive once it's updated`() {
        val server = Server()
        val a = Device(server).apply { updated = true }
        val b = Device(server)
        a.add("http://x"); a.sync(); b.sync()
        a.settings["unknown"] = "1"; a.change(); a.sync(); b.sync()
        assertTrue(b.settings.isEmpty())
        b.updated = true; b.state.format = 0; b.restart(); b.change(); b.sync(); a.sync()
        assertEquals("1", b.settings["unknown"])
        assertEquals("1", a.settings["unknown"])
    }

    @Test
    fun `random changes on three devices end up the same`() {
        repeat(1000) { seed ->
            val rnd = Random(seed)
            val server = Server()
            val devices = List(3) { Device(server, rnd.nextLong(-3000, 3000)) }
            repeat(80) {
                val x = devices[rnd.nextInt(3)]
                clock += rnd.nextLong(1, 5000)
                val acc = x.accounts.randomOrNull(rnd)
                when (rnd.nextInt(12)) {
                    0 -> "http://s${rnd.nextInt(3)}${listOf("", ":80", "/").random(rnd)}".let { s -> if (x.accounts.none { it.server == s }) x.open = x.add(s).id }
                    1 -> if (acc != null && rnd.nextInt(4) == 0) x.remove(acc)
                    2, 3, 4 -> if (acc != null) x.watch(acc, "MOVIE:${rnd.nextInt(6)}", rnd.nextInt(1000))
                    5 -> if (acc != null) x.history.getValue(acc.id).remove("MOVIE:${rnd.nextInt(6)}")
                    6 -> if (acc != null) "LIVE:${rnd.nextInt(5)}".let { f -> x.favourites.getValue(acc.id).let { if (!it.remove(f)) it.add(0, f) } }
                    7 -> "q${rnd.nextInt(14)}".let { q -> x.searches = (listOf(q) + (x.searches - q)).take(10) }
                    8 -> x.online = !x.online
                    9 -> x.restart()
                    10 -> x.settings["k${rnd.nextInt(2)}"] = rnd.nextInt(9).toString()
                    else -> runCatching { x.sync() }
                }
                x.engine.scan()
            }
            devices.forEach { it.online = true }
            repeat(4) { devices.forEach { it.sync() } }
            assertEquals("seed $seed", devices[0].dump(false), devices[1].dump(false))
            assertEquals("seed $seed", devices[1].dump(false), devices[2].dump(false))
            assertEquals("seed $seed", devices[0].accounts.size, devices[0].accounts.distinctBy(SyncEngine::loginOf).size)
        }
    }

    @Test
    fun `ids and times match the other apps`() {
        // The same values are checked in the iPhone test.
        assertEquals(PROFILE_ID, SyncEngine.profileId("HTTP://Example.com:8080", "Joe"))
        assertEquals("example.com", SyncEngine.place(" HTTP://Example.com:80/ "))
        assertEquals("example.com/a", SyncEngine.place("https://example.com:443/a"))
        assertEquals("example.com:8080", SyncEngine.place("http://example.com:8080"))
        assertEquals("example.com:443", SyncEngine.place("http://example.com:443"))
        assertEquals(1_800_000_000_123L, CloudTime.parse("2027-01-15T08:00:00.123456+00:00"))
        assertEquals(1_800_000_000_100L, CloudTime.parse("2027-01-15T08:00:00.1+00:00"))
        assertEquals(1_800_000_000_000L, CloudTime.parse("2027-01-15T08:00:00+00:00"))
        assertEquals("2027-01-15T08:00:00.005Z", CloudTime.format(1_800_000_000_005L))
    }

    private companion object {
        const val PROFILE_ID = "555782909cce667da825fcff"
    }
}
