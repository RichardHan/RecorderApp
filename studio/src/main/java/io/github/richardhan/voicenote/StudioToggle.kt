package io.github.richardhan.voicenote

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp

/** One reachable toggle per row; the thumb and its text do not require color perception. */
@Composable
internal fun StudioToggle(
	label: String,
	checked: Boolean,
	detail: String? = null,
	enabled: Boolean = true,
	onCheckedChange: (Boolean) -> Unit,
) {
	Row(
		modifier = Modifier.fillMaxWidth()
			.heightIn(min = 48.dp)
			.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
			.padding(vertical = 4.dp),
		horizontalArrangement = Arrangement.spacedBy(12.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
			Text(label, style = MaterialTheme.typography.bodyMedium)
			if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall,
				color = MaterialTheme.colorScheme.onSurfaceVariant)
		}
		Column(horizontalAlignment = Alignment.CenterHorizontally) {
			Switch(checked = checked, enabled = enabled, onCheckedChange = null)
			Text(
				stringResource(if (checked) R.string.studio_toggle_on else R.string.studio_toggle_off),
				modifier = Modifier.clearAndSetSemantics { },
				style = MaterialTheme.typography.labelSmall,
			)
		}
	}
}

/** Space between buttons or chips that wrap in a row, so outlined buttons never touch. */
internal val ButtonGap = Arrangement.spacedBy(8.dp)

/**
 * A settings row that opens another page or a picker: title, the current value under it, and a chevron. Actions that
 * just do something stay buttons, so the two never look alike.
 */
@Composable
internal fun SettingsRow(title: String, value: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
	val faded = if (enabled) 1f else 0.38f
	Row(
		modifier = Modifier.fillMaxWidth()
			.heightIn(min = 56.dp)
			.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
			.padding(vertical = 8.dp),
		horizontalArrangement = Arrangement.spacedBy(12.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
			Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = faded))
			if (!value.isNullOrBlank()) Text(value, style = MaterialTheme.typography.bodySmall,
				color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = faded))
		}
		Icon(painterResource(R.drawable.ic_next), contentDescription = null, modifier = Modifier.size(18.dp),
			tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = faded))
	}
}

/** A button for a step that removes or disconnects something. */
@Composable
internal fun DangerButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
	val error = MaterialTheme.colorScheme.error
	OutlinedButton(onClick = onClick, enabled = enabled, colors = ButtonDefaults.outlinedButtonColors(contentColor = error),
		border = BorderStroke(1.dp, if (enabled) error else error.copy(alpha = 0.38f))) { Text(text) }
}
