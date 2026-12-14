package com.azsaidi.shasha.data

import com.azsaidi.shasha.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Signing a TV in from a phone that already is. The code on the TV is the address of a small page the TV itself
 * serves on the local network (see PhoneLoginServer); the phone's app sends a one-time ticket there.
 */
object TvSignIn {
    class Tv(val address: String, val name: String)

    /** [text] comes from the TV; otherwise it's [res]. */
    class Problem(val res: Int, val text: String? = null) : Exception(text)

    /** The page's head has the TV's name in this. A TV with an older Shasha doesn't have it. */
    const val MARK = "shasha-tv"

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            // (The TV answers when its first sync is done.)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
    }

    /** The TV's address if [code] is one: only ever a device on the local network. */
    fun address(code: String): String? {
        val match = Regex("""http://(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3}):\d{2,5}/[a-z0-9]{6}""").matchEntire(code.trim()) ?: return null
        val ip = match.groupValues.drop(1).map { it.toInt() }
        val local = ip[0] == 10 || ip[0] == 172 && ip[1] in 16..31 || ip[0] == 192 && ip[1] == 168
        return code.trim().takeIf { local && ip.all { part -> part <= 255 } }
    }

    /** Asks the TV who it is. */
    suspend fun find(address: String): Tv {
        val (status, page) = call(Request.Builder().url(address).build())
        if (status != 200) throw Problem(R.string.cloud_tv_wrong)
        val name = Regex("""<meta name=$MARK content="([^"]*)">""").find(page)?.groupValues?.get(1)
            ?: throw Problem(if ("Shasha" in page || "شاشة" in page) R.string.cloud_tv_old else R.string.cloud_tv_wrong)
        return Tv(address, unescape(name))
    }

    suspend fun send(tv: Tv, ticket: String) {
        val body = FormBody.Builder().add("ticket", ticket).build()
        val (status, answer) = call(Request.Builder().url(tv.address).post(body).build())
        if (status != 200) throw Problem(R.string.cloud_tv_wrong, answer.takeIf { status == 409 && it.isNotBlank() })
    }

    private suspend fun call(request: Request): Pair<Int, String> = withContext(Dispatchers.IO) {
        try {
            client.newCall(request).execute().use { it.code to it.body?.string().orEmpty() }
        } catch (e: IOException) {
            throw Problem(R.string.cloud_tv_unreachable)
        }
    }

    private fun unescape(s: String) = s
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
}
