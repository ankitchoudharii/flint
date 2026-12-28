package dev.flint.browser.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.flint.browser.jni.FlintCore

/**
 * Minimal settings: privacy posture, a destructive "clear history", and the build
 * stamp. Everything here is local — there is no account, no sync, no telemetry.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    onDismiss: () -> Unit,
    onSetPrivacyLevel: (Int) -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // JNI privacy levels: 0 = Standard, 1 = Strict, 3 = Balanced.
    var level by remember { mutableIntStateOf(3) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Privacy", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = level == 0,
                    onClick = { level = 0; onSetPrivacyLevel(0) },
                    label = { Text("Standard") },
                )
                FilterChip(
                    selected = level == 3,
                    onClick = { level = 3; onSetPrivacyLevel(3) },
                    label = { Text("Balanced") },
                )
                FilterChip(
                    selected = level == 1,
                    onClick = { level = 1; onSetPrivacyLevel(1) },
                    label = { Text("Strict") },
                )
            }

            HorizontalDivider()

            Text("Data", style = MaterialTheme.typography.titleMedium)
            Button(onClick = onClearHistory) {
                Text("Clear browsing history")
            }

            HorizontalDivider()

            Text(
                text = runCatching { FlintCore.nativeBuildInfo() }.getOrDefault("Flint"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "No account. No sync. No tracking. Everything stays on this device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}