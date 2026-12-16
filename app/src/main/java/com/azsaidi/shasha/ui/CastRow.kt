package com.azsaidi.shasha.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.azsaidi.shasha.R
import com.azsaidi.shasha.data.Person

/**
 * "Cast": a sideways row of round photos (a person placeholder when there is none), each with
 * the name and, under it, the character (or "Director").
 * [first] goes on the first person (for TV focus links), [each] on every one.
 */
@Composable
fun CastRow(
    people: List<Person>,
    original: Boolean,
    first: Modifier = Modifier,
    each: Modifier = Modifier,
    sidePadding: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            stringResource(R.string.cast_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = if (sidePadding) Modifier.padding(horizontal = 16.dp) else Modifier,
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(horizontal = if (sidePadding) 16.dp else 0.dp, vertical = 4.dp),
        ) {
            itemsIndexed(people, key = { i, p -> "$i|${p.name}" }) { index, person ->
                Column(
                    (if (index == 0) first else Modifier)
                        .then(each)
                        .width(92.dp)
                        .focusRing(RoundedCornerShape(12.dp))
                        // Focusable on TV, so the remote can scroll through the row.
                        .clickable { }
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    var loaded by remember(person.image) { mutableStateOf(false) }
                    Box(
                        Modifier
                            .size(76.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!loaded) {
                            Icon(
                                Icons.Filled.Person,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.size(40.dp),
                            )
                        }
                        if (!person.image.isNullOrBlank()) {
                            val context = androidx.compose.ui.platform.LocalContext.current
                            AsyncImage(
                                // Wikimedia (film cast photos) turns away the image loader's default
                                // name (403): say who's asking.
                                model = remember(person.image) {
                                    coil.request.ImageRequest.Builder(context)
                                        .data(person.image)
                                        .setHeader("User-Agent", "Shasha/1.1 (IPTV player app)")
                                        .build()
                                },
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                // Portraits keep the top (the face), not the middle (the chest).
                                alignment = Alignment.TopCenter,
                                onSuccess = { loaded = true },
                                modifier = Modifier.size(76.dp),
                            )
                        }
                    }
                    Text(
                        if (original) person.name else translatedTitle(person.name) ?: person.name,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    person.role?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}
