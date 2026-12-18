package com.azsaidi.shasha.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.azsaidi.shasha.R
import com.azsaidi.shasha.data.AutoTranslate
import kotlinx.coroutines.delay

/** [text] in the app's language when it's written in the other one, else null (also while it's being translated). */
@Composable
fun translated(text: String?, settle: Long = 0): String? {
    if (text.isNullOrBlank() || !AutoTranslate.on.value) return null
    val target = AutoTranslate.target(LocalConfiguration.current.locales[0].language)
    // (Worked out once per text, not at every redraw of the card.)
    val needs = remember(text, target) { AutoTranslate.needs(text, target) }
    if (!needs) return null
    var result by remember(text, target) { mutableStateOf(AutoTranslate.cached(text, target)) }
    if (result == null) LaunchedEffect(text, target) {
        // Cards only passing by while scrolling aren't translated: the translating took the TV's
        // processor away from the scrolling.
        if (settle > 0) delay(settle)
        result = AutoTranslate.translate(text, target)
    }
    return result
}

/** A name (film, series, episode, channel, person): translated only with "Translate titles" on. */
@Composable
fun translatedTitle(text: String?): String? = if (AutoTranslate.titles.value) translated(text, settle = 400) else null

/** A name in the app's language: for cards and rows, where there's no room for "Show original". */
@Composable
fun autoName(text: String): String = translatedTitle(text) ?: text

/** "Translated · Show original", under text that was translated. Tap to switch back and forth. */
@Composable
fun TranslatedNote(showingOriginal: Boolean, buttonModifier: Modifier = Modifier, onToggle: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Filled.Translate,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            stringResource(R.string.translated),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(" · ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            stringResource(if (showingOriginal) R.string.show_translation else R.string.show_original),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = buttonModifier
                .focusRing(RoundedCornerShape(6.dp))
                .clickable(onClick = onToggle)
                // On TV, room for the outline around it.
                .padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}
