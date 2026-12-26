package io.github.richardhan.voicenote

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

// The music-player look shared by every screen: a soft gradient behind the page, centered text tabs,
// gradient "cover" squares, round primary buttons and pill-shaped time labels. Colors always come from the
// app theme (light, dark or wallpaper), so nothing here hard-codes a palette.

/** The page after a horizontal swipe: left goes to the next entry, right to the previous one, and the ends stay put. */
internal fun <T> swipedEntry(entries: List<T>, current: T, dragPx: Float, thresholdPx: Float): T {
	val index = entries.indexOf(current)
	if (index < 0) return current
	return when {
		dragPx <= -thresholdPx -> entries.getOrElse(index + 1) { current }
		dragPx >= thresholdPx -> entries.getOrElse(index - 1) { current }
		else -> current
	}
}

/** A whole-screen wash: the theme's accent at the top fading into the page, with a faint second hue at the bottom. */
@Composable
internal fun playerBackdrop(): Brush {
	val colors = MaterialTheme.colorScheme
	return Brush.verticalGradient(
		0f to colors.primary.copy(alpha = 0.22f).compositeOver(colors.surface),
		0.42f to colors.surface,
		1f to colors.tertiary.copy(alpha = 0.12f).compositeOver(colors.surface),
	)
}

/** Diagonal gradient for a cover square; [seed] (for example a file name) picks a stable mix so rows look different. */
@Composable
internal fun coverBrush(seed: String = ""): Brush {
	val colors = MaterialTheme.colorScheme
	val hash = seed.hashCode()
	val first = ((hash ushr 8) and 0xFF) / 255f
	val second = (hash and 0xFF) / 255f
	val start = lerp(colors.primary, colors.tertiary, if (seed.isEmpty()) 0f else first * 0.7f)
	val end = lerp(colors.tertiary, colors.secondaryContainer, if (seed.isEmpty()) 0.5f else second)
	return Brush.linearGradient(listOf(start, end), start = Offset.Zero, end = Offset.Infinite)
}

/** Readable ink on top of [coverBrush]. */
@Composable
internal fun coverInk(): Color = MaterialTheme.colorScheme.onPrimary

/** Centered "A | B | C" switch like a music player's song/lyrics header: bold for the selected entry, faded for the rest. */
@Composable
internal fun <T> CenteredTextTabs(entries: List<T>, selected: T, label: @Composable (T) -> String, modifier: Modifier = Modifier,
	compact: Boolean = false, select: (T) -> Unit) {
	Row(modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
		for ((index, entry) in entries.withIndex()) {
			if (index > 0) VerticalDivider(Modifier.padding(vertical = 14.dp), thickness = 1.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
			val active = entry == selected
			Box(Modifier.heightIn(min = 48.dp).selectable(active, role = Role.Tab, onClick = { select(entry) }).padding(horizontal = if (compact) 12.dp else 16.dp),
				contentAlignment = Alignment.Center) {
				Text(label(entry), style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
					fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, maxLines = 1,
					color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
			}
		}
	}
}

/** Pill-shaped label, used for times and small states. */
@Composable
internal fun PlayerPill(text: String, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null) {
	Surface(modifier, shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
		Row(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(8.dp)) {
			leading?.invoke()
			Text(text, style = MaterialTheme.typography.labelLarge)
		}
	}
}

/** Background for a screen: draw it behind the page's content. */
internal fun Modifier.playerScreen(brush: Brush): Modifier = fillMaxSize().background(brush)

/** A recording's cover square in the list: tap to play or stop, like an album thumbnail with a play mark on it. */
@Composable
internal fun CoverPlayButton(seed: String, playing: Boolean, enabled: Boolean, onClick: () -> Unit) {
	val action = stringResource(if (playing) R.string.stop_playback else R.string.play)
	Box(Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(coverBrush(seed))
		.clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = action },
		contentAlignment = Alignment.Center) {
		Box(Modifier.size(30.dp).background(Color.Black.copy(alpha = 0.18f), CircleShape), contentAlignment = Alignment.Center) {
			Icon(painterResource(if (playing) R.drawable.ic_stop else R.drawable.ic_play), null, Modifier.size(18.dp),
				tint = coverInk().copy(alpha = if (enabled) 1f else 0.5f))
		}
	}
}
