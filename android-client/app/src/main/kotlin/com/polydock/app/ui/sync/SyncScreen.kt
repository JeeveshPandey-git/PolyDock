package com.polydock.app.ui.sync

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.polydock.app.ui.MainViewModel
import com.polydock.app.ui.Page
import com.polydock.app.ui.Panel
import com.polydock.app.ui.Screen
import com.polydock.sync.Transfer
import com.polydock.sync.TransferState
import java.util.Locale

@Composable
fun SyncScreen(model: MainViewModel) {
    val state by model.syncState.collectAsStateWithLifecycle()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) model.sendFiles(uris)
    }

    Page(title = "Clipboard & Files", onBack = { model.show(Screen.Status) }) {
        if (!state.attached) Text("Not connected.", color = MaterialTheme.colorScheme.error)
        state.notice?.let { Text(it) }

        Panel {
            Text("Clipboard", style = MaterialTheme.typography.titleMedium)
            if (state.attached && !state.clipboardEnabled) Text("Clipboard sync is off on the PC.")
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Sync while PolyDock is open")
                Switch(checked = model.autoClipboard, onCheckedChange = model::changeAutoClipboard)
            }
            Button(onClick = model::sendClipboard, enabled = state.clipboardEnabled, modifier = Modifier.fillMaxWidth()) {
                Text("Send Phone Clipboard to PC")
            }
            OutlinedButton(
                onClick = model.sync::copyLastFromPc,
                enabled = state.lastPcText != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Copy Last PC Clipboard")
            }
            state.lastText?.let {
                Text(
                    if (state.lastFromPc) "Latest, from the PC" else "Latest, from this phone",
                    style = MaterialTheme.typography.labelMedium,
                )
                Text(it.take(300), maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }

        Panel {
            Text("Files", style = MaterialTheme.typography.titleMedium)
            if (state.attached && !state.filesEnabled) Text("File transfer is off on the PC.")
            Button(
                onClick = { pick.launch(arrayOf("*/*")) },
                enabled = state.filesEnabled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Send files to PC")
            }
            Text("Files from the PC are saved in Downloads/PolyDock.", style = MaterialTheme.typography.bodySmall)
        }

        state.transfers.forEach { TransferCard(it, model) }
    }
}

@Composable
private fun TransferCard(transfer: Transfer, model: MainViewModel) {
    Panel {
        Text("${if (transfer.incoming) "From PC" else "To PC"}: ${transfer.name}")
        val fraction = if (transfer.size > 0) transfer.done.toFloat() / transfer.size else 0f
        val status = when (transfer.state) {
            TransferState.OFFERED -> if (transfer.incoming) "Waiting for you" else "Waiting for the PC"
            TransferState.TRANSFERRING -> "${(fraction * 100).toInt()}% of ${size(transfer.size)}"
            TransferState.COMPLETED -> "Done, ${size(transfer.size)}"
            else -> transfer.reason ?: "Stopped"
        }
        Text(status, style = MaterialTheme.typography.bodySmall)
        if (!transfer.isActive) return@Panel
        if (transfer.state == TransferState.TRANSFERRING) {
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (transfer.incoming && transfer.state == TransferState.OFFERED) {
                Button(onClick = { model.sync.accept(transfer.id) }) { Text("Accept") }
                OutlinedButton(onClick = { model.sync.reject(transfer.id) }) { Text("Decline") }
            } else {
                OutlinedButton(onClick = { model.sync.cancel(transfer.id) }) { Text("Cancel") }
            }
        }
    }
}

/** Asks about a file from the PC, whichever screen is showing. */
@Composable
fun IncomingFileDialog(model: MainViewModel) {
    val state by model.syncState.collectAsStateWithLifecycle()
    val offer = state.transfers.lastOrNull { it.incoming && it.state == TransferState.OFFERED } ?: return
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Receive a file from the PC?") },
        text = { Text("${offer.name}\n${size(offer.size)}") },
        confirmButton = { TextButton(onClick = { model.sync.accept(offer.id) }) { Text("Accept") } },
        dismissButton = { TextButton(onClick = { model.sync.reject(offer.id) }) { Text("Decline") } },
    )
}

private fun size(bytes: Long) = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f MB", bytes / 1048576.0)
    else -> String.format(Locale.getDefault(), "%.2f GB", bytes / 1073741824.0)
}
