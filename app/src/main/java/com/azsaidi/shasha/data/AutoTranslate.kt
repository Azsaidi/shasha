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

    /**
     * True when [text] has something to translate: written in the other language, or with
     * sentences in it that are (a description in both languages, or with a name in the app's own).
     */
    fun needs(text: String, target: String): Boolean = chunks(text, target).any { it.second }

    /**
     * [text] in runs of whole sentences, each marked whether it's in the other language: those
     * are translated, the rest kept as written.
     */
    fun chunks(text: String, target: String): List<Pair<String, Boolean>> {
        val out = mutableListOf<Pair<String, Boolean>>()
        for (piece in text.split(SENTENCE_END)) {
            if (piece.isEmpty()) continue
            // Without letters (numbers, punctuation): goes with what's before it.
            val foreign = if (letters(piece) == 0 && out.isNotEmpty()) out.last().second else foreign(piece, target)
            if (out.isNotEmpty() && out.last().second == foreign) {
                out[out.size - 1] = (out.last().first + piece) to foreign
            } else {
                out.add(piece to foreign)
            }
        }
        return out
    }

    private val SENTENCE_END = Regex("(?<=[.!?؟\n])")

    private fun letters(text: String): Int = text.count { it.isLetter() }

    /** Mostly letters of the other script: an English name in an Arabic sentence doesn't stop it. */
    private fun foreign(text: String, target: String): Boolean {
        var arabic = 0
        var latin = 0
        var arabicWords = 0
        var inArabicWord = false
        for (c in text) {
            val isArabic = c in '؀'..'ۿ' || c in 'ݐ'..'ݿ' || c in 'ﭐ'..'﷿' || c in 'ﹰ'..'﻿'
            when {
                isArabic -> arabic++
                c in 'a'..'z' || c in 'A'..'Z' -> latin++
            }
            if (isArabic && !inArabicWord) arabicWords++
            inArabicWord = isArabic || (inArabicWord && !c.isWhitespace())
        }
        // Names in an Arabic sentence are often in English letters (more of them than Arabic ones):
        // two Arabic words or more make it Arabic all the same.
        val sentenceIsArabic = arabicWords >= 2 || arabic > latin
        return if (target == "ar") !sentenceIsArabic && latin >= 3 else sentenceIsArabic && arabic >= 3
    }

    fun cached(text: String, target: String): String? = cache.get("$target|$text")

    /**
     * The translation, or null if it can't be had right now. Text in both languages: only the
     * sentences in the other one are translated.
     */
    suspend fun translate(text: String, target: String): String? {
        cached(text, target)?.let { return it }
        val parts = chunks(text, target)
        if (parts.none { it.second }) return null
        if (parts.size == 1) return translateOne(text, target)
        val out = StringBuilder()
        for ((piece, foreign) in parts) {
            val core = piece.trim()
            if (!foreign || core.isEmpty()) {
                out.append(piece)
                continue
            }
            val done = translateOne(core, target) ?: return null
            out.append(piece.replace(core, done))
        }
        return out.toString().also { cache.put("$target|$text", it) }
    }

    private suspend fun translateOne(text: String, target: String): String? {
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
