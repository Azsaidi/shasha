package com.azsaidi.shasha.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/*
 * TV: the buttons along the top of the pages, in the side menu's style: dark glass, tinted when
 * turned on, white with dark content when focused.
 */

private val TV_GLASS_HEIGHT = 48.dp

/** Glass behind a TV button; [content] gets the colour to draw its text and icons in. */
@Composable
private fun TvGlass(
    onClick: () -> Unit,
    modifier: Modifier,
    selected: Boolean,
    tint: Color?,
    alignment: Alignment = Alignment.Center,
    content: @Composable (Color) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.primary
    val fill by animateColorAsState(
        when {
            focused -> MaterialTheme.colorScheme.onBackground
            selected -> accent.copy(alpha = 0.20f)
            else -> Color.Transparent
        },
        label = "glassFill",
    )
    val color = when {
        focused -> MaterialTheme.colorScheme.background
        tint != null -> tint
        selected -> accent
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
    }
    Box(
        modifier
            .height(TV_GLASS_HEIGHT)
            .reportsFocus()
            .onFocusChanged { focused = it.isFocused }
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .background(GlassLight)
            .background(fill)
            .border(1.dp, GlassEdge, CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = alignment,
    ) { content(color) }
}

/** A labelled TV button (search, filters, sort). [selected]: a filter that is on. */
@Composable
internal fun TvGlassPill(
    text: String,
    icon: ImageVector?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    trailingIcon: ImageVector? = null,
) {
    // Text from the start, also when the pill is wider than it (the search bars).
    TvGlass(onClick, modifier, selected, tint = null, alignment = Alignment.CenterStart) { color ->
        Row(
            Modifier.padding(start = if (icon != null) 16.dp else 20.dp, end = if (trailingIcon != null) 12.dp else 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (icon != null) Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
            Text(
                text,
                color = color,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (trailingIcon != null) Icon(trailingIcon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        }
    }
}

/** A round TV icon button (refresh, profile, clear). */
@Composable
internal fun TvGlassButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color? = null,
) {
    TvGlass(onClick, modifier.size(TV_GLASS_HEIGHT), selected = false, tint = tint) { color ->
        Icon(icon, contentDescription = label, tint = color, modifier = Modifier.size(24.dp))
    }
}
