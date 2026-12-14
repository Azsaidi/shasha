package com.azsaidi.shasha.data

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Hears at once that another device changed something in the account (supabase/live.sql). Only says that
 * something changed; a sync then reads it. Keeps trying to connect until stopped. Main thread only.
 *
 * [news]: connected (something may have been missed before), or another device saved something.
 * [check]: a device was signed out, maybe this one.
 */
class CloudLive(private val api: CloudApi, private val scope: CoroutineScope, private val check: () -> Unit, private val news: () -> Unit) {
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .build()
    }
    private var job: Job? = null

    /** Connected: changes elsewhere are heard at once. */
    var on = false
        private set

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            var fails = 0
            while (true) {
                var joined = false
                try {
                    listen {
                        joined = true
                        on = true
                        news()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (fails < 4) Log.i("Shasha", "live: ${e.message}")
                }
                on = false
                fails = if (joined) 0 else fails + 1
                delay(minOf(60L, 1L shl minOf(fails, 6)) * 1000)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        on = false
    }

    /** One connection, until it ends. */
    private suspend fun listen(joined: () -> Unit) {
        val login = api.login ?: return
        var token = api.accessToken()
        val topic = "realtime:sync:${login.userId}"
        val messages = Channel<String>(Channel.UNLIMITED)
        val url = "${CloudConfig.URL}/realtime/v1/websocket?apikey=${CloudConfig.KEY}&vsn=1.0.0"
        val socket = client.newWebSocket(
            Request.Builder().url(url).build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    messages.trySend(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    messages.close()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    messages.close(IOException(t.message, t))
                }
            },
        )
        var count = 1
        fun send(to: String, event: String, payload: JSONObject) {
            socket.send(
                JSONObject().put("topic", to).put("event", event).put("payload", payload)
                    .put("ref", (count++).toString()).put("join_ref", "1").toString(),
            )
        }
        try {
            // (Waits by itself until the connection is open.)
            send(
                topic, "phx_join",
                JSONObject()
                    .put(
                        "config",
                        JSONObject()
                            .put("broadcast", JSONObject().put("ack", false).put("self", false))
                            .put("presence", JSONObject().put("enabled", false))
                            .put("private", true),
                    )
                    .put("access_token", token),
            )
            coroutineScope {
                var heard = SystemClock.elapsedRealtime()
                val beat = launch {
                    while (true) {
                        delay(BEAT)
                        // The server answers every beat: silence means the connection is dead.
                        if (SystemClock.elapsedRealtime() - heard > SILENCE) {
                            messages.close(IOException("silent"))
                            break
                        }
                        send("phoenix", "heartbeat", JSONObject())
                        // The sign-in is renewed every hour: the connection needs the new one too.
                        val fresh = try {
                            api.accessToken()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            continue
                        }
                        if (fresh != token) {
                            token = fresh
                            send(topic, "access_token", JSONObject().put("access_token", token))
                        }
                    }
                }
                for (text in messages) {
                    heard = SystemClock.elapsedRealtime()
                    val m = runCatching { JSONObject(text) }.getOrNull() ?: continue
                    if (m.optString("topic") != topic) continue
                    val payload = m.optJSONObject("payload") ?: JSONObject()
                    when (m.optString("event")) {
                        "phx_reply" -> if (m.optString("ref") == "1") {
                            if (payload.optString("status") != "ok") throw IOException("refused ${payload.opt("response")}")
                            joined()
                        }
                        "broadcast" -> if (payload.optString("event") == "changed") {
                            val message = payload.optJSONObject("payload")
                            if (message?.optBoolean("check") == true) check() else if (message?.optString("from") != api.device) news()
                        }
                        "phx_close", "phx_error" -> throw IOException("channel closed")
                    }
                }
                beat.cancel()
            }
        } finally {
            socket.cancel()
        }
    }

    private companion object {
        const val BEAT = 25_000L
        const val SILENCE = 60_000L
    }
}
