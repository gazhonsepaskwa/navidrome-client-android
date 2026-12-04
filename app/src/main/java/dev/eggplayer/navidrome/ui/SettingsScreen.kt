package dev.eggplayer.navidrome.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import dev.eggplayer.navidrome.R
import dev.eggplayer.navidrome.data.Server
import dev.eggplayer.navidrome.data.StreamQuality
import dev.eggplayer.navidrome.data.ThemeMode
import dev.eggplayer.navidrome.data.DEFAULT_YOUTUBE_AUDIO_RESOLVER
import dev.eggplayer.navidrome.data.youtubeResolverUrl
import java.text.DateFormat
import java.util.Date

@Composable
fun ConnectionScreen(model: EggPlayerModel, previous: Server?, onBack: (() -> Unit)? = null, onSaved: () -> Unit) {
    var address by rememberSaveable { mutableStateOf(previous?.url?.toString()?.trimEnd('/').orEmpty()) }
    var name by rememberSaveable { mutableStateOf(previous?.user.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var chooseTheme by remember { mutableStateOf(false) }
    val busy by model.connecting.collectAsStateWithLifecycle()
    val error by model.connectionError.collectAsStateWithLifecycle()
    val prefs by model.preferences.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val connect: () -> Unit = {
        focus.clearFocus()
        model.connect(address, name, password.ifEmpty {
            previous?.let { saved ->
                saved.password.takeIf {
                    name.trim() == saved.user && address.trim().trimEnd('/') == saved.url.toString().trimEnd('/')
                }
            }.orEmpty()
        }, onSaved)
    }
    LaunchedEffect(Unit) { model.clearConnectionError() }
    FullScreen(Modifier.imePadding()) {
        if (onBack != null) ScreenHeader("Server connection", onBack)
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 500.dp).fillMaxWidth().padding(horizontal = ScreenSide, vertical = 23.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (previous == null) {
                    Surface(shape = RoundedCornerShape(25.dp), color = colors.surfaceContainer,
                        border = if (LocalInk.current) BorderStroke(1.dp, colors.outline) else null) {
                        Box(Modifier.fillMaxWidth().height(174.dp)) {
                            val ink = LocalInk.current
                            if (!ink) Canvas(Modifier.matchParentSize()) {
                                val center = Offset(size.width * .91f, size.height * .62f)
                                repeat(11) { index ->
                                    drawCircle(colors.primary.copy(alpha = .18f - index * .009f),
                                        radius = (index + 1) * size.height / 12f,
                                        center = center, style = Stroke(1.2.dp.toPx()))
                                }
                            }
                            Column(Modifier.align(Alignment.CenterStart).padding(21.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                EggPlayerMark(Modifier.size(38.dp))
                                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.displayLarge)
                            }
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Text("Connect to Navidrome", style = MaterialTheme.typography.headlineMedium)
                    Text("Enter your server address and Navidrome credentials.", color = colors.onSurfaceVariant)
                }
                OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text("Server URL") },
                    placeholder = { Text("https://music.example.org") }, singleLine = true, enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next))
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Username") },
                    singleLine = true, enabled = !busy, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Password") },
                    singleLine = true, enabled = !busy, isError = error != null,
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (!busy) connect() }),
                    trailingIcon = {
                        IconButton({ show = !show }) {
                            Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                if (show) "Hide password" else "Show password")
                        }
                    })
                error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodyMedium) }
                Button(connect, Modifier.fillMaxWidth().height(53.dp), enabled = !busy) {
                    Text(if (busy) "Connecting…" else if (previous == null) "Connect" else "Save connection")
                }
                if (previous == null) TextButton({ chooseTheme = true }, Modifier.align(Alignment.CenterHorizontally)) {
                    Text("Appearance")
                }
            }
        }
    }
    if (chooseTheme) AlertDialog(
        onDismissRequest = { chooseTheme = false },
        title = { Text("Appearance") },
        text = { ThemeChoices(prefs.theme) { model.preferences(prefs.copy(theme = it)); chooseTheme = false } },
        confirmButton = { TextButton({ chooseTheme = false }) { Text("Done") } },
    )
}

@Composable
fun SettingsScreen(model: EggPlayerModel, server: Server, back: () -> Unit, edit: () -> Unit,
    requestNotifications: () -> Unit) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    var qualityOpen by remember { mutableStateOf(false) }
    var disconnect by remember { mutableStateOf(false) }
    var editResolver by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Settings", back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
            SectionHeader("Server", Modifier.padding(vertical = 13.dp))
            CatalogRow(server.url.host, server.user, null, Icons.Rounded.Dns, edit)
            TextButton({ disconnect = true }, Modifier.padding(horizontal = ScreenSide)) { Text("Disconnect") }
            OfflineLibrarySettings(model, server)
            HorizontalDivider(Modifier.padding(horizontal = ScreenSide, vertical = 10.dp))
            SectionHeader("Appearance", Modifier.padding(vertical = 10.dp))
            ThemeChoices(prefs.theme, Modifier.padding(horizontal = ScreenSide)) { model.preferences(prefs.copy(theme = it)) }
            HorizontalDivider(Modifier.padding(horizontal = ScreenSide, vertical = 10.dp))
            SectionHeader("Playback and downloads", Modifier.padding(vertical = 10.dp))
            Box(Modifier.padding(horizontal = ScreenSide)) {
                Row(Modifier.fillMaxWidth().clickable { qualityOpen = true }.padding(vertical = 15.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Streaming quality", Modifier.weight(1f))
                    Text(prefs.quality.label, color = MaterialTheme.colorScheme.primary)
                }
                DropdownMenu(qualityOpen, { qualityOpen = false }) {
                    StreamQuality.entries.forEach {
                        DropdownMenuItem({ Text(it.label) }, {
                            model.preferences(prefs.copy(quality = it))
                            qualityOpen = false
                        })
                    }
                }
            }
            SettingSwitch("Unmetered downloads only", "Wi-Fi or another unmetered network", prefs.wifiOnly) {
                model.preferences(prefs.copy(wifiOnly = it))
            }
            SettingSwitch("Scrobble to Navidrome", "Report plays automatically and sync offline listens later", prefs.scrobble) {
                model.preferences(prefs.copy(scrobble = it))
            }
            SettingSwitch("Autoplay", "Continue with related tracks after the queue ends", prefs.autoplay) {
                model.preferences(prefs.copy(autoplay = it))
            }
            HorizontalDivider(Modifier.padding(horizontal = ScreenSide, vertical = 10.dp))
            SectionHeader("Podcasts", Modifier.padding(vertical = 10.dp))
            SettingSwitch("Show podcasts", "Show in navigation and on Home", prefs.showPodcasts) {
                model.preferences(prefs.copy(showPodcasts = it))
            }
            if (prefs.showPodcasts) {
                SettingSwitch("New podcast episodes", "Notifications for followed RSS feeds and YouTube channels",
                    prefs.podcastNotifications) {
                    model.preferences(prefs.copy(podcastNotifications = it))
                    if (it) requestNotifications()
                }
                CatalogRow("YouTube audio resolver", prefs.youtubeAudioResolver ?: DEFAULT_YOUTUBE_AUDIO_RESOLVER,
                    null, Icons.Rounded.Podcasts) { editResolver = true }
            }
        }
    }
    if (editResolver) {
        var address by rememberSaveable { mutableStateOf(prefs.youtubeAudioResolver.orEmpty()) }
        val valid = address.isBlank() || youtubeResolverUrl(address) != null
        AlertDialog(onDismissRequest = { editResolver = false }, title = { Text("YouTube audio resolver") },
            text = {
                OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Invidious server URL") }, isError = !valid,
                    placeholder = { Text(DEFAULT_YOUTUBE_AUDIO_RESOLVER) },
                    supportingText = { Text(if (valid) "Leave blank to use the default server." else "Enter an HTTP or HTTPS server URL.") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            },
            dismissButton = { TextButton({ editResolver = false }) { Text("Cancel") } },
            confirmButton = {
                TextButton({
                    model.preferences(prefs.copy(youtubeAudioResolver = address.trim().ifEmpty { null }))
                    editResolver = false
                }, enabled = valid) { Text("Save") }
            })
    }
    if (disconnect) AlertDialog(onDismissRequest = { disconnect = false },
        title = { Text("Disconnect from ${server.url.host}?") },
        text = { Text("Reconnect with the same address and username to access your saved queue and downloads.") },
        dismissButton = { TextButton({ disconnect = false }) { Text("Cancel") } },
        confirmButton = { TextButton({ disconnect = false; model.disconnect() }) { Text("Disconnect") } })
}

@Composable
private fun OfflineLibrarySettings(model: EggPlayerModel, server: Server) {
    val catalog = model.graph.catalog
    val jobs by remember(server.key) { catalog.work(server) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val revision = LocalCatalogRevision.current
    val syncedAt by produceState<Long?>(null, server.key, revision) { value = catalog.syncedAt(server) }
    val lastSync = syncedAt
    val online = LocalPlaybackAvailability.current.online
    val status = when {
        jobs.any { it.state == WorkInfo.State.RUNNING } -> "Syncing library metadata…"
        !online && lastSync != null -> "Library saved on this device"
        !online -> "Connect to save your library"
        jobs.any { !it.state.isFinished } -> "Waiting to sync library metadata"
        lastSync == null -> "Save your library for offline browsing and search"
        else -> "Last synced ${DateFormat.getDateTimeInstance().format(Date(lastSync))}"
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = ScreenSide, vertical = 6.dp)) {
        Text("Offline library", style = MaterialTheme.typography.titleMedium)
        Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton({ model.syncOfflineLibrary(server) }, enabled = online && jobs.none { it.state == WorkInfo.State.RUNNING }) {
            Text("Sync now")
        }
    }
}

@Composable
private fun ThemeChoices(current: ThemeMode, modifier: Modifier = Modifier, select: (ThemeMode) -> Unit) {
    Column(modifier.selectableGroup()) {
        ThemeMode.entries.forEach { theme ->
            Row(Modifier.fillMaxWidth().selectable(theme == current, role = Role.RadioButton, onClick = { select(theme) })
                .padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RadioButton(theme == current, null)
                TextRows(theme.label, theme.description)
            }
        }
    }
}

@Composable
private fun SettingSwitch(title: String, subtitle: String, checked: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = ScreenSide, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        TextRows(title, subtitle, Modifier.weight(1f))
        Switch(checked, set)
    }
}
