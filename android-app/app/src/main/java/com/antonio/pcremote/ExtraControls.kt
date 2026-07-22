package com.antonio.pcremote

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private typealias Settings = () -> RemoteSettings
private typealias Status = (String, Boolean) -> Unit

@Composable
fun TouchpadSection(remoteClient: RemoteClient, settings: Settings, scope: CoroutineScope, onStatus: Status) {
    var dragHeld by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp)
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDrag = { change, dragAmount ->
                            change.consume()
                            scope.launch {
                                remoteClient.postJson(
                                    settings(),
                                    "/mouse/move",
                                    JSONObject().put("dx", dragAmount.x.toInt()).put("dy", dragAmount.y.toInt()),
                                )
                            }
                        },
                    )
                },
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Icon(
                    Icons.Filled.TouchApp,
                    contentDescription = "Drag to move the pointer",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.height(36.dp),
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            FilledTonalButton(
                modifier = Modifier.weight(1f),
                onClick = {
                    scope.launch {
                        remoteClient.postJson(settings(), "/mouse/click", JSONObject().put("button", "left"))
                            .fold(onSuccess = { onStatus("Left click", false) }, onFailure = { onStatus(it.message ?: "Failed", true) })
                    }
                },
            ) { Text("Left") }
            FilledTonalButton(
                modifier = Modifier.weight(1f),
                onClick = {
                    scope.launch {
                        remoteClient.postJson(settings(), "/mouse/click", JSONObject().put("button", "right"))
                            .fold(onSuccess = { onStatus("Right click", false) }, onFailure = { onStatus(it.message ?: "Failed", true) })
                    }
                },
            ) { Text("Right") }
            FilledTonalButton(
                modifier = Modifier.weight(1f),
                onClick = {
                    scope.launch {
                        remoteClient.postJson(settings(), "/mouse/click", JSONObject().put("button", "left").put("double", true))
                            .fold(onSuccess = { onStatus("Double click", false) }, onFailure = { onStatus(it.message ?: "Failed", true) })
                    }
                },
            ) { Text("Double") }
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            dragHeld = true
                            scope.launch { remoteClient.postJson(settings(), "/mouse/drag/start", null) }
                            tryAwaitRelease()
                            dragHeld = false
                            scope.launch { remoteClient.postJson(settings(), "/mouse/drag/end", null) }
                        },
                    )
                },
            shape = MaterialTheme.shapes.medium,
            color = if (dragHeld) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
            contentColor = if (dragHeld) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Text(if (dragHeld) "Dragging — move on the pad above" else "Hold, then drag on the pad above")
            }
        }
    }
}

@Composable
fun ClipboardSection(remoteClient: RemoteClient, settings: Settings, scope: CoroutineScope, onStatus: Status) {
    val context = LocalContext.current
    val clipboardManager = remember { context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
    var text by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Clipboard content") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 4,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            FilledTonalButton(
                modifier = Modifier.weight(1f),
                onClick = {
                    scope.launch {
                        remoteClient.getJson(settings(), "/clipboard").fold(
                            onSuccess = { json ->
                                text = json.optString("text", "")
                                clipboardManager.setPrimaryClip(ClipData.newPlainText("PC clipboard", text))
                                onStatus("Fetched PC clipboard", false)
                            },
                            onFailure = { onStatus(it.message ?: "Failed", true) },
                        )
                    }
                },
            ) { Text("Get from PC") }
            FilledTonalButton(
                modifier = Modifier.weight(1f),
                onClick = {
                    scope.launch {
                        remoteClient.postJson(settings(), "/clipboard", JSONObject().put("text", text)).fold(
                            onSuccess = { onStatus("Sent to PC clipboard", false) },
                            onFailure = { onStatus(it.message ?: "Failed", true) },
                        )
                    }
                },
            ) { Text("Send to PC") }
        }
    }
}

@Composable
fun WindowsSection(remoteClient: RemoteClient, settings: Settings, scope: CoroutineScope, onStatus: Status) {
    var windows by remember { mutableStateOf(listOf<Pair<String, Int>>()) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                scope.launch {
                    remoteClient.getJson(settings(), "/windows").fold(
                        onSuccess = { json ->
                            val arr = json.optJSONArray("windows") ?: JSONArray()
                            windows = (0 until arr.length()).map {
                                val obj = arr.getJSONObject(it)
                                obj.getString("title") to obj.getInt("hwnd")
                            }
                        },
                        onFailure = { onStatus(it.message ?: "Failed", true) },
                    )
                }
            },
        ) { Text(if (windows.isEmpty()) "Load open windows" else "Refresh (${windows.size})") }

        windows.forEach { (title, hwnd) ->
            Surface(
                onClick = {
                    scope.launch {
                        remoteClient.postJson(settings(), "/windows/focus", JSONObject().put("hwnd", hwnd)).fold(
                            onSuccess = { onStatus("Switched to $title", false) },
                            onFailure = { onStatus(it.message ?: "Failed", true) },
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surface,
            ) {
                Text(
                    title,
                    modifier = Modifier.padding(vertical = 10.dp, horizontal = 12.dp),
                    maxLines = 1,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
fun LaunchSection(remoteClient: RemoteClient, settings: Settings, scope: CoroutineScope, onStatus: Status) {
    var targets by remember { mutableStateOf(listOf<String>()) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FilledTonalButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                scope.launch {
                    remoteClient.getJson(settings(), "/launch").fold(
                        onSuccess = { json ->
                            val arr = json.optJSONArray("targets") ?: JSONArray()
                            targets = (0 until arr.length()).map { arr.getString(it) }
                        },
                        onFailure = { onStatus(it.message ?: "Failed", true) },
                    )
                }
            },
        ) { Text(if (targets.isEmpty()) "Load launch targets" else "Refresh (${targets.size})") }

        if (targets.isNotEmpty()) {
            TileGrid(
                targets.map { name ->
                    Tile(Icons.Filled.RocketLaunch, name.replaceFirstChar { it.uppercase() }) {
                        scope.launch {
                            remoteClient.postJson(settings(), "/launch/$name", null).fold(
                                onSuccess = { onStatus("Launched $name", false) },
                                onFailure = { onStatus(it.message ?: "Failed", true) },
                            )
                        }
                    }
                },
            )
        }
    }
}

@Composable
fun TypeTextSection(remoteClient: RemoteClient, settings: Settings, scope: CoroutineScope, onStatus: Status) {
    var text by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Text to type on the PC") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 5,
        )
        FilledTonalButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                scope.launch {
                    remoteClient.postJson(settings(), "/type", JSONObject().put("text", text)).fold(
                        onSuccess = { onStatus("Typed on PC", false); text = "" },
                        onFailure = { onStatus(it.message ?: "Failed", true) },
                    )
                }
            },
        ) { Text("Type on PC") }
    }
}

@Composable
fun ScreenSection(remoteClient: RemoteClient, settings: Settings, scope: CoroutineScope, onStatus: Status) {
    var bitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var loading by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Captured on demand only, shown here, never saved to your phone or the PC.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FilledTonalButton(
            modifier = Modifier.fillMaxWidth(),
            enabled = !loading,
            onClick = {
                loading = true
                scope.launch {
                    remoteClient.getBytes(settings(), "/screen").fold(
                        onSuccess = { bytes ->
                            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            if (decoded != null) {
                                bitmap = decoded
                                onStatus("Screen captured", false)
                            } else {
                                onStatus("Could not decode image", true)
                            }
                        },
                        onFailure = { onStatus(it.message ?: "Failed", true) },
                    )
                    loading = false
                }
            },
        ) { Text(if (loading) "Capturing…" else "Capture PC screen") }

        bitmap?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "PC screen capture",
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp)),
            )
        }
    }
}
