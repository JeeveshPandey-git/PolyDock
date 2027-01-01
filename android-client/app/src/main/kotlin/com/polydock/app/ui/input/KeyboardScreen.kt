package com.polydock.app.ui.input

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.polydock.app.ui.MainViewModel
import com.polydock.app.ui.Page
import com.polydock.input.ModifierKeys
import com.polydock.input.textEdit
import com.polydock.input.type
import com.polydock.protocol.v1.InputModifier
import com.polydock.protocol.v1.KeyCode

@Composable
fun KeyboardScreen(model: MainViewModel) {
    val input = model.input
    val peer = rememberPeerState(input)
    val modifiers = remember(peer.sessionId) { ModifierKeys() }
    // ModifierKeys is plain Kotlin, so this tells Compose to read it again.
    var modifierVersion by remember { mutableIntStateOf(0) }
    var text by remember { mutableStateOf("") }
    var live by rememberSaveable { mutableStateOf(false) }
    var delayed by rememberSaveable { mutableStateOf(false) }
    var functionKeys by rememberSaveable { mutableStateOf(false) }
    val send = rememberSender(delayed)

    LifecycleStartEffect(modifiers) {
        onStopOrDispose {
            input.releaseAll()
            modifiers.reset()
            modifierVersion++
        }
    }

    fun key(code: KeyCode) = send {
        input.key(code, modifiers = modifiers.consume())
        modifierVersion++
    }

    fun sendText() {
        val typed = text
        text = ""
        send {
            // In live mode the PC already has the text, so Send only presses Enter.
            if (live || typed.isEmpty()) {
                input.key(KeyCode.KEY_CODE_ENTER, modifiers = modifiers.consume())
            } else {
                input.type(typed, modifiers)
            }
            modifierVersion++
        }
    }

    Page(title = "Keyboard", onBack = model::back) {
        PeerNotice(peer)
        OutlinedTextField(
            value = text,
            onValueChange = { next ->
                if (live) {
                    val edit = textEdit(text, next)
                    repeat(edit.backspaces) { input.key(KeyCode.KEY_CODE_BACKSPACE) }
                    input.type(edit.insert, modifiers)
                    modifierVersion++
                }
                text = next
            },
            label = { Text(if (live) "Typing straight to the PC" else "Type, then send") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { sendText() }),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = { sendText() }, modifier = Modifier.fillMaxWidth()) {
            Text(if (live) "Enter" else "Send text")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = live,
                onClick = {
                    live = !live
                    text = ""
                },
                label = { Text("Live typing") },
            )
            FilterChip(selected = delayed, onClick = { delayed = !delayed }, label = { Text("3 s delay") })
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val keys = listOf(
                "Ctrl" to InputModifier.INPUT_MODIFIER_CONTROL,
                "Alt" to InputModifier.INPUT_MODIFIER_ALT,
                "Shift" to InputModifier.INPUT_MODIFIER_SHIFT,
                "Win" to InputModifier.INPUT_MODIFIER_META,
            )
            for ((label, modifier) in keys) {
                val mode = modifierVersion.let { modifiers.mode(modifier) }
                FilterChip(
                    selected = mode != ModifierKeys.Mode.OFF,
                    onClick = {
                        modifiers.press(modifier)?.let { input.key(ModifierKeys.keyFor(modifier), it) }
                        modifierVersion++
                    },
                    label = { Text(if (mode == ModifierKeys.Mode.HELD) "$label held" else label) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        KeyRow {
            Key("Esc") { key(KeyCode.KEY_CODE_ESCAPE) }
            Key("Tab") { key(KeyCode.KEY_CODE_TAB) }
            Key("⌫") { key(KeyCode.KEY_CODE_BACKSPACE) }
            Key("Del") { key(KeyCode.KEY_CODE_DELETE) }
        }
        KeyRow {
            Key("Home") { key(KeyCode.KEY_CODE_HOME) }
            Key("↑") { key(KeyCode.KEY_CODE_ARROW_UP) }
            Key("End") { key(KeyCode.KEY_CODE_END) }
            Key("PgUp") { key(KeyCode.KEY_CODE_PAGE_UP) }
        }
        KeyRow {
            Key("←") { key(KeyCode.KEY_CODE_ARROW_LEFT) }
            Key("↓") { key(KeyCode.KEY_CODE_ARROW_DOWN) }
            Key("→") { key(KeyCode.KEY_CODE_ARROW_RIGHT) }
            Key("PgDn") { key(KeyCode.KEY_CODE_PAGE_DOWN) }
        }
        KeyRow {
            Key("Enter") { key(KeyCode.KEY_CODE_ENTER) }
            Key("Space") { key(KeyCode.KEY_CODE_SPACE) }
            Key("Ins") { key(KeyCode.KEY_CODE_INSERT) }
            Key("F keys") { functionKeys = !functionKeys }
        }
        if (functionKeys) {
            for (row in (1..12).chunked(4)) {
                KeyRow {
                    for (number in row) {
                        Key("F$number") { key(KeyCode.forNumber(KeyCode.KEY_CODE_F1.number + number - 1)!!) }
                    }
                }
            }
        }
    }
}

@Composable
private fun KeyRow(content: @Composable RowScope.() -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

@Composable
private fun RowScope.Key(label: String, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, contentPadding = PaddingValues(4.dp), modifier = Modifier.weight(1f)) {
        Text(label, maxLines = 1)
    }
}
