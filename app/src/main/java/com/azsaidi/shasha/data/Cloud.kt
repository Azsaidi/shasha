package com.azsaidi.shasha.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.azsaidi.shasha.R
import com.azsaidi.shasha.ui.isTelevision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.IOException

enum class CloudStatus { SIGNED_OUT, OK, SYNCING, OFFLINE, ENDED }

/**
 * The optional Shasha account: playlists, favourites, watch history, searches and settings on every device.
 * Used from the main thread only. The app works the same without one.
 */
object Cloud {
    /** How often to look for changes: with the live connection only to be sure, without it in its place. */
    private const val WHEN_LIVE = 60_000L
    private const val WHEN_NOT = 15_000L
    private const val AFTER_CHANGE = 300L

    /** While watching, the place is sent this often. Pausing or leaving sends it at once. */
    private const val BETWEEN = 15_000L
    private const val NEVER = -100_000_000L
    private const val NOTE_EVERY = 30 * 60_000L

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
    private val live = CloudLive(api, scope, check = { scope.launch { checkDevice() } }) { catchUp() }
    private var notice: Job? = null
    private var soon: Job? = null
    private var soonDue = 0L
    private var poll: Job? = null
    private var catchingUp: Job? = null
    private var shown = false

    /** Another device changed something that hasn't been read yet, or may have. */
    private var behind = true
    private var lastTry = NEVER
    private var lastOk = NEVER
    private var lastSent = NEVER
    private var lastNoted = NEVER
    private lateinit var app: Context
    private val clock get() = SystemClock.elapsedRealtime()

    var status by mutableStateOf(CloudStatus.SIGNED_OUT)
        private set
    var email by mutableStateOf<String?>(null)
        private set

    /** When everything was last the same here and in the account (Unix ms, 0 = never). */
    var lastSync by mutableLongStateOf(0L)
        private set

    /** Everywhere the account is signed in, this device first; null until [loadDevices] got them. */
    var devices by mutableStateOf<List<CloudDevice>?>(null)
        private set

    /** Bumped when playlists came, changed or went because of the account. */
    var playlistsVersion by mutableIntStateOf(0)
        private set

    // SharedPreferences only holds its listeners weakly.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null && AppSyncLocal.SYNCED_KEYS.any { key.startsWith(it) }) localChange()
    }

    fun init(context: Context) {
        app = context.applicationContext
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
        behind = true
        live.stop()
        if (shown && !d.ended) live.start()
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
        if (local.applying || notice?.isActive == true) return
        notice = scope.launch {
            delay(AFTER_CHANGE)
            notice = null
            // The change gets its time now, even if it can only be sent later.
            if (engine !== this@Cloud.engine || !engine.scan() || !engine.hasChanges) return@launch
            val now = clock
            val due = if (engine.onlyWatching) maxOf(now, lastSent + BETWEEN) else now
            if (soon?.isActive == true && soonDue <= due) return@launch
            soon?.cancel()
            soonDue = due
            soon = scope.launch {
                delay(due - now)
                soon = null
                send(engine)
            }
        }
    }

    /** Sends what changed here without waiting: a video was paused or left, and may go on elsewhere. */
    fun sendNow() {
        val engine = engine ?: return
        notice?.cancel()
        notice = null
        soon?.cancel()
        soon = null
        scope.launch { send(engine) }
    }

    private suspend fun send(engine: SyncEngine) {
        if (engine !== this.engine || !engine.scan() || !engine.hasChanges) return
        // A sync that's under way may have passed the point of sending this.
        running?.takeIf { it.isActive }?.join()
        if (engine !== this.engine || !engine.hasChanges) return
        lastSent = clock
        syncQuietly()
    }

    /** Another device changed something, or may have: read it now. */
    private fun catchUp() {
        behind = true
        if (catchingUp?.isActive == true) return
        catchingUp = scope.launch {
            try {
                while (behind && data?.ended == false) {
                    // (One that's under way may have read before the change.)
                    running?.takeIf { it.isActive }?.join()
                    if (behind) syncNow()
                    if (status == CloudStatus.OFFLINE) break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i("Shasha", "catch up: ${e.message}")
            }
        }
    }

    /** Whether the newest stop positions are here, or can't be had right now. */
    fun fresh(): Boolean {
        if (engine == null || data?.ended != false) return true
        if (running?.isActive == true) return false
        return live.on && !behind || clock - lastOk < 5_000 || status == CloudStatus.OFFLINE && clock - lastTry < 30_000
    }

    /**
     * Waits until the newest stop position is here, before playing something. Usually it already is;
     * a slow or missing connection doesn't hold up the video for long.
     */
    suspend fun ready() {
        if (!fresh()) withTimeoutOrNull(1_500) { syncQuietly() }
    }

    /** The app is on screen: catch up with the other devices, and keep doing so. */
    fun appShown() {
        shown = true
        if (engine != null && data?.ended == false) live.start()
        poll?.cancel()
        poll = scope.launch {
            if (clock - lastNoted > NOTE_EVERY || data?.ended == true) launch { checkDevice() }
            if (clock - lastTry > 3_000) syncQuietly()
            while (true) {
                delay(WHEN_NOT)
                val every = if (live.on) WHEN_LIVE else WHEN_NOT
                if (clock - lastTry > every - 1_000) syncQuietly()
            }
        }
    }

    /** The app was left: send what was just watched. */
    fun appHidden() {
        shown = false
        live.stop()
        // Nothing is heard from here on.
        behind = true
        lastOk = NEVER
        poll?.cancel()
        poll = null
        sendNow()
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
        lastTry = clock
        behind = false
        status = CloudStatus.SYNCING
        try {
            val done = engine.sync()
            if (data !== d) return
            if (done) {
                lastOk = clock
                d.lastSync = System.currentTimeMillis()
            } else {
                behind = true
            }
            lastSync = d.lastSync
            save()
            status = if (done) CloudStatus.OK else CloudStatus.OFFLINE
        } catch (e: Exception) {
            if (data !== d) return
            behind = true
            if ((e as? CloudException)?.code == "session_ended") {
                ended(d)
            } else {
                // The server takes nothing from a device that was signed out.
                if ((e as? CloudException)?.status == 403) scope.launch { checkDevice() }
                save()
                status = CloudStatus.OFFLINE
            }
            throw e
        }
    }

    /** The sign-in stopped working: the password was changed, or this device was signed out from another one. */
    private fun ended(d: Data) {
        d.ended = true
        behind = true
        live.stop()
        save()
        status = CloudStatus.ENDED
        scope.launch { checkDevice() }
    }

    // ---------------------------------------------------------------- devices

    /** What its owner calls this device. */
    val deviceName: String
        get() = Settings.Global.getString(app.contentResolver, "device_name")?.ifBlank { null } ?: Build.MODEL

    /**
     * Puts this device in the account's list. If it was signed out from another one, the account's playlists
     * and history are removed from it, as if that was chosen here.
     */
    private suspend fun checkDevice() {
        val d = data ?: return
        try {
            if (!d.ended) {
                val kind = when {
                    app.isTelevision() -> "tv"
                    app.resources.configuration.smallestScreenWidthDp >= 600 -> "tablet"
                    else -> "phone"
                }
                val login = d.login
                val known = api.noteDevice(deviceName, kind, Updater.currentVersion)
                lastNoted = clock
                // (The password may have been changed here meanwhile: that was about the old sign-in.)
                if (known || data !== d || d.login !== login) return
                ended(d)
            } else if (api.signedOutElsewhere(d.login) && data === d && d.ended) {
                forget(true)
                Toast.makeText(app, app.getString(R.string.cloud_was_signed_out), Toast.LENGTH_LONG).show()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (data === d && !d.ended && (e as? CloudException)?.code == "session_ended") ended(d)
            Log.i("Shasha", "device: ${e.message}")
        }
    }

    /** Gets the list of devices; it stays as it was when that isn't possible. */
    suspend fun loadDevices() {
        val d = data ?: return
        try {
            checkDevice()
            if (data !== d || d.ended) return
            val list = api.devices()
            if (data === d) devices = list.ifEmpty { null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i("Shasha", "devices: ${e.message}")
        }
    }

    /** Signs out one of the other devices, or all of them (null). */
    suspend fun signOutDevice(id: String?) {
        api.signOutDevice(id)
        loadDevices()
    }

    // ---------------------------------------------------------------- signing in and out

    /** Signs in and brings this device's data and the account together. */
    suspend fun signIn(email: String, password: String) = begin(api.signIn(email, password))

    /** On a TV: a signed-in phone scanned its code and sent this. */
    suspend fun signInWithTicket(ticket: String) = withContext(NonCancellable) { begin(api.signInWithTicket(ticket)) }

    /** On a phone: signs that TV in to this account. */
    suspend fun signInTv(tv: TvSignIn.Tv) {
        TvSignIn.send(tv, api.tvTicket())
        loadDevices()
    }

    /** Creates an account and puts this device's data in it. False when the email must be confirmed first. */
    suspend fun signUp(email: String, password: String): Boolean {
        begin(api.signUp(email, password) ?: return false)
        return true
    }

    suspend fun sendResetCode(email: String) = api.sendResetCode(email)

    suspend fun resetPassword(email: String, code: String, password: String) =
        withContext(NonCancellable) { begin(api.resetPassword(email, code, password)) }

    /** This device stays signed in, the others have to sign in again. Goes on when the page is closed halfway. */
    suspend fun changePassword(current: String, password: String) = withContext(NonCancellable) {
        val login = api.changePassword(data?.login?.email ?: throw CloudException("signed_out", 401), current, password)
        // (A sync that's under way may still end with the old sign-in.)
        running?.takeIf { it.isActive }?.join()
        begin(login)
    }

    private suspend fun begin(login: CloudLogin) {
        // The same person again (the sign-in had ended): carry on, with the changes made meanwhile.
        val d = data?.takeIf { it.login.userId == login.userId } ?: Data(login, SyncState(), 0L, false)
        d.login = login
        d.ended = false
        running = null
        use(d)
        save()
        lastNoted = NEVER
        scope.launch { checkDevice() }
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
        live.stop()
        notice?.cancel()
        notice = null
        soon?.cancel()
        soon = null
        data = null
        engine = null
        running = null
        api.login = null
        prefs.edit().clear().apply()
        email = null
        devices = null
        lastNoted = NEVER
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
        e is TvSignIn.Problem -> e.text ?: context.getString(e.res)
        e is IOException -> context.getString(R.string.cloud_err_network)
        e !is CloudException -> context.getString(R.string.err_generic)
        else -> when (e.code) {
            "invalid_credentials", "invalid_grant" -> context.getString(R.string.cloud_err_credentials)
            "user_already_exists", "email_exists" -> context.getString(R.string.cloud_err_exists)
            "wrong_current", "current_password_mismatch" -> context.getString(R.string.cloud_err_current)
            "same_password" -> context.getString(R.string.cloud_err_same)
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
