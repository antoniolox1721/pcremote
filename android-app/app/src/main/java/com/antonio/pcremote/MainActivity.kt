package com.antonio.pcremote

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Window
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PCRemoteTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    PCRemoteScreen(
                        settingsStore = SettingsStore(applicationContext),
                        remoteClient = RemoteClient(),
                    )
                }
            }
        }
    }
}

private enum class SendState { IDLE, SENDING, OK, ERROR }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PCRemoteScreen(settingsStore: SettingsStore, remoteClient: RemoteClient) {
    val scope = rememberCoroutineScope()

    val defaults = remember { RemoteSettings() }
    var host by remember { mutableStateOf(defaults.host) }
    var port by remember { mutableStateOf(defaults.port) }
    var token by remember { mutableStateOf(defaults.token) }

    var settingsExpanded by remember { mutableStateOf(false) }
    var keyboardExpanded by remember { mutableStateOf(false) }
    var browserExpanded by remember { mutableStateOf(false) }
    var systemExpanded by remember { mutableStateOf(false) }
    var entertainmentExpanded by remember { mutableStateOf(false) }
    var screenExpanded by remember { mutableStateOf(false) }
    var touchpadExpanded by remember { mutableStateOf(false) }
    var clipboardExpanded by remember { mutableStateOf(false) }
    var windowsExpanded by remember { mutableStateOf(false) }
    var launchExpanded by remember { mutableStateOf(false) }
    var typeTextExpanded by remember { mutableStateOf(false) }

    var sendState by remember { mutableStateOf(SendState.IDLE) }
    var statusMessage by remember { mutableStateOf("Ready") }
    var isPlaying by remember { mutableStateOf(false) }
    var volumeLevel by remember { mutableFloatStateOf(50f) }

    LaunchedEffect(Unit) {
        val saved = settingsStore.current()
        host = saved.host
        port = saved.port
        token = saved.token
        remoteClient.getJson(RemoteSettings(host, port, token), "/volume").onSuccess { json ->
            volumeLevel = json.optInt("level", 50).toFloat()
        }
    }

    fun currentSettings() = RemoteSettings(host = host, port = port, token = token)

    fun setStatus(message: String, isError: Boolean) {
        sendState = if (isError) SendState.ERROR else SendState.OK
        statusMessage = message
    }

    fun send(command: String, label: String) {
        scope.launch {
            sendState = SendState.SENDING
            statusMessage = "Sending $label…"
            val result = remoteClient.sendCommand(currentSettings(), command)
            result.fold(
                onSuccess = { setStatus("$label sent", false) },
                onFailure = { setStatus(it.message ?: "Failed to send $label", true) },
            )
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("PC Remote") },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(innerPadding)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            PlaybackHeroCard(
                statusMessage = statusMessage,
                statusColor = when (sendState) {
                    SendState.OK -> MaterialTheme.colorScheme.primary
                    SendState.ERROR -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                isPlaying = isPlaying,
                onRewind = { send("rewind", "Rewind 10s") },
                onPrev = { send("prev", "Previous") },
                onPlayPause = {
                    isPlaying = !isPlaying
                    send("playpause", "Play/Pause")
                },
                onNext = { send("next", "Next") },
                onForward = { send("forward", "Forward 10s") },
                onStop = { send("stop", "Stop") },
            )

            VolumeCard(
                level = volumeLevel,
                onLevelChange = { volumeLevel = it },
                onLevelChangeFinished = {
                    scope.launch {
                        remoteClient.postJson(currentSettings(), "/volume", JSONObject().put("level", volumeLevel.roundToInt()))
                            .fold(onSuccess = { setStatus("Volume set to ${volumeLevel.roundToInt()}", false) }, onFailure = { setStatus(it.message ?: "Failed", true) })
                    }
                },
                onVolumeDown = { send("voldown", "Volume down") },
                onMute = { send("mute", "Mute") },
                onVolumeUp = { send("volup", "Volume up") },
            )

            ExpandableCard(
                title = "Keyboard shortcuts",
                icon = Icons.Filled.SpaceBar,
                expanded = keyboardExpanded,
                onToggle = { keyboardExpanded = !keyboardExpanded },
            ) {
                TileGrid(
                    listOf(
                        Tile(null, "Esc") { send("escape", "Escape") },
                        Tile(Icons.AutoMirrored.Filled.KeyboardReturn, "Enter") { send("enter", "Enter") },
                        Tile(Icons.AutoMirrored.Filled.Backspace, "Backspc") { send("backspace", "Backspace") },
                        Tile(Icons.Filled.SpaceBar, "Space") { send("space", "Space") },
                        Tile(Icons.Filled.KeyboardArrowUp, "Up") { send("up", "Up") },
                        Tile(Icons.Filled.KeyboardArrowDown, "Down") { send("down", "Down") },
                    ),
                )
            }

            ExpandableCard(
                title = "Browser controls",
                icon = Icons.Filled.Fullscreen,
                expanded = browserExpanded,
                onToggle = { browserExpanded = !browserExpanded },
            ) {
                TileGrid(
                    listOf(
                        Tile(Icons.AutoMirrored.Filled.ArrowBack, "Back") { send("browserback", "Back") },
                        Tile(Icons.AutoMirrored.Filled.ArrowForward, "Forward") { send("browserforward", "Forward") },
                        Tile(Icons.Filled.Refresh, "Refresh") { send("browserrefresh", "Refresh") },
                        Tile(Icons.Filled.Add, "New tab") { send("newtab", "New tab") },
                        Tile(Icons.Filled.Close, "Close tab") { send("closetab", "Close tab") },
                        Tile(Icons.Filled.Fullscreen, "Fullscrn") { send("fullscreen", "Fullscreen") },
                    ),
                )
            }

            ExpandableCard(
                title = "System controls",
                icon = Icons.Filled.Lock,
                expanded = systemExpanded,
                onToggle = { systemExpanded = !systemExpanded },
            ) {
                TileGrid(
                    listOf(
                        Tile(Icons.Filled.Lock, "Lock") { send("lock", "Lock PC") },
                        Tile(Icons.Filled.Bedtime, "Sleep") { send("sleep", "Sleep") },
                        Tile(Icons.Filled.DesktopWindows, "Desktop") { send("showdesktop", "Show desktop") },
                        Tile(Icons.Filled.Apps, "Task view") { send("taskview", "Task view") },
                        Tile(Icons.Filled.Search, "Search") { send("search", "Search") },
                        Tile(Icons.Filled.PhotoCamera, "Screenshot") { send("screenshot", "Screenshot") },
                    ),
                )
            }

            ExpandableCard(
                title = "Entertainment",
                icon = Icons.Filled.EmojiEmotions,
                expanded = entertainmentExpanded,
                onToggle = { entertainmentExpanded = !entertainmentExpanded },
            ) {
                TileGrid(
                    listOf(
                        Tile(Icons.Filled.ClosedCaption, "Captions") { send("captions", "Captions") },
                        Tile(Icons.Filled.EmojiEmotions, "Emoji") { send("emojipicker", "Emoji picker") },
                    ),
                )
            }

            ExpandableCard(
                title = "PC screen",
                icon = Icons.AutoMirrored.Filled.ScreenShare,
                expanded = screenExpanded,
                onToggle = { screenExpanded = !screenExpanded },
            ) {
                ScreenSection(remoteClient, ::currentSettings, scope, ::setStatus)
            }

            ExpandableCard(
                title = "Touchpad",
                icon = Icons.Filled.TouchApp,
                expanded = touchpadExpanded,
                onToggle = { touchpadExpanded = !touchpadExpanded },
            ) {
                TouchpadSection(remoteClient, ::currentSettings, scope, ::setStatus)
            }

            ExpandableCard(
                title = "Clipboard",
                icon = Icons.Filled.ContentPaste,
                expanded = clipboardExpanded,
                onToggle = { clipboardExpanded = !clipboardExpanded },
            ) {
                ClipboardSection(remoteClient, ::currentSettings, scope, ::setStatus)
            }

            ExpandableCard(
                title = "Open windows",
                icon = Icons.Filled.Window,
                expanded = windowsExpanded,
                onToggle = { windowsExpanded = !windowsExpanded },
            ) {
                WindowsSection(remoteClient, ::currentSettings, scope, ::setStatus)
            }

            ExpandableCard(
                title = "Launch apps / folders",
                icon = Icons.Filled.RocketLaunch,
                expanded = launchExpanded,
                onToggle = { launchExpanded = !launchExpanded },
            ) {
                LaunchSection(remoteClient, ::currentSettings, scope, ::setStatus)
            }

            ExpandableCard(
                title = "Type text",
                icon = Icons.Filled.Keyboard,
                expanded = typeTextExpanded,
                onToggle = { typeTextExpanded = !typeTextExpanded },
            ) {
                TypeTextSection(remoteClient, ::currentSettings, scope, ::setStatus)
            }

            ExpandableCard(
                title = "Connection settings",
                icon = Icons.Filled.Tune,
                expanded = settingsExpanded,
                onToggle = { settingsExpanded = !settingsExpanded },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text("Relay host (Pi Tailscale IP)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = port,
                        onValueChange = { port = it },
                        label = { Text("Port") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text("Auth token") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FilledTonalButton(
                        onClick = { scope.launch { settingsStore.save(currentSettings()) } },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Save settings")
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaybackHeroCard(
    statusMessage: String,
    statusColor: Color,
    isPlaying: Boolean,
    onRewind: () -> Unit,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onForward: () -> Unit,
    onStop: () -> Unit,
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 3.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp, horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = statusMessage,
                style = MaterialTheme.typography.labelLarge,
                color = statusColor,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                FilledTonalIconButton(
                    onClick = onPrev,
                    modifier = Modifier.size(52.dp),
                ) {
                    Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous")
                }

                FilledIconButton(
                    onClick = onPlayPause,
                    modifier = Modifier.size(88.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = "Play/Pause",
                        modifier = Modifier.size(44.dp),
                    )
                }

                FilledTonalIconButton(
                    onClick = onNext,
                    modifier = Modifier.size(52.dp),
                ) {
                    Icon(Icons.Filled.SkipNext, contentDescription = "Next")
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                FilledTonalIconButton(onClick = onRewind) {
                    Icon(Icons.Filled.Replay10, contentDescription = "Rewind 10s")
                }
                FilledTonalIconButton(onClick = onStop) {
                    Icon(Icons.Filled.Stop, contentDescription = "Stop")
                }
                FilledTonalIconButton(onClick = onForward) {
                    Icon(Icons.Filled.Forward10, contentDescription = "Forward 10s")
                }
            }
        }
    }
}

@Composable
private fun VolumeCard(
    level: Float,
    onLevelChange: (Float) -> Unit,
    onLevelChangeFinished: () -> Unit,
    onVolumeDown: () -> Unit,
    onMute: () -> Unit,
    onVolumeUp: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.VolumeDown, contentDescription = null, modifier = Modifier.size(20.dp))
                Slider(
                    value = level,
                    onValueChange = onLevelChange,
                    onValueChangeFinished = onLevelChangeFinished,
                    valueRange = 0f..100f,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                Text("${level.roundToInt()}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 4.dp))
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                FilledTonalIconButton(onClick = onVolumeDown) {
                    Icon(Icons.AutoMirrored.Filled.VolumeDown, contentDescription = "Volume down")
                }
                FilledTonalIconButton(onClick = onMute) {
                    Icon(Icons.AutoMirrored.Filled.VolumeOff, contentDescription = "Mute")
                }
                FilledTonalIconButton(onClick = onVolumeUp) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = "Volume up")
                }
            }
        }
    }
}

@Composable
private fun ExpandableCard(
    title: String,
    icon: ImageVector,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(modifier = Modifier.padding(4.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(icon, contentDescription = null)
                    Text(title, style = MaterialTheme.typography.titleMedium)
                }
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 16.dp),
                ) {
                    content()
                }
            }
        }
    }
}

internal class Tile(val icon: ImageVector?, val label: String, val onClick: () -> Unit)

@Composable
internal fun TileGrid(tiles: List<Tile>, columns: Int = 4) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        tiles.chunked(columns).forEach { rowTiles ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                rowTiles.forEach { tile ->
                    CommandTile(
                        icon = tile.icon,
                        label = tile.label,
                        onClick = tile.onClick,
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(columns - rowTiles.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun CommandTile(
    icon: ImageVector?,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(60.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp))
            } else {
                Text(label, style = MaterialTheme.typography.labelLarge)
            }
            if (icon != null) {
                Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }
    }
}
