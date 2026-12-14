package com.azsaidi.shasha.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Where Shasha accounts live. The key is the public one: it only reaches what each person's own sign-in allows. */
object CloudConfig {
    const val URL = "https://lrxiwqbwarfczjcimjto.supabase.co"
    const val KEY = "sb_publishable_E7o7KCRyghQI_yY9cgoquA_m5pbLs9e"
}

/** The signed-in Shasha account. [expiresAt] is in Unix ms. */
data class CloudLogin(val userId: String, val email: String, val accessToken: String, val refreshToken: String, val expiresAt: Long) {
    fun toJson(): JSONObject = JSONObject()
        .put("userId", userId).put("email", email).put("access", accessToken).put("refresh", refreshToken).put("expires", expiresAt)

    companion object {
        fun fromJson(o: JSONObject) = CloudLogin(
            o.getString("userId"), o.getString("email"), o.getString("access"), o.getString("refresh"), o.getLong("expires"),
        )
    }
}

/** A device signed in to the account. One with an older Shasha has no name. [kind]: "tv", "phone", "tablet", "computer" or "android". */
class CloudDevice(val id: String, val name: String?, val kind: String, val version: String?, val seenAt: Long, val isThis: Boolean)

/** [code] is the server's error code, e.g. "invalid_credentials". */
class CloudException(val code: String, val status: Int, message: String? = null) : Exception(message ?: code)

/** Talks to the account server (Supabase): sign-in and the synced rows. */
class CloudApi(private val onLoginChanged: (CloudLogin) -> Unit) : SyncServer {
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(40, TimeUnit.SECONDS)
            .build()
    }
    private val refreshing = Mutex()

    @Volatile
    var login: CloudLogin? = null

    /** Names this run of the app, so it can tell its own changes from another device's. */
    val device: String = java.util.UUID.randomUUID().toString()

    /** How far this device's clock is from the server's (ms), so "newest wins" is fair. */
    @Volatile
    private var clockOffset = 0L
    val now: Long get() = System.currentTimeMillis() + clockOffset

    /** The answer's JSON: an object, an array, a yes or no, or null when it's empty. */
    private suspend fun send(method: String, path: String, body: Any? = null, token: String? = null, prefer: String? = null): Any? =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(CloudConfig.URL + path).header("apikey", CloudConfig.KEY).header("x-shasha-device", device)
            if (token != null) request.header("Authorization", "Bearer $token")
            if (prefer != null) request.header("Prefer", prefer)
            val content = (body?.toString() ?: "").toRequestBody("application/json".toMediaType())
            request.method(method, if (method == "GET") null else content)
            client.newCall(request.build()).execute().use { response ->
                // The Date header has whole seconds, so small differences mean nothing.
                response.headers.getDate("Date")?.let {
                    val offset = it.time - System.currentTimeMillis()
                    clockOffset = if (abs(offset) < 3000) 0 else offset
                }
                val text = response.body?.string().orEmpty().trim()
                val json: Any? = runCatching {
                    when {
                        text.startsWith("{") -> JSONObject(text)
                        text.startsWith("[") -> JSONArray(text)
                        text == "true" || text == "false" -> text == "true"
                        else -> null
                    }
                }.getOrNull()
                if (response.isSuccessful) return@withContext json
                val o = json as? JSONObject ?: JSONObject()
                val code = listOf("error_code", "code", "error").firstNotNullOfOrNull { key -> o.optString(key).ifBlank { null } }.orEmpty()
                val message = listOf("msg", "message", "error_description").firstNotNullOfOrNull { key -> o.optString(key).ifBlank { null } }
                throw CloudException(code, response.code, message)
            }
        }

    private fun loginFrom(json: Any?, email: String): CloudLogin? {
        val o = json as? JSONObject ?: return null
        val access = o.optString("access_token").ifBlank { return null }
        val refresh = o.optString("refresh_token").ifBlank { return null }
        val user = o.optJSONObject("user")
        return CloudLogin(
            userId = user?.optString("id")?.ifBlank { null } ?: login?.userId.orEmpty(),
            email = user?.optString("email")?.ifBlank { null } ?: email,
            accessToken = access,
            refreshToken = refresh,
            expiresAt = System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000,
        )
    }

    private fun credentials(email: String, password: String) = JSONObject().put("email", email).put("password", password)

    /** Creates an account. Null means the address has to be confirmed by email first. */
    suspend fun signUp(email: String, password: String): CloudLogin? =
        loginFrom(send("POST", "/auth/v1/signup", credentials(email, password)), email)

    suspend fun signIn(email: String, password: String): CloudLogin =
        loginFrom(send("POST", "/auth/v1/token?grant_type=password", credentials(email, password)), email)
            ?: throw CloudException("unexpected", 200)

    /** Emails a code for choosing a new password. */
    suspend fun sendResetCode(email: String) {
        send("POST", "/auth/v1/recover", JSONObject().put("email", email))
    }

    /** Signs in with the emailed code and sets the new password. */
    suspend fun resetPassword(email: String, code: String, password: String): CloudLogin {
        val body = JSONObject().put("type", "recovery").put("email", email).put("token", code)
        val fresh = loginFrom(send("POST", "/auth/v1/verify", body), email) ?: throw CloudException("unexpected", 200)
        try {
            send("PUT", "/auth/v1/user", JSONObject().put("password", password), fresh.accessToken)
        } catch (e: CloudException) {
            if (e.code != "same_password") throw e
        }
        return fresh
    }

    /** A ticket that signs one TV in to this account, once. */
    suspend fun tvTicket(): String =
        (authorized { send("POST", "/functions/v1/tv-sign-in", JSONObject(), it) } as? JSONObject)?.optString("ticket")?.ifBlank { null }
            ?: throw CloudException("unexpected", 200)

    /** On the TV: trades the ticket from a phone for a sign-in of its own. */
    suspend fun signInWithTicket(ticket: String): CloudLogin =
        loginFrom(send("POST", "/auth/v1/verify", JSONObject().put("type", "magiclink").put("token_hash", ticket)), "")
            ?: throw CloudException("unexpected", 200)

    /**
     * Checks the current password and sets a new one. The server then ends every other sign-in, this device's old
     * one too: it goes on with the one returned.
     */
    suspend fun changePassword(email: String, current: String, password: String): CloudLogin {
        val fresh = try {
            signIn(email, current)
        } catch (e: CloudException) {
            throw if (e.code == "invalid_credentials" || e.code == "invalid_grant") CloudException("wrong_current", e.status, e.message) else e
        }
        try {
            send("PUT", "/auth/v1/user", JSONObject().put("password", password).put("current_password", current), fresh.accessToken)
        } catch (e: Exception) {
            runCatching { send("POST", "/auth/v1/logout?scope=local", null, fresh.accessToken) }
            throw e
        }
        return fresh
    }

    suspend fun signOut() {
        login?.let { send("POST", "/auth/v1/logout?scope=local", null, it.accessToken) }
    }

    /** Deletes the account and everything in it. */
    suspend fun deleteAccount() {
        authorized { send("POST", "/rest/v1/rpc/delete_my_account", JSONObject(), it) }
    }

    /** Puts this device's name on its sign-in. False when it was signed out from another device. */
    suspend fun noteDevice(name: String, kind: String, version: String): Boolean {
        val body = JSONObject().put("p_name", name).put("p_kind", kind).put("p_version", version)
        return authorized { send("POST", "/rest/v1/rpc/note_device", body, it) } != false
    }

    /** Everywhere the account is signed in, this device first. */
    suspend fun devices(): List<CloudDevice> {
        val list = authorized { send("POST", "/rest/v1/rpc/my_devices", JSONObject(), it) } as? JSONArray ?: return emptyList()
        return (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            fun text(key: String) = if (o.isNull(key)) null else o.optString(key).ifBlank { null }
            CloudDevice(o.getString("id"), text("name"), o.optString("kind"), text("version"), CloudTime.parse(o.getString("seen_at")), o.optBoolean("this_one"))
        }
    }

    /** Signs out one of the account's other devices, or all of them (null). */
    suspend fun signOutDevice(id: String?) {
        authorized { send("POST", "/rest/v1/rpc/sign_out_device", JSONObject().put("p_id", id ?: JSONObject.NULL), it) }
    }

    /** Whether [login] ended because it was signed out from another device. */
    suspend fun signedOutElsewhere(login: CloudLogin): Boolean {
        val session = runCatching {
            val part = login.accessToken.split('.')[1]
            JSONObject(String(android.util.Base64.decode(part, android.util.Base64.URL_SAFE))).getString("session_id")
        }.getOrNull() ?: return false
        return send("POST", "/rest/v1/rpc/device_signed_out", JSONObject().put("p_session", session)) == true
    }

    /** Runs a request with a valid sign-in, renewing it when it ran out. */
    private suspend fun <T> authorized(request: suspend (String) -> T): T {
        val token = token(null)
        return try {
            request(token)
        } catch (e: CloudException) {
            if (e.status != 401) throw e
            request(token(refused = token))
        }
    }

    /** A sign-in token that's still good, for the live connection. */
    suspend fun accessToken(): String = token(null)

    private suspend fun token(refused: String?): String = refreshing.withLock {
        val current = login ?: throw CloudException("signed_out", 401)
        // (Another request may have renewed a refused one while this one waited.)
        if (current.accessToken != refused && current.expiresAt - 60_000 > System.currentTimeMillis()) return current.accessToken
        val fresh = try {
            loginFrom(send("POST", "/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", current.refreshToken)), current.email)
                ?: throw CloudException("unexpected", 200)
        } catch (e: CloudException) {
            // The sign-in itself ended: password changed, account deleted, signed out elsewhere.
            if (e.status == 400 || e.status == 401 || e.status == 403) throw CloudException("session_ended", e.status, e.message)
            throw e
        }
        if (login === current) {
            login = fresh
            onLoginChanged(fresh)
        }
        fresh.accessToken
    }

    private fun rows(json: Any?): List<CloudRow> {
        val arr = json as? JSONArray ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { o ->
            CloudRow(
                id = o.optString("id"),
                data = o.optJSONObject("data"),
                deleted = o.optBoolean("deleted"),
                changedAt = o.optString("changed_at").ifBlank { null }?.let(CloudTime::parse) ?: 0L,
                serverAt = o.optString("server_at"),
            )
        }
    }

    override suspend fun pull(since: String?, limit: Int): List<CloudRow> {
        var query = "/rest/v1/sync_items?select=id,data,deleted,changed_at,server_at&order=server_at.asc,id.asc&limit=$limit"
        if (since != null) query += "&server_at=gte." + URLEncoder.encode(since, "UTF-8")
        return authorized { rows(send("GET", query, null, it)) }
    }

    override suspend fun push(changes: List<CloudChange>): List<CloudRow> {
        val body = JSONArray()
        changes.forEach {
            body.put(
                JSONObject()
                    .put("id", it.id)
                    .put("data", it.data ?: JSONObject.NULL)
                    .put("deleted", it.deleted)
                    .put("changed_at", CloudTime.format(it.changedAt)),
            )
        }
        return authorized {
            rows(
                send(
                    "POST", "/rest/v1/sync_items?on_conflict=user_id,id&select=id,changed_at,server_at", body, it,
                    "resolution=merge-duplicates,return=representation",
                ),
            )
        }
    }
}
