package com.polydock.app.ui.input

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.polydock.app.ui.MainViewModel
import com.polydock.app.ui.Page
import com.polydock.protocol.v1.PresentationAction
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
fun PresenterScreen(model: MainViewModel) {
    val input = model.input
    val peer = rememberPeerState(input)
    var delayed by rememberSaveable { mutableStateOf(false) }
    val send = rememberSender(delayed)
    fun command(action: PresentationAction) = send { input.presentation(action) }

    // A remote that locks itself mid-talk is no use.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    Page(title = "Presentation", onBack = model::back) {
        PeerNotice(peer)
        ElapsedTimer()
        Button(
            onClick = { command(PresentationAction.PRESENTATION_ACTION_NEXT) },
            modifier = Modifier.fillMaxWidth().height(160.dp),
        ) { Text("Next", style = MaterialTheme.typography.headlineMedium) }
        FilledTonalButton(
            onClick = { command(PresentationAction.PRESENTATION_ACTION_PREVIOUS) },
            modifier = Modifier.fillMaxWidth().height(96.dp),
        ) { Text("Previous", style = MaterialTheme.typography.titleLarge) }

        val pairs = listOf(
            listOf(
                "Start slideshow" to PresentationAction.PRESENTATION_ACTION_START,
                "End slideshow" to PresentationAction.PRESENTATION_ACTION_END,
            ),
            listOf(
                "Black screen" to PresentationAction.PRESENTATION_ACTION_BLACK_SCREEN,
                "White screen" to PresentationAction.PRESENTATION_ACTION_WHITE_SCREEN,
            ),
        )
        for (pair in pairs) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, action) in pair) {
                    FilledTonalButton(onClick = { command(action) }, modifier = Modifier.weight(1f)) { Text(label) }
                }
            }
        }
        FilterChip(selected = delayed, onClick = { delayed = !delayed }, label = { Text("3 s delay") })
    }
}

/** Kept across rotation. It counts real time, so it stays right while the screen is off. */
@Composable
private fun ElapsedTimer() {
    var startedAt by rememberSaveable { mutableLongStateOf(0L) }
    var banked by rememberSaveable { mutableLongStateOf(0L) }
    var now by rememberSaveable { mutableLongStateOf(0L) }

    LaunchedEffect(startedAt) {
        while (startedAt != 0L) {
            now = SystemClock.elapsedRealtime()
            delay(250)
        }
    }

    val running = startedAt != 0L
    val seconds = (banked + if (running) (now - startedAt).coerceAtLeast(0) else 0) / 1_000
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60),
            style = MaterialTheme.typography.displaySmall,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = {
            val time = SystemClock.elapsedRealtime()
            if (running) {
                banked += time - startedAt
                startedAt = 0L
            } else {
                now = time
                startedAt = time
            }
        }) { Text(if (running) "Pause" else "Start timer") }
        TextButton(onClick = {
            banked = 0L
            startedAt = 0L
        }) { Text("Reset") }
    }
}
