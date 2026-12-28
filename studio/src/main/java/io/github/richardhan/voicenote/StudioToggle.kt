package io.github.richardhan.voicenote

import androidx.compose.foundation.layout.Arrangement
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
