package com.pipi.client.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pipi.client.ui.MainViewModel
import com.pipi.client.ui.MonoText
import com.pipi.client.ui.formatDate
import com.pipi.client.ui.formatTime
import com.pipi.client.ui.pipiFieldColors
import com.pipi.client.ui.theme.PipiColors
import com.pipi.shared.StoredConversation

private data class Bubble(val fromMe: Boolean, val timestamp: Long, val text: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(vm: MainViewModel, fingerprint: String, onBack: () -> Unit) {
    val friend = remember(fingerprint) { vm.friend(fingerprint) }
    val sessionFlow = remember(fingerprint) { vm.sessionFlow(fingerprint) }
    val session by sessionFlow.collectAsStateWithLifecycle()
    val online by vm.onlineFriends.collectAsStateWithLifecycle()
    val connecting by vm.connecting.collectAsStateWithLifecycle()

    // History reloads whenever the live session goes away (it was just saved).
    val history by produceState<StoredConversation?>(initialValue = null, fingerprint, session == null) {
        value = vm.loadHistory(fingerprint)
    }

    val liveMessages by (session?.messages ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyList()) }).collectAsStateWithLifecycle()
    val isOpen by (session?.open ?: remember { kotlinx.coroutines.flow.MutableStateFlow(false) }).collectAsStateWithLifecycle()
    val closeReason by (session?.closeReason ?: remember { kotlinx.coroutines.flow.MutableStateFlow<String?>(null) }).collectAsStateWithLifecycle()

    var draft by rememberSaveable(fingerprint) { mutableStateOf("") }
    val listState = rememberLazyListState()

    val title = friend?.username ?: history?.friendUsername ?: "Unknown"
    val isOnline = online.containsKey(fingerprint)

    val pastSessions = history?.sessions.orEmpty()
    val pastCount = pastSessions.sumOf { it.messages.size + 1 }
    LaunchedEffect(liveMessages.size, pastCount, session != null) {
        val total = pastCount + (if (session != null) 1 else 0) + liveMessages.size
        if (total > 0) listState.animateScrollToItem(total)
    }

    Scaffold(
        containerColor = PipiColors.Background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = PipiColors.Surface, titleContentColor = PipiColors.Text),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = PipiColors.Text)
                    }
                },
                title = {
                    Column {
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            MonoText("#$fingerprint")
                            Spacer(Modifier.width(6.dp))
                            Text(
                                when {
                                    session != null && isOpen -> when (session!!.mode) {
                                        com.pipi.client.p2p.TunnelMode.DIRECT -> "· direct QUIC"
                                        com.pipi.client.p2p.TunnelMode.RELAY -> "· relay (encrypted)"
                                    }
                                    session != null -> "· ${closeReason ?: "ended"}"
                                    isOnline -> "· online"
                                    else -> "· offline"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (session != null && isOpen || isOnline) PipiColors.Online else PipiColors.Muted,
                            )
                        }
                    }
                },
                actions = {
                    if (session != null && isOpen) {
                        TextButton(onClick = { vm.endChat(fingerprint); onBack() }) {
                            Text("End", color = PipiColors.Error)
                        }
                    }
                },
            )
        },
        bottomBar = {
            Box(Modifier.imePadding()) {
                if (session != null && isOpen) {
                    Composer(draft, onDraft = { draft = it }) {
                        if (vm.sendMessage(fingerprint, draft)) draft = ""
                    }
                } else {
                    ConnectBar(
                        online = isOnline,
                        connecting = fingerprint in connecting,
                        hasFriend = friend != null,
                        ended = session != null && !isOpen,
                        onConnect = { vm.startChat(fingerprint) },
                    )
                }
            }
        },
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // ---- past sessions ----
            pastSessions.forEach { s ->
                item { SessionDivider("${formatDate(s.startedAt)} · ${formatTime(s.startedAt)} – ${formatTime(s.endedAt)}") }
                items(s.messages.size) { i ->
                    val m = s.messages[i]
                    MessageBubble(Bubble(m.fromMe, m.timestamp, m.text), faded = true)
                }
            }
            // ---- current session ----
            if (session != null) {
                item {
                    val modeLabel = when (session!!.mode) {
                        com.pipi.client.p2p.TunnelMode.DIRECT -> "direct"
                        com.pipi.client.p2p.TunnelMode.RELAY -> "relay"
                    }
                    SessionDivider(
                        if (isOpen) "Current session · $modeLabel · started ${formatTime(session!!.startedAt)}"
                        else "Session ended · ${closeReason ?: ""}",
                        highlight = isOpen,
                    )
                }
                items(liveMessages.size, key = { liveMessages[it].id }) { i ->
                    val m = liveMessages[i]
                    MessageBubble(Bubble(m.fromMe, m.timestamp, m.text))
                }
                if (liveMessages.isEmpty() && isOpen) {
                    item {
                        Text(
                            "Tunnel is open. Messages are end-to-end encrypted and only saved on your devices.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = PipiColors.Muted,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                        )
                    }
                }
            } else if (pastSessions.isEmpty()) {
                item {
                    Text(
                        "No messages with $title yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = PipiColors.Muted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SessionDivider(label: String, highlight: Boolean = false) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(Modifier.weight(1f), color = PipiColors.Outline)
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (highlight) PipiColors.Online else PipiColors.Muted,
            modifier = Modifier.padding(horizontal = 10.dp),
        )
        HorizontalDivider(Modifier.weight(1f), color = PipiColors.Outline)
    }
}

@Composable
private fun MessageBubble(b: Bubble, faded: Boolean = false) {
    val shape = if (b.fromMe) {
        RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)
    } else {
        RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp)
    }
    val bg = (if (b.fromMe) PipiColors.MyBubble else PipiColors.TheirBubble).let { if (faded) it.copy(alpha = 0.6f) else it }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (b.fromMe) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(shape)
                .background(bg)
                .padding(horizontal = 14.dp, vertical = 9.dp),
            horizontalAlignment = if (b.fromMe) Alignment.End else Alignment.Start,
        ) {
            Text(b.text, style = MaterialTheme.typography.bodyLarge, color = PipiColors.Text.copy(alpha = if (faded) 0.8f else 1f))
            Text(
                formatTime(b.timestamp),
                style = MaterialTheme.typography.labelMedium,
                color = PipiColors.Text.copy(alpha = 0.55f),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun Composer(draft: String, onDraft: (String) -> Unit, onSend: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(PipiColors.Surface)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = onDraft,
            modifier = Modifier.weight(1f),
            placeholder = { Text("Message") },
            maxLines = 4,
            shape = RoundedCornerShape(24.dp),
            colors = pipiFieldColors(),
        )
        FilledIconButton(
            onClick = onSend,
            enabled = draft.isNotBlank(),
            modifier = Modifier.size(52.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = PipiColors.Primary, contentColor = PipiColors.OnPrimary),
        ) {
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
        }
    }
}

@Composable
private fun ConnectBar(online: Boolean, connecting: Boolean, hasFriend: Boolean, ended: Boolean, onConnect: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(PipiColors.Surface)
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            when {
                !hasFriend -> "This person is no longer in your friends list."
                ended -> "The tunnel was closed and the conversation saved."
                online -> "Friend is online. Open a direct encrypted tunnel to chat."
                else -> "Friend is offline. You can only chat while both of you are online."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = PipiColors.Muted,
            textAlign = TextAlign.Center,
        )
        if (hasFriend) {
            Button(
                onClick = onConnect,
                enabled = online && !connecting,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = PipiColors.Primary, contentColor = PipiColors.OnPrimary),
            ) {
                if (connecting) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = PipiColors.OnPrimary)
                    Spacer(Modifier.width(10.dp))
                    Text("Connecting…")
                } else {
                    Text(if (ended) "Reconnect" else "Start secure chat")
                }
            }
        }
        Spacer(Modifier.height(2.dp))
    }
}
