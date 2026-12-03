package com.pipi.client.ui.friends

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pipi.client.data.Friend
import com.pipi.client.net.ConnectionState
import com.pipi.client.ui.Avatar
import com.pipi.client.ui.EmptyState
import com.pipi.client.ui.MainViewModel
import com.pipi.client.ui.MonoText
import com.pipi.client.ui.ScreenTitle
import com.pipi.client.ui.SearchField
import com.pipi.client.ui.SectionLabel
import com.pipi.client.ui.pipiFieldColors
import com.pipi.client.ui.theme.PipiColors
import com.pipi.shared.DiscoverUserDto

@Composable
fun FriendsScreen(vm: MainViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val connection by vm.connection.collectAsStateWithLifecycle()
    val identity by vm.identity.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize()) {
        ScreenTitle(
            "Friends",
            subtitle = when (connection) {
                is ConnectionState.Connected -> "Online as ${identity.shareCode}"
                is ConnectionState.Connecting -> "Connecting to server…"
                is ConnectionState.Error -> "Server unreachable"
                ConnectionState.Disconnected -> "Offline"
            },
            trailing = {
                IconButton(onClick = { vm.refreshOnline(); if (tab == 1) vm.discover() }) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = PipiColors.Muted)
                }
            },
        )
        TabRow(
            selectedTabIndex = tab,
            containerColor = PipiColors.Background,
            contentColor = PipiColors.Primary,
            indicator = { positions ->
                TabRowDefaults.SecondaryIndicator(
                    Modifier.tabIndicatorOffset(positions[tab]),
                    color = PipiColors.Primary,
                )
            },
            divider = {},
        ) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Friends") }, unselectedContentColor = PipiColors.Muted)
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Discover") }, unselectedContentColor = PipiColors.Muted)
        }
        when (tab) {
            0 -> FriendsTab(vm)
            else -> DiscoverTab(vm)
        }
    }
}

// ------------------------------------------------------------------ Friends

@Composable
private fun FriendsTab(vm: MainViewModel) {
    val friends by vm.friends.collectAsStateWithLifecycle()
    val online by vm.onlineFriends.collectAsStateWithLifecycle()
    val connecting by vm.connecting.collectAsStateWithLifecycle()
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(Unit) { vm.refreshOnline() }

    val filtered = friends.filter {
        query.isBlank() || it.username.contains(query, ignoreCase = true) || it.fingerprint.contains(query, ignoreCase = true)
    }.sortedWith(compareByDescending<Friend> { online.containsKey(it.fingerprint) }.thenBy { it.username.lowercase() })

    Column(Modifier.fillMaxSize()) {
        SearchField(query, { query = it }, "Search friends", Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        if (friends.isEmpty()) {
            EmptyState("No friends yet", "Find people in Discover or add someone directly with their username#CODE.")
            return
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            items(filtered, key = { it.fingerprint }) { friend ->
                val isOnline = online.containsKey(friend.fingerprint)
                val active = sessions[friend.fingerprint]?.open?.value == true
                FriendRow(
                    friend = friend,
                    online = isOnline,
                    active = active,
                    connecting = friend.fingerprint in connecting,
                    onChat = { vm.startChat(friend.fingerprint) },
                    onRemove = { vm.removeFriend(friend.fingerprint) },
                )
            }
        }
    }
}

@Composable
private fun FriendRow(
    friend: Friend,
    online: Boolean,
    active: Boolean,
    connecting: Boolean,
    onChat: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(friend.username, online = online)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(friend.username, style = MaterialTheme.typography.titleMedium, color = PipiColors.Text)
            MonoText("#${friend.fingerprint} · ${if (online) "online" else "offline"}", if (online) PipiColors.Online else PipiColors.Muted)
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Filled.Delete, contentDescription = "Remove friend", tint = PipiColors.Offline, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(4.dp))
        when {
            connecting -> CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp, color = PipiColors.Primary)
            active -> FilledTonalButton(onClick = onChat, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Open") }
            else -> Button(
                onClick = onChat,
                enabled = online,
                contentPadding = PaddingValues(horizontal = 14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = PipiColors.Primary, contentColor = PipiColors.OnPrimary),
            ) { Text("Chat") }
        }
    }
}

// ----------------------------------------------------------------- Discover

@Composable
private fun DiscoverTab(vm: MainViewModel) {
    val query by vm.discoverQuery.collectAsStateWithLifecycle()
    val results by vm.discoverResults.collectAsStateWithLifecycle()
    val loading by vm.discoverLoading.collectAsStateWithLifecycle()
    val outgoing by vm.outgoingRequests.collectAsStateWithLifecycle()
    val friends by vm.friends.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    var directCode by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(connection) { if (connection is ConnectionState.Connected) vm.discover() }

    Column(Modifier.fillMaxSize()) {
        SearchField(query, vm::setDiscoverQuery, "Search discoverable users", Modifier.padding(horizontal = 16.dp, vertical = 8.dp))

        SectionLabel("Direct add")
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = directCode,
                onValueChange = { directCode = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("username#85SF69") },
                singleLine = true,
                shape = MaterialTheme.shapes.large,
                colors = pipiFieldColors(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { vm.addByShareCode(directCode); directCode = "" }),
            )
            Button(
                onClick = { vm.addByShareCode(directCode); directCode = "" },
                enabled = directCode.contains('#') && connection is ConnectionState.Connected,
                colors = ButtonDefaults.buttonColors(containerColor = PipiColors.Primary, contentColor = PipiColors.OnPrimary),
            ) { Text("Add") }
        }

        Spacer(Modifier.height(8.dp))
        SectionLabel("Discoverable now")
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp), color = PipiColors.Primary, trackColor = PipiColors.Outline)

        when {
            connection !is ConnectionState.Connected -> EmptyState("Not connected", "Discovery needs a connection to the presence server.")
            results.isEmpty() && !loading -> EmptyState("Nobody discoverable", "Users who set their status to Discoverable appear here while they are online.")
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                items(results, key = { it.fingerprint }) { user ->
                    val pending = outgoing.any { it.fingerprint == user.fingerprint }
                    val isFriend = friends.any { it.fingerprint == user.fingerprint }
                    DiscoverRow(user, pending, isFriend) { vm.sendFriendRequest(user.username, user.fingerprint) }
                }
            }
        }
    }
}

@Composable
private fun DiscoverRow(user: DiscoverUserDto, pending: Boolean, isFriend: Boolean, onAdd: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(user.username, online = true)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(user.username, style = MaterialTheme.typography.titleMedium, color = PipiColors.Text)
            MonoText("#${user.fingerprint}")
        }
        when {
            isFriend -> Text("Friend", color = PipiColors.Muted, style = MaterialTheme.typography.labelMedium)
            pending -> OutlinedButton(onClick = {}, enabled = false, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Pending") }
            else -> FilledTonalButton(onClick = onAdd, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Add") }
        }
    }
}
