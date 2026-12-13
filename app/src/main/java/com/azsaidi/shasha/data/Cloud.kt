package com.azsaidi.shasha.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.azsaidi.shasha.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.IOException

enum class CloudStatus { SIGNED_OUT, OK, SYNCING, OFFLINE, ENDED }

/**
 * The optional Shasha account: playlists, favourites, watch history, searches and settings on every device.
 * Used from the main thread only. The app works the same without one.
 */
object Cloud {
    private const val EVERY = 60_000L
    private const val AFTER_CHANGE = 4_000L

    /** Watching saves its place every few seconds: send it at most this often. */
    private const val BETWEEN = 30_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var prefs: SharedPreferences
    private val local = AppSyncLocal()
    private val api = CloudApi { fresh ->
        scope.launch {
            data?.let {
                it.login = fresh
                save()
            }
        }
    }

    /** What's kept about the account between runs. */
    private class Data(var login: CloudLogin, val sync: SyncState, var lastSync: Long, var ended: Boolean) {
        fun toJson(): JSONObject = JSONObject()
            .put("login", login.toJson()).put("sync", sync.toJson()).put("lastSync", lastSync).put("ended", ended)
    }

    private var data: Data? = null
    private var engine: SyncEngine? = null
    private var running: Deferred<Unit>? = null
    private var soon: Job? = null
    private var poll: Job? = null
    private var lastTry = 0L
    private var lastSent = 0L

    var status by mutableStateOf(CloudStatus.SIGNED_OUT)
        private set
    var email by mutableStateOf<String?>(null)
        private set

    /** When everything was last the same here and in the account (Unix ms, 0 = never). */
    var lastSync by mutableLongStateOf(0L)
        private set

    /** Bumped when playlists came, changed or went because of the account. */
    var playlistsVersion by mutableIntStateOf(0)
        private set

    // SharedPreferences only holds its listeners weakly.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null && AppSyncLocal.SYNCED_KEYS.any { key.startsWith(it) }) localChange()
    }

    fun init(context: Context) {
        prefs = context.getSharedPreferences("cloud", Context.MODE_PRIVATE)
        Store.listen(listener)
        val saved = prefs.getString("data", null) ?: return
        runCatching {
            val o = JSONObject(saved)
            Data(CloudLogin.fromJson(o.getJSONObject("login")), SyncState.fromJson(o.getJSONObject("sync")), o.optLong("lastSync"), o.optBoolean("ended"))
        }.getOrNull()?.let(::use)
    }

    private fun use(d: Data) {
        data = d
        api.login = d.login
        engine = SyncEngine(d.sync, local, api, { api.now }, ::save)
        email = d.login.email
        lastSync = d.lastSync
        status = if (d.ended) CloudStatus.ENDED else CloudStatus.OK
    }

    private fun save() {
        val d = data ?: return
        prefs.edit().putString("data", d.toJson().toString()).apply()
    }

    internal fun playlistsChanged() {
        playlistsVersion++
    }

    private fun localChange() {
        val engine = engine ?: return
        if (local.applying || soon?.isActive == true) return
        val wait = maxOf(AFTER_CHANGE, lastSent + BETWEEN - System.currentTimeMillis())
        soon = scope.launch {
            // The change gets its time now, even if it can only be sent later.
            engine.scan()
            delay(wait)
            soon = null
            lastSent = System.currentTimeMillis()
            syncQuietly()
        }
    }

    /** The app is on screen: catch up with the other devices, and keep doing so. */
    fun appShown() {
        poll?.cancel()
        poll = scope.launch {
            while (true) {
                if (System.currentTimeMillis() - lastTry > 15_000) syncQuietly()
                delay(EVERY)
            }
        }
    }

    /** The app was left: send what was just watched. */
    fun appHidden() {
        poll?.cancel()
        poll = null
        soon?.cancel()
        soon = null
        scope.launch { syncQuietly() }
    }

    /** Syncs in the background; problems only show in Settings. */
    private suspend fun syncQuietly() {
        try {
            syncNow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i("Shasha", "sync: ${e.message}")
        }
    }

    /** Syncs now. Callers at the same time share one run. */
    suspend fun syncNow() {
        val engine = engine ?: return
        val d = data ?: return
        if (d.ended) return
        val current = running?.takeIf { it.isActive } ?: scope.async { run(engine, d) }.also { running = it }
        current.await()
    }

    private suspend fun run(engine: SyncEngine, d: Data) {
        lastTry = System.currentTimeMillis()
        status = CloudStatus.SYNCING
        try {
            val done = engine.sync()
            if (data !== d) return
            if (done) d.lastSync = System.currentTimeMillis()
            lastSync = d.lastSync
            save()
            status = if (done) CloudStatus.OK else CloudStatus.OFFLINE
        } catch (e: Exception) {
            if (data !== d) return
            d.ended = (e as? CloudException)?.code == "session_ended"
            save()
            status = if (d.ended) CloudStatus.ENDED else CloudStatus.OFFLINE
            throw e
        }
    }

    // ---------------------------------------------------------------- signing in and out

    /** Signs in and brings this device's data and the account together. */
    suspend fun signIn(email: String, password: String) = begin(api.signIn(email, password))

    /** Creates an account and puts this device's data in it. False when the email must be confirmed first. */
    suspend fun signUp(email: String, password: String): Boolean {
        begin(api.signUp(email, password) ?: return false)
        return true
    }

    suspend fun sendResetCode(email: String) = api.sendResetCode(email)

    suspend fun resetPassword(email: String, code: String, password: String) = begin(api.resetPassword(email, code, password))

    private suspend fun begin(login: CloudLogin) {
        // The same person again (the sign-in had ended): carry on, with the changes made meanwhile.
        val d = data?.takeIf { it.login.userId == login.userId } ?: Data(login, SyncState(), 0L, false)
        d.login = login
        d.ended = false
        running = null
        use(d)
        save()
        syncQuietly()
    }

    /** Signs out. What's on this device stays unless [removeData]. */
    suspend fun signOut(removeData: Boolean) {
        withTimeoutOrNull(10_000) { syncQuietly() }
        runCatching { api.signOut() }
        forget(removeData)
    }

    /** Deletes the account on the server. What's on this device stays. */
    suspend fun deleteAccount() {
        api.deleteAccount()
        forget(false)
    }

    private fun forget(removeData: Boolean) {
        soon?.cancel()
        soon = null
        data = null
        engine = null
        running = null
        api.login = null
        prefs.edit().clear().apply()
        email = null
        lastSync = 0L
        status = CloudStatus.SIGNED_OUT
        if (removeData) {
            Store.accounts().forEach { Store.removeAccount(it.id) }
            Session.clearSearches()
            Session.close()
            playlistsChanged()
        }
    }

    /** Plain-language message for an account error. */
    fun friendly(context: Context, e: Throwable): String = when {
        e is IOException -> context.getString(R.string.cloud_err_network)
        e !is CloudException -> context.getString(R.string.err_generic)
        else -> when (e.code) {
            "invalid_credentials", "invalid_grant" -> context.getString(R.string.cloud_err_credentials)
            "user_already_exists", "email_exists" -> context.getString(R.string.cloud_err_exists)
            "weak_password" -> context.getString(R.string.cloud_err_weak)
            "email_address_invalid", "validation_failed" -> context.getString(R.string.cloud_err_email)
            "email_not_confirmed" -> context.getString(R.string.cloud_err_confirm)
            "otp_expired" -> context.getString(R.string.cloud_err_code)
            "session_ended" -> context.getString(R.string.cloud_ended)
            "email_address_not_authorized" -> context.getString(R.string.cloud_err_no_mail)
            else -> if (e.status == 429) context.getString(R.string.cloud_err_busy) else context.getString(R.string.cloud_err_server, e.status.toString())
        }
    }
}
