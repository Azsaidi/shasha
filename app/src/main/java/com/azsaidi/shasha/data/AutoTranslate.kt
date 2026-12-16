package com.azsaidi.shasha.data

import android.util.LruCache
import androidx.compose.runtime.mutableStateOf
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume

/**
 * Translates names and descriptions written in the other language (English text with the app in
 * Arabic, Arabic text with the app in English), on the device. The language pack (~30 MB) is
 * fetched once, the first time it's needed.
 */
object AutoTranslate {
    /** On/off, from Settings. Kept as state so pages change at once when it's switched. */
    val on = mutableStateOf(true)
    /** Names too (films, series, channels, people), not only descriptions and genres. */
    val titles = mutableStateOf(true)

    private val cache = LruCache<String, String>(4000)
    private val clients = HashMap<String, Translator>()
    private val ready = HashSet<String>()
    private val lock = Mutex()
    /** Gave up on this pair (no network for the language pack, say); try again later. */
    private var failedAt = HashMap<String, Long>()

    fun load() {
        on.value = Store.autoTranslate
        titles.value = Store.translateTitles
    }

    fun setTitles(value: Boolean) {
        Store.translateTitles = value
        titles.value = value
    }

    fun set(value: Boolean) {
        Store.autoTranslate = value
        on.value = value
    }

    /** "ar" or "en": the language to translate into, from the app's own language. */
    fun target(language: String): String = if (language == "ar") "ar" else "en"

    /** True when [text] is in the other language: letters of the other script, almost none of [target]'s. */
    fun needs(text: String, target: String): Boolean {
        var arabic = 0
        var latin = 0
        for (c in text) {
            when {
                c in '؀'..'ۿ' || c in 'ݐ'..'ݿ' || c in 'ﭐ'..'﷿' || c in 'ﹰ'..'﻿' -> arabic++
                c in 'a'..'z' || c in 'A'..'Z' -> latin++
            }
        }
        val own = if (target == "ar") arabic else latin
        val other = if (target == "ar") latin else arabic
        return other >= 3 && own * 10 < other
    }

    fun cached(text: String, target: String): String? = cache.get("$target|$text")

    /** The translation, or null if it can't be had right now. */
    suspend fun translate(text: String, target: String): String? {
        cached(text, target)?.let { return it }
        val source = if (target == "ar") TranslateLanguage.ENGLISH else TranslateLanguage.ARABIC
        val pair = "$source>$target"
        val client = lock.withLock {
            val failed = failedAt[pair]
            if (failed != null && System.currentTimeMillis() - failed < 60_000) return null
            val client = clients.getOrPut(pair) {
                Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(source).setTargetLanguage(target).build())
            }
            if (pair !in ready) {
                val ok = suspendCancellableCoroutine { cont ->
                    client.downloadModelIfNeeded(DownloadConditions.Builder().build())
                        .addOnSuccessListener { cont.resume(true) }
                        .addOnFailureListener { cont.resume(false) }
                }
                if (!ok) {
                    failedAt[pair] = System.currentTimeMillis()
                    return null
                }
                ready.add(pair)
            }
            client
        }
        val result = suspendCancellableCoroutine<String?> { cont ->
            client.translate(text)
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resume(null) }
        }?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        cache.put("$target|$text", result)
        return result
    }
}
