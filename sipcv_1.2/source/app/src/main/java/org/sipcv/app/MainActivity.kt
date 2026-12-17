package org.sipcv.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val store = CameraStore(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { CameraApp(store, ::finishAndRemoveTask) }
            }
        }
    }
}

@Composable
private fun CameraApp(store: CameraStore, quit: () -> Unit) {
    var catalog by remember { mutableStateOf<Catalog?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadAttempt by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var importStatus by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var showHelp by rememberSaveable { mutableStateOf(false) }
    var showManagement by rememberSaveable { mutableStateOf(false) }
    var showMassDelete by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var viewerId by rememberSaveable { mutableStateOf<String?>(null) }
    var cameraEditor by remember { mutableStateOf<Camera?>(null) }
    var locationEditor by remember { mutableStateOf<Location?>(null) }
    var deletion by remember { mutableStateOf<Removal?>(null) }
    var collapsed by rememberSaveable { mutableStateOf(listOf<String>()) }
    // Main menu groups that are open. Empty at start, so every location starts collapsed.
    var openGroups by rememberSaveable { mutableStateOf(listOf<String>()) }

    LaunchedEffect(store, loadAttempt) {
        catalog = withContext(Dispatchers.IO) { runCatching { store.load() }.getOrNull() }
        loading = false
    }
    if (loading) {
        Column(
            Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(painterResource(R.drawable.sipcv_logo), contentDescription = null,
                modifier = Modifier.size(168.dp))
            Text("Starting…", color = Color.White, style = MaterialTheme.typography.titleMedium)
        }
        return
    }

    val current = catalog
    if (current == null) {
        Column(Modifier.safeDrawingPadding().padding(20.dp)) {
            Text("Could not read the camera configuration", style = MaterialTheme.typography.headlineSmall)
            Text("Check the configuration and try again.")
            Button(onClick = {
                loading = true
                loadAttempt++
            }) { Text("Retry") }
        }
        return
    }

    fun save(next: Catalog): Boolean = try {
        store.save(next)
        catalog = next
        true
    } catch (_: Exception) {
        message = "Could not save the camera configuration."
        false
    }

    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    // Shared by file import and QR scanning: read entries, then merge them into the catalog.
    fun runImport(source: String, unreadable: String, read: () -> List<ImportedCamera>) {
        scope.launch {
            importing = true
            message = null
            importStatus = null
            try {
                val entries = withContext(Dispatchers.IO) { read() }
                val existing = catalog ?: return@launch
                val updated = existing.withImportedCameras(entries, store)
                val added = updated.cameras.size - existing.cameras.size
                val edited = existing.cameras.indices.count {
                    existing.cameras[it] != updated.cameras[it]
                }
                if (updated == existing || save(updated)) {
                    importStatus = when {
                        entries.isEmpty() -> "The $source contains no camera entries."
                        added == 0 && edited == 0 -> "All cameras in the $source already exist."
                        edited == 0 -> "Cameras added: $added."
                        added == 0 -> "Cameras updated: $edited."
                        else -> "Cameras added: $added. Cameras updated: $edited."
                    }
                }
            } catch (error: CameraImportError) {
                message = error.message
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                message = unreadable
            } finally {
                importing = false
            }
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) runImport("file", "Could not read the selected camera file.") {
            val stream = resolver.openInputStream(uri) ?: error("File stream unavailable")
            stream.reader(Charsets.UTF_8).use(::parseCameraImport)
        }
    }
    val qrScanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (contents != null) runImport("QR code", "Could not read the QR code.") { parseCameraQr(contents) }
    }

    fun openMainMenu() {
        viewerId = null
        showMassDelete = false
        showManagement = false
        showSettings = false
        message = null
    }

    val viewing = current.cameras.firstOrNull { it.id == viewerId }
    if (viewing != null) {
        CameraViewer(viewing,
            current.locations.firstOrNull { it.id == viewing.location }?.name.orEmpty(),
            store, close = { viewerId = null }, mainMenu = ::openMainMenu)
        return
    }

    if (showSettings) {
        SettingsPage(close = ::openMainMenu)
        return
    }

    if (showMassDelete) {
        MassDeletePage(
            catalog = current,
            error = message,
            close = { showMassDelete = false; message = null },
            delete = { cameraIds ->
                message = null
                save(current.withoutSelection(cameraIds, emptySet()))
            },
            mainMenu = ::openMainMenu
        )
        return
    }

    fun deleteCamera(camera: Camera) {
        deletion = Removal(camera.name) {
            save((catalog ?: current).withoutSelection(setOf(camera.id), emptySet()))
        }
    }

    BackHandler(enabled = showManagement, onBack = ::openMainMenu)
    if (!showManagement) {
        CameraHome(
            catalog = current,
            openGroups = openGroups,
            toggleGroup = { group ->
                openGroups = if (group in openGroups) openGroups - group else openGroups + group
            },
            open = { viewerId = it.id },
            manage = { showManagement = true },
            help = { showHelp = true },
            settings = { showSettings = true },
            quit = quit
        )
    } else Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("Add/Edit", Modifier.weight(1f),
                style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = ::openMainMenu) { Text("Main Menu") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { locationEditor = Location(newId(), "") }) { Text("Add location") }
            OutlinedButton(onClick = { cameraEditor = newCamera("") }) { Text("Add camera") }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(enabled = !importing, onClick = { filePicker.launch("text/plain") }) {
                Text(if (importing) "Importing…" else "Import sipcv.txt")
            }
            TextButton(enabled = !importing, onClick = {
                qrScanner.launch(ScanOptions()
                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setPrompt("Point the camera at a SIPCV camera QR code")
                    .setBeepEnabled(false)
                    .setOrientationLocked(false))
            }) { Text("Scan QR") }
            TextButton(onClick = { showHelp = true }) { Text("Help") }
            Spacer(Modifier.weight(1f))
            TextButton(enabled = !importing, onClick = {
                message = null
                showMassDelete = true
            }) { Text("Mass delete") }
        }
        importStatus?.let { Text(it, Modifier.padding(vertical = 4.dp)) }
        if (message != null) {
            Text(message.orEmpty(), color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(vertical = 8.dp))
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (current.locations.isEmpty() && current.cameras.isEmpty()) item {
                Text("No cameras yet.")
            }
            items(current.cameras.filter { it.location.isEmpty() }, key = { it.id }) { camera ->
                Card(Modifier.fillMaxWidth()) {
                    CameraRow(camera, { viewerId = camera.id }, { cameraEditor = camera }, { deleteCamera(camera) })
                }
            }
            items(current.locations, key = { it.id }) { location ->
                val cameras = current.cameras.filter { it.location == location.id }
                val expanded = location.id !in collapsed
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        TextButton(modifier = Modifier.weight(1f), onClick = {
                            collapsed = if (expanded) collapsed + location.id else collapsed - location.id
                        }) {
                            Text("${if (expanded) "▾" else "▸"} ${location.name} (${cameras.size})")
                        }
                        ActionMenu(listOf(
                            "Add camera" to { cameraEditor = newCamera(location.id) },
                            "Rename location" to { locationEditor = location },
                            "Delete location" to {
                                deletion = Removal(location.name, if (cameras.isEmpty()) null else
                                    "This also deletes all cameras in this location (${cameras.size}).") {
                                    save((catalog ?: current).withoutSelection(emptySet(), setOf(location.id)))
                                }
                            }
                        ))
                    }
                    if (expanded) {
                        if (cameras.isEmpty()) Text("No cameras", Modifier.padding(16.dp))
                        for (camera in cameras) {
                            HorizontalDivider()
                            CameraRow(camera, { viewerId = camera.id }, { cameraEditor = camera }, { deleteCamera(camera) })
                        }
                    }
                }
            }
        }
    }

    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text("SIPCV Help") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Save sipcv.txt in Downloads on your phone. If you create it on your computer, copy it to the phone’s Download folder.")
                    Text("In SIPCV, tap Import sipcv.txt, open Downloads in the file picker, and select the file. You can also pick it from another folder.")
                    Text("Use one camera per line. TYPE is ONVIF or RTSP.")
                    Text("TYPE,NAME,URL[:PORT][,USER[:PASS]][|LOCATION]", fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                    Text("Brackets indicate OPTIONAL parameters. Do not type the brackets.")
                    Text("An entry without a location appears in the main camera list.")
                    Text("Scan QR imports a QR code holding the same lines, or just a camera address such as rtsp://192.168.1.21/ch0.")
                    Text("In a camera view, tap Screenshot to save a picture of the video. Choose the save folder in Settings (default: Download).")
                    Text("Settings › Keep video live (on by default) drops late frames and reconnects when the picture falls behind, so PTZ moves show right away.")
                    Text("Once sipcv.txt has been imported, it’s a good idea to delete the file from your phone if it contains passwords. SIPCV has saved the camera credentials in encrypted storage, so the import file is no longer needed.")
                }
            },
            confirmButton = { TextButton(onClick = { showHelp = false }) { Text("Done") } }
        )
    }

    locationEditor?.let { location ->
        var name by remember(location.id) { mutableStateOf(location.name) }
        AlertDialog(onDismissRequest = { locationEditor = null },
            title = { Text(if (location.name.isEmpty()) "Add location" else "Rename location") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val updated = location.copy(name = name.trim())
                    val locations = if (current.locations.any { it.id == location.id })
                        current.locations.map { if (it.id == location.id) updated else it }
                    else current.locations + updated
                    if (save(current.copy(locations = locations))) {
                        message = null
                        locationEditor = null
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { locationEditor = null }) { Text("Cancel") } })
    }
    cameraEditor?.let { camera ->
        CameraEditor(camera, current.locations, store, onDismiss = { cameraEditor = null }) { updated ->
            val cameras = if (current.cameras.any { it.id == updated.id })
                current.cameras.map { if (it.id == updated.id) updated else it }
            else current.cameras + updated
            save(current.copy(cameras = cameras)).also { saved ->
                if (saved) {
                    collapsed = collapsed - updated.location
                    message = null
                    cameraEditor = null
                }
            }
        }
    }
    deletion?.let { removal ->
        AlertDialog(onDismissRequest = { deletion = null },
            title = { Text("Delete ${removal.name}?") },
            text = if (removal.detail == null) null else {
                { Text(removal.detail) }
            },
            confirmButton = {
                TextButton(onClick = {
                    message = null
                    removal.delete()
                    deletion = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deletion = null }) { Text("Cancel") } })
    }
}

@Composable
private fun CameraHome(
    catalog: Catalog,
    openGroups: List<String>,
    toggleGroup: (String) -> Unit,
    open: (Camera) -> Unit,
    manage: () -> Unit,
    help: () -> Unit,
    settings: () -> Unit,
    quit: () -> Unit
) {
    val camerasByLocation = catalog.cameras.groupBy { it.location }
    val groups = listOf("" to "No location") +
        catalog.locations.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            .map { it.id to it.name }
    val nameSize = remember { TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 13.sp, stepSize = 1.sp) }

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Simple IP Camera Viewer", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = quit) { Text("Quit") }
        }
        // ADD/EDIT at the left, Help in the middle, Settings at the far right.
        Box(Modifier.fillMaxWidth()) {
            Button(onClick = manage, modifier = Modifier.align(Alignment.CenterStart)) { Text("ADD/EDIT") }
            TextButton(onClick = help, modifier = Modifier.align(Alignment.Center)) { Text("Help") }
            TextButton(onClick = settings, modifier = Modifier.align(Alignment.CenterEnd)) { Text("Settings") }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (catalog.cameras.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Text("No cameras yet.")
            }
            for ((location, name) in groups) {
                val cameras = camerasByLocation[location].orEmpty()
                if (cameras.isEmpty()) continue
                val expanded = location in openGroups
                item(key = "location:$location", span = { GridItemSpan(maxLineSpan) }) {
                    LocationButton(name, cameras.size, expanded) { toggleGroup(location) }
                }
                if (expanded) gridItems(cameras.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }), key = { it.id }) { camera ->
                    val host = remember(camera.address) {
                        runCatching { URI(camera.address).host?.removeSurrounding("[", "]") }.getOrNull()
                    }
                    OutlinedButton(
                        onClick = { open(camera) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            BasicText(
                                camera.name,
                                style = MaterialTheme.typography.labelMedium.copy(color = LocalContentColor.current),
                                autoSize = nameSize,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (host != null) Text(
                                host,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.MiddleEllipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

/** A location heading on the main menu: highlighted while its cameras are shown. */
@Composable
private fun LocationButton(name: String, count: Int, expanded: Boolean, toggle: () -> Unit) {
    val modifier = Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 48.dp)
    val content: @Composable RowScope.() -> Unit = {
        Text(if (expanded) "▾" else "▸", Modifier.width(24.dp), style = MaterialTheme.typography.titleMedium)
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("$count", style = MaterialTheme.typography.labelLarge)
    }
    if (expanded) Button(onClick = toggle, modifier = modifier, content = content)
    else OutlinedButton(onClick = toggle, modifier = modifier, content = content)
}

private class Removal(val name: String, val detail: String? = null, val delete: () -> Unit)
private fun newCamera(location: String) = Camera(newId(), location, "", CameraType.RTSP, "")

private fun Catalog.withoutSelection(cameraIds: Set<String>, locationIds: Set<String>) = copy(
    locations = locations.filterNot { it.id in locationIds },
    cameras = cameras.filterNot { it.id in cameraIds || it.location in locationIds }
)

@Composable
private fun MassDeletePage(
    catalog: Catalog,
    error: String?,
    close: () -> Unit,
    delete: (Set<String>) -> Boolean,
    mainMenu: () -> Unit
) {
    var cameraIds by rememberSaveable { mutableStateOf(listOf<String>()) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val cameraCount = catalog.cameras.count { it.id in cameraIds }
    val camerasByLocation = catalog.cameras.groupBy { it.location }
    val groups = listOf("" to "No location") + catalog.locations.map { it.id to it.name }
    BackHandler(onBack = close)

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(onClick = close) { Text("Back") }
            Text("Mass delete", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = mainMenu) { Text("Main Menu") }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
            for ((location, name) in groups) {
                val cameras = camerasByLocation[location].orEmpty()
                if (cameras.isEmpty()) continue
                item(key = "location:$location") {
                    Text(name, Modifier.padding(top = 12.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.titleMedium)
                }
                items(cameras, key = { it.id }) { camera ->
                    DeleteSelectionRow(camera.name, camera.id in cameraIds) { checked ->
                        cameraIds = if (checked) cameraIds + camera.id else cameraIds - camera.id
                    }
                }
            }
            if (catalog.cameras.isEmpty()) item { Text("No cameras to delete.") }
        }
        Button(
            onClick = { confirm = true },
            enabled = cameraCount > 0,
            modifier = Modifier.align(androidx.compose.ui.Alignment.End).padding(vertical = 8.dp)
        ) { Text("Delete selected") }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete selected cameras?") },
            text = {
                val cameraLabel = if (cameraCount == 1) "camera" else "cameras"
                Text("This will delete $cameraCount $cameraLabel.")
            },
            confirmButton = {
                TextButton(onClick = {
                    if (delete(cameraIds.toSet())) {
                        cameraIds = emptyList()
                    }
                    confirm = false
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun DeleteSelectionRow(
    label: String,
    checked: Boolean,
    toggle: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, role = Role.Checkbox, onValueChange = toggle)
            .padding(horizontal = 8.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Checkbox(checked, onCheckedChange = null)
        Text(label)
    }
}

@Composable
private fun CameraRow(camera: Camera, open: () -> Unit, edit: () -> Unit, delete: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        TextButton(modifier = Modifier.weight(1f), onClick = open) {
            Column(Modifier.fillMaxWidth()) {
                Text(camera.name)
                Text(camera.type.name, style = MaterialTheme.typography.labelSmall)
            }
        }
        ActionMenu(listOf("Edit or move camera" to edit, "Delete camera" to delete))
    }
}

@Composable
private fun ActionMenu(actions: List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("Options") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            actions.forEach { (label, action) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; action() })
            }
        }
    }
}

@Composable
private fun CameraEditor(
    camera: Camera,
    locations: List<Location>,
    store: CameraStore,
    onDismiss: () -> Unit,
    onSave: (Camera) -> Boolean
) {
    val previous = remember(camera.id) { runCatching { store.credentials(camera) }.getOrNull() }
    var name by remember { mutableStateOf(camera.name) }
    var address by remember { mutableStateOf(camera.address) }
    var location by remember { mutableStateOf(camera.location) }
    var type by remember { mutableStateOf(camera.type) }
    var user by remember { mutableStateOf(previous?.user.orEmpty()) }
    var password by remember { mutableStateOf(previous?.password.orEmpty()) }
    var error by remember { mutableStateOf(
        if (previous == null) "Could not unlock saved credentials. Re-enter them before saving." else null
    ) }
    AlertDialog(onDismissRequest = onDismiss,
        modifier = Modifier.imePadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        title = { Text(if (camera.name.isEmpty()) "Add camera" else "Edit camera") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name (defaults to IP or hostname)") },
                    singleLine = true)
                val destinations = listOf(Location("", "No location")) + locations
                Picker("Location · ${destinations.first { it.id == location }.name}", destinations,
                    { it.name }, { location = it.id })
                Picker("Type · ${type.name}", CameraType.entries, { it.name }, { type = it })
                OutlinedTextField(address, { address = it }, label = {
                    Text(when (type) {
                        CameraType.RTSP -> "RTSP URL"
                        CameraType.ONVIF -> "Camera address or ONVIF URL"
                        CameraType.HTML -> "HTTP or HTTPS URL"
                    })
                }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    visualTransformation = if (address.contains('@')) PasswordVisualTransformation()
                        else androidx.compose.ui.text.input.VisualTransformation.None)
                if (type != CameraType.RTSP) Text("HTTP accepts private or loopback IP addresses.")
                OutlinedTextField(user, { user = it }, label = { Text("Username (optional)") }, singleLine = true)
                OutlinedTextField(password, { password = it }, label = { Text("Password (optional)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.height(72.dp))
            }
        },
        confirmButton = {
            TextButton(enabled = address.isNotBlank(), onClick = {
                val uri = runCatching { cameraUri(type, address) }.getOrNull()
                if (uri == null) {
                    error = "Enter a valid ${type.name} address. For HTTP, use a local IP address."
                    return@TextButton
                }
                try {
                    val entered = Credentials(user, password)
                    val embedded = credentialsFrom(uri)
                    val credentials = if (embedded.present) embedded else entered
                    val secret = if (previous != null && previous.user == credentials.user && previous.password == credentials.password)
                        camera.secret else store.storeCredentials(credentials)
                    val displayName = name.trim().ifEmpty { uri.host.removeSurrounding("[", "]") }
                    val updated = camera.copy(location = location, name = displayName, type = type,
                        address = withoutUserInfo(uri).toASCIIString(), secret = secret)
                    if (!onSave(updated)) error = "Could not save the camera configuration."
                } catch (_: Exception) {
                    error = "Could not save the camera credentials."
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
internal fun <T> Picker(label: String, choices: List<T>, name: (T) -> String, select: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(label) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { choice ->
                DropdownMenuItem(text = { Text(name(choice)) }, onClick = { open = false; select(choice) })
            }
        }
    }
}
