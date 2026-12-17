package org.sipcv.app

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
fun SettingsPage(close: () -> Unit) {
    BackHandler(onBack = close)
    val context = LocalContext.current
    val settings = remember(context) { AppSettings(context) }
    var keepLive by remember { mutableStateOf(settings.keepLive) }
    var bufferMs by remember { mutableIntStateOf(settings.bufferMs) }
    var maxLag by remember { mutableIntStateOf(settings.maxLagSeconds) }
    var folder by remember { mutableStateOf(settings.screenshotFolder) }
    val storages = remember(context) { storageChoices(context) }
    var volume by remember { mutableStateOf(settings.saveVolume) }
    var dir by remember { mutableStateOf(settings.saveDir) }
    var subfolder by remember { mutableStateOf(settings.saveSubfolder) }
    var error by remember { mutableStateOf<String?>(null) }
    val folderPicker = rememberLauncherForActivityResult(OpenFolder()) { uri ->
        if (uri != null) try {
            keepFolderAccess(context, uri)
            settings.screenshotFolder = uri
            folder = uri
            error = null
        } catch (_: Exception) {
            error = "SIPCV could not keep access to that folder. Choose another one."
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Settings", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = close) { Text("Main Menu") }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Video", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Keep video live (drop late frames)")
                    Text("Drop late frames, and reconnect when the picture falls behind real time. " +
                        "Turn off for smoother but possibly delayed video.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(keepLive, { keepLive = it; settings.keepLive = it })
            }
            if (keepLive) {
                Picker("Catch up when behind by · $maxLag s", AppSettings.LAG_CHOICES, { "$it seconds" }) {
                    maxLag = it
                    settings.maxLagSeconds = it
                }
            }
            Picker("Video buffer · $bufferMs ms", AppSettings.BUFFER_CHOICES, { "$it ms" }) {
                bufferMs = it
                settings.bufferMs = it
            }
            Text("A smaller buffer shows a more current picture. Raise it if video stutters on a weak network.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)

            HorizontalDivider()
            Text("Screenshots", style = MaterialTheme.typography.titleMedium)
            val picked = folder
            if (picked != null) {
                Text("Saving to: ${folderLabel(picked)}")
                OutlinedButton(onClick = {
                    settings.screenshotFolder = null
                    folder = null
                }) { Text("Use storage and folder choices instead") }
            } else if (storages.isEmpty()) {
                Text("This Android version needs a folder chosen before screenshots can be saved.",
                    color = MaterialTheme.colorScheme.error)
            } else {
                val path = listOf(dir, cleanFolderName(subfolder)).filter { it.isNotEmpty() }.joinToString("/")
                Text("Saving to: ${storageLabel(context, volume)}/$path")
                if (volume !in storages) Text("That storage is not available now. Choose another.",
                    color = MaterialTheme.colorScheme.error)
                Picker("Storage · ${storageLabel(context, volume)}", storages, { storageLabel(context, it) }) {
                    volume = it
                    settings.saveVolume = it
                }
                Picker("Folder · $dir", AppSettings.DIR_CHOICES, { it }) {
                    dir = it
                    settings.saveDir = it
                }
                OutlinedTextField(subfolder, {
                    // Trimmed when saved, so spaces between words can still be typed.
                    subfolder = it.replace(Regex("[^A-Za-z0-9 ._-]+"), "_")
                    settings.saveSubfolder = it
                }, label = { Text("Subfolder (optional), e.g. SIPCV") }, singleLine = true)
            }
            OutlinedButton(onClick = { folderPicker.launch(null) }) { Text("Pick any other folder…") }
            Text("Android does not let the folder picker use the top of a storage or the Download " +
                "folder itself. Pick or create a folder inside them, e.g. DCIM/SIPCV.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.height(24.dp))
        }
    }
}
