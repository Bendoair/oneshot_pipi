package com.pipi.client.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pipi.client.net.ConnectionState
import com.pipi.client.p2p.ListenerState
import com.pipi.client.ui.MainViewModel
import com.pipi.client.ui.MonoText
import com.pipi.client.ui.ScreenTitle
import com.pipi.client.ui.SectionLabel
import com.pipi.client.ui.pipiFieldColors
import com.pipi.client.ui.theme.PipiColors
import com.pipi.shared.UserStatus

@Composable
fun SettingsScreen(vm: MainViewModel) {
    val identity by vm.identity.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val listener by vm.listener.collectAsStateWithLifecycle()

    var username by rememberSaveable(identity.username) { mutableStateOf(identity.username) }
    var serverUrl by rememberSaveable(settings.serverUrl) { mutableStateOf(settings.serverUrl) }
    var advertisedHost by rememberSaveable(settings.advertisedHost) { mutableStateOf(settings.advertisedHost) }
    var quicPort by rememberSaveable(settings.quicPort) { mutableStateOf(settings.quicPort.toString()) }
    var advertisedPort by rememberSaveable(settings.advertisedPort) {
        mutableStateOf(if (settings.advertisedPort == 0) "" else settings.advertisedPort.toString())
    }
    var showNuke by rememberSaveable { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        ScreenTitle("Settings")

        // ---------------------------------------------------------- Account
        SectionLabel("Account")
        Card {
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text("Username") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = pipiFieldColors(),
                supportingText = { Text("Can be changed any time. Friends identify you by your key, not your name.") },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = { if (vm.setUsername(username)) username = username.trim() },
                    enabled = username.trim() != identity.username,
                ) { Text("Save username") }
            }

            Spacer(Modifier.height(8.dp))
            Text("Visibility", style = MaterialTheme.typography.labelMedium, color = PipiColors.Muted)
            Spacer(Modifier.height(6.dp))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                UserStatus.entries.forEachIndexed { index, status ->
                    SegmentedButton(
                        selected = identity.status == status,
                        onClick = { vm.setStatus(status) },
                        shape = SegmentedButtonDefaults.itemShape(index, UserStatus.entries.size),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = PipiColors.PrimaryContainer,
                            activeContentColor = PipiColors.OnPrimaryContainer,
                            inactiveContainerColor = PipiColors.SurfaceHigh,
                            inactiveContentColor = PipiColors.Muted,
                        ),
                    ) { Text(if (status == UserStatus.PRIVATE) "Private" else "Discoverable") }
                }
            }
            Text(
                if (identity.status == UserStatus.DISCOVERABLE) "Anyone online can find you in Discover and send a friend request."
                else "Only people who know your username#CODE can add you.",
                style = MaterialTheme.typography.bodyMedium,
                color = PipiColors.Muted,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        // --------------------------------------------------------- Identity
        SectionLabel("Identity")
        Card {
            KeyValue("Share code", identity.shareCode, mono = true)
            KeyValue("Public key hash", identity.fingerprint, mono = true)
            KeyValue("Public key", "hidden · 64 bytes (Ed25519 + X25519)")
            KeyValue("Private keys", "hidden · stored in encrypted preferences")
            Text(
                "Share your code with people in real life so they can add you directly. The hash is derived from your public key; a new key means a new hash.",
                style = MaterialTheme.typography.bodyMedium,
                color = PipiColors.Muted,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        // --------------------------------------------------------- Network
        SectionLabel("Network")
        Card {
            OutlinedTextField(
                value = serverUrl,
                onValueChange = { serverUrl = it },
                label = { Text("Presence server URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = pipiFieldColors(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            OutlinedTextField(
                value = advertisedHost,
                onValueChange = { advertisedHost = it },
                label = { Text("Advertised IP (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = pipiFieldColors(),
                supportingText = {
                    Text("Optional override. Leave empty to auto-announce LAN + STUN candidates; the server also records the address it sees.")
                },
            )
            OutlinedTextField(
                value = quicPort,
                onValueChange = { quicPort = it.filter(Char::isDigit).take(5) },
                label = { Text("QUIC listen port (UDP)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = pipiFieldColors(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                supportingText = {
                    Text("Local UDP port for direct tunnels. Cellular / NAT peers fall back to an encrypted relay automatically.")
                },
            )
            OutlinedTextField(
                value = advertisedPort,
                onValueChange = { advertisedPort = it.filter(Char::isDigit).take(5) },
                label = { Text("Advertised port (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = pipiFieldColors(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                supportingText = { Text("External mapped port if it differs from the listen port. Leave empty otherwise.") },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { vm.reconnect() }) { Text("Reconnect") }
                TextButton(
                    onClick = {
                        vm.setServerUrl(serverUrl.trim())
                        vm.setAdvertisedHost(advertisedHost.trim())
                        quicPort.toIntOrNull()?.let(vm::setQuicPort)
                        vm.setAdvertisedPort(advertisedPort.toIntOrNull() ?: 0)
                    },
                    enabled = serverUrl.trim() != settings.serverUrl ||
                        advertisedHost.trim() != settings.advertisedHost ||
                        quicPort.toIntOrNull() != settings.quicPort ||
                        (advertisedPort.toIntOrNull() ?: 0) != settings.advertisedPort,
                ) { Text("Apply") }
            }

            Spacer(Modifier.height(4.dp))
            KeyValue(
                "Server",
                when (val c = connection) {
                    is ConnectionState.Connected -> "connected · seen as ${c.observedIp}"
                    is ConnectionState.Connecting -> "connecting…"
                    is ConnectionState.Error -> "error · ${c.message}"
                    ConnectionState.Disconnected -> "disconnected"
                },
                valueColor = if (connection is ConnectionState.Connected) PipiColors.Online else PipiColors.Muted,
            )
            KeyValue(
                "QUIC listener",
                when (val l = listener) {
                    is ListenerState.Listening -> "listening on udp/${l.port}"
                    is ListenerState.Failed -> "failed · ${l.message}"
                    ListenerState.Stopped -> "stopped"
                },
                valueColor = if (listener is ListenerState.Listening) PipiColors.Online else PipiColors.Muted,
            )
        }

        // ----------------------------------------------------- Danger zone
        SectionLabel("Danger zone")
        Card {
            Text(
                "Nuke destroys every saved conversation (overwritten, then deleted), removes all friends and generates a brand new key pair. Your share code will change.",
                style = MaterialTheme.typography.bodyMedium,
                color = PipiColors.Muted,
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { showNuke = true },
                colors = ButtonDefaults.buttonColors(containerColor = PipiColors.Error, contentColor = PipiColors.OnPrimary),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Nuke identity and logs") }
        }
        Spacer(Modifier.height(32.dp))
    }

    if (showNuke) {
        AlertDialog(
            onDismissRequest = { showNuke = false },
            title = { Text("Nuke everything?") },
            text = { Text("All encrypted chat logs will be overwritten and deleted, friends removed and new keys generated. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = { showNuke = false; vm.nuke() }) { Text("Nuke", color = PipiColors.Error) }
            },
            dismissButton = { TextButton(onClick = { showNuke = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(
        color = PipiColors.Surface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = { content() })
    }
}

@Composable
private fun KeyValue(key: String, value: String, mono: Boolean = false, valueColor: androidx.compose.ui.graphics.Color = PipiColors.Text) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(key, style = MaterialTheme.typography.bodyMedium, color = PipiColors.Muted, modifier = Modifier.width(130.dp))
        if (mono) MonoText(value, valueColor) else Text(value, style = MaterialTheme.typography.bodyMedium, color = valueColor)
    }
}
