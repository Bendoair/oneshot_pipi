package com.pipi.client.ui.chats

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pipi.client.data.ConversationSummary
import com.pipi.client.p2p.ChatSession
import com.pipi.client.ui.Avatar
import com.pipi.client.ui.EmptyState
import com.pipi.client.ui.MainViewModel
import com.pipi.client.ui.MonoText
import com.pipi.client.ui.ScreenTitle
import com.pipi.client.ui.SectionLabel
import com.pipi.client.ui.formatDateTime
import com.pipi.client.ui.formatTime
import com.pipi.client.ui.theme.PipiColors

@Composable
fun ChatsScreen(vm: MainViewModel, onOpenChat: (String) -> Unit) {
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val conversations by vm.conversations.collectAsStateWithLifecycle()
    val identity by vm.identity.collectAsStateWithLifecycle()

    val active = sessions.values.sortedByDescending { it.startedAt }
    val past = conversations.filter { it.friendFingerprint !in sessions.keys }

    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Chats", subtitle = identity.shareCode)

        if (active.isEmpty() && past.isEmpty()) {
            EmptyState(
                title = "No conversations yet",
                body = "Pick a friend who is online and start a secure tunnel. Finished chats are saved here, encrypted on this device.",
            )
            return
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp),
        ) {
            if (active.isNotEmpty()) {
                item { SectionLabel("Active") }
                items(active, key = { "a-" + it.friend.fingerprint }) { session ->
                    ActiveChatRow(session, onClick = { onOpenChat(session.friend.fingerprint) })
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
            if (past.isNotEmpty()) {
                item { SectionLabel("Past chat logs") }
                items(past, key = { "p-" + it.friendFingerprint }) { convo ->
                    PastChatRow(
                        convo,
                        onClick = { onOpenChat(convo.friendFingerprint) },
                        onDelete = { vm.deleteConversation(convo.friendFingerprint) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveChatRow(session: ChatSession, onClick: () -> Unit) {
    val messages by session.messages.collectAsStateWithLifecycle()
    val last = messages.lastOrNull()
    Surface(
        color = PipiColors.SurfaceHigh,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clickable(onClick = onClick),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(session.friend.username, online = true)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(session.friend.username, style = MaterialTheme.typography.titleMedium, color = PipiColors.Text)
                    Spacer(Modifier.width(8.dp))
                    LivePill()
                }
                Text(
                    last?.let { (if (it.fromMe) "You: " else "") + it.text } ?: "Secure tunnel open · ${formatTime(session.startedAt)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = PipiColors.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (messages.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Text("${messages.size}", style = MaterialTheme.typography.labelMedium, color = PipiColors.Muted)
            }
        }
    }
}

@Composable
private fun LivePill() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(CircleShape)
            .background(PipiColors.Online.copy(alpha = 0.15f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(PipiColors.Online),
        )
        Text("live", style = MaterialTheme.typography.labelMedium, color = PipiColors.Online)
    }
}

@Composable
private fun PastChatRow(convo: ConversationSummary, onClick: () -> Unit, onDelete: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(convo.friendUsername)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(convo.friendUsername, style = MaterialTheme.typography.titleMedium, color = PipiColors.Text)
                Spacer(Modifier.width(6.dp))
                MonoText("#${convo.friendFingerprint}")
            }
            Text(
                convo.lastMessage.ifBlank { "${convo.messageCount} messages" },
                style = MaterialTheme.typography.bodyMedium,
                color = PipiColors.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(formatDateTime(convo.lastActivity), style = MaterialTheme.typography.labelMedium, color = PipiColors.Muted)
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Filled.Delete, contentDescription = "Delete log", tint = PipiColors.Offline, modifier = Modifier.size(18.dp))
            }
        }
    }
}
