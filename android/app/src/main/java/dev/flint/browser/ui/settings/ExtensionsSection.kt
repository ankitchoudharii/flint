package dev.flint.browser.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import dev.flint.browser.ui.icons.FlintIcons
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.extensions.ExtensionKind
import dev.flint.browser.extensions.ExtensionRepository
import dev.flint.browser.extensions.InstalledExtension
import kotlinx.coroutines.launch

/**
 * Extensions & userscripts management: install from Chrome Web Store, `.crx`, `.zip`
 * (manifest.json content scripts), or `.user.js` files, create custom userscripts,
 * toggle extensions, or uninstall them.
 */
@Composable
fun ExtensionsSection(
    onOpenChromeStore: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val extensions by ExtensionRepository.extensions.collectAsStateWithLifecycle()

    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var showNewScriptDialog by remember { mutableStateOf(false) }
    var showStoreInstallDialog by remember { mutableStateOf(false) }
    var storeInstalling by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = ExtensionRepository.importFromUri(context, uri)
                res.onSuccess { ext ->
                    isError = false
                    statusMessage = "Installed \"${ext.name}\" (${ext.contentScripts.size} rule(s))"
                }.onFailure { err ->
                    isError = true
                    statusMessage = err.message ?: "Failed to install extension"
                }
            }
        }
    }

    SettingsSection("Extensions") {
        if (onOpenChromeStore != null) {
            SettingAction(
                title = "Browse Chrome Web Store",
                subtitle = "Open the store in Flint and tap Install on any extension",
                icon = FlintIcons.Public,
                iconTint = AppleIconColors.Blue,
                onClick = onOpenChromeStore,
            )
            SettingsDivider()
        }
        SettingAction(
            title = "Install from Chrome Web Store URL or ID",
            subtitle = "Paste a chromewebstore.google.com link or 32-char ID",
            icon = FlintIcons.Download,
            iconTint = AppleIconColors.Indigo,
            onClick = { showStoreInstallDialog = true },
        )
        SettingsDivider()
        SettingAction(
            title = "Install from file",
            subtitle = "Import .crx, .zip (manifest.json), or .user.js",
            icon = FlintIcons.UploadFile,
            iconTint = AppleIconColors.Teal,
            onClick = { filePicker.launch(arrayOf("*/*")) },
        )
        SettingsDivider()
        SettingAction(
            title = "New userscript",
            subtitle = "Write or paste a custom script for websites",
            icon = FlintIcons.Add,
            iconTint = AppleIconColors.Green,
            onClick = { showNewScriptDialog = true },
        )
    }

    if (statusMessage != null) {
        Surface(
            color = if (isError) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            Text(
                text = statusMessage.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.onErrorContainer
                else MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }

    SettingsSection("Installed (${extensions.size})") {
        if (extensions.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 18.dp),
            ) {
                Text(
                    text = "No extensions installed",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Supports Chrome manifest.json content scripts (.crx / .zip) and .user.js userscripts with chrome.storage.local and GM_* APIs.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            extensions.forEachIndexed { index, ext ->
                if (index > 0) SettingsDivider()
                InstalledExtensionRow(
                    ext = ext,
                    onToggle = { enabled -> ExtensionRepository.setEnabled(ext.id, enabled) },
                    onRemove = {
                        ExtensionRepository.remove(ext.id)
                        isError = false
                        statusMessage = "Removed \"${ext.name}\""
                    },
                )
            }
        }
    }

    if (showStoreInstallDialog) {
        ChromeStoreInstallDialog(
            installing = storeInstalling,
            onDismiss = { if (!storeInstalling) showStoreInstallDialog = false },
            onInstall = { input ->
                storeInstalling = true
                scope.launch {
                    val res = ExtensionRepository.installFromChromeWebStore(input)
                    storeInstalling = false
                    res.onSuccess { ext ->
                        showStoreInstallDialog = false
                        isError = false
                        statusMessage = if (ext.contentScripts.isEmpty()) {
                            "Installed \"${ext.name}\" (0 content rules — popup/background-only extensions aren't supported)"
                        } else {
                            "Installed \"${ext.name}\" (${ext.contentScripts.size} rule(s))"
                        }
                    }.onFailure { err ->
                        isError = true
                        statusMessage = err.message ?: "Failed to download from Chrome Web Store"
                    }
                }
            },
        )
    }

    if (showNewScriptDialog) {
        NewUserscriptDialog(
            onDismiss = { showNewScriptDialog = false },
            onSave = { name, match, code ->
                showNewScriptDialog = false
                scope.launch {
                    val res = ExtensionRepository.installInlineUserscript(name, match, code)
                    res.onSuccess { ext ->
                        isError = false
                        statusMessage = "Installed \"${ext.name}\""
                    }.onFailure { err ->
                        isError = true
                        statusMessage = err.message ?: "Failed to save userscript"
                    }
                }
            },
        )
    }
}

@Composable
private fun InstalledExtensionRow(
    ext: InstalledExtension,
    onToggle: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingIconBadge(
            icon = if (ext.kind == ExtensionKind.CHROME_UNPACKED) FlintIcons.Extension
            else FlintIcons.Code,
            tint = if (ext.kind == ExtensionKind.CHROME_UNPACKED) AppleIconColors.Teal
            else AppleIconColors.Indigo,
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = ext.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = if (ext.kind == ExtensionKind.CHROME_UNPACKED) "Chrome v${ext.version}"
                        else "Script v${ext.version}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            if (ext.description.isNotBlank()) {
                Text(
                    text = ext.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val ruleText = if (ext.contentScripts.isEmpty()) {
                "0 content rules (popup/background-only)"
            } else {
                "${ext.contentScripts.size} content rule(s)"
            }
            Text(
                text = ruleText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = ext.enabled,
            onCheckedChange = onToggle,
        )
        IconButton(
            onClick = onRemove,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = FlintIcons.DeleteOutline,
                contentDescription = "Remove ${ext.name}",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun NewUserscriptDialog(
    onDismiss: () -> Unit,
    onSave: (name: String, match: String, code: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var match by remember { mutableStateOf("*://*/*") }
    var code by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New userscript") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    placeholder = { Text("My Script") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = match,
                    onValueChange = { match = it },
                    label = { Text("Match pattern") },
                    placeholder = { Text("*://*.example.com/*") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it },
                    label = { Text("JavaScript") },
                    placeholder = { Text("// ==UserScript== or JS code") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name, match, code) },
                enabled = code.isNotBlank(),
            ) {
                Text("Install")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun ChromeStoreInstallDialog(
    installing: Boolean,
    onDismiss: () -> Unit,
    onInstall: (String) -> Unit,
) {
    var input by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Install from Chrome Web Store") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Paste a Chrome Web Store extension link or its 32-character extension ID.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Store URL or Extension ID") },
                    placeholder = { Text("https://chromewebstore.google.com/detail/...") },
                    singleLine = true,
                    enabled = !installing,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (installing) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = "Downloading & extracting extension...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onInstall(input) },
                enabled = !installing && input.isNotBlank(),
            ) {
                Text(if (installing) "Installing..." else "Install")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !installing) {
                Text("Cancel")
            }
        },
    )
}
