package com.pipi.client.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.pipi.client.ui.chat.ChatScreen
import com.pipi.client.ui.chats.ChatsScreen
import com.pipi.client.ui.friends.FriendsScreen
import com.pipi.client.ui.settings.SettingsScreen
import com.pipi.client.ui.theme.PipiColors
import com.pipi.shared.ShareCode
import com.pipi.shared.WsMessage

object Routes {
    const val CHATS = "chats"
    const val FRIENDS = "friends"
    const val SETTINGS = "settings"
    const val CHAT = "chat/{fp}"
    fun chat(fp: String) = "chat/$fp"
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab(Routes.CHATS, "Chats", Icons.Filled.Email),
    Tab(Routes.FRIENDS, "Friends", Icons.Filled.Person),
    Tab(Routes.SETTINGS, "Settings", Icons.Filled.Settings),
)

@Composable
fun PipiRoot(vm: MainViewModel) {
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    val showBar = tabs.any { it.route == route }

    LaunchedEffect(Unit) {
        vm.events.collect { event ->
            when (event) {
                is UiEvent.Toast -> snackbar.showSnackbar(event.text)
                is UiEvent.OpenChat -> nav.navigate(Routes.chat(event.fingerprint)) { launchSingleTop = true }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (showBar) {
                NavigationBar(containerColor = PipiColors.Surface, tonalElevation = 0.dp) {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = route == tab.route,
                            onClick = {
                                nav.navigate(tab.route) {
                                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = PipiColors.OnPrimaryContainer,
                                selectedTextColor = PipiColors.Text,
                                indicatorColor = PipiColors.PrimaryContainer,
                                unselectedIconColor = PipiColors.Muted,
                                unselectedTextColor = PipiColors.Muted,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = Routes.CHATS,
            modifier = Modifier.padding(padding),
        ) {
            composable(Routes.CHATS) { ChatsScreen(vm, onOpenChat = { nav.navigate(Routes.chat(it)) }) }
            composable(Routes.FRIENDS) { FriendsScreen(vm) }
            composable(Routes.SETTINGS) { SettingsScreen(vm) }
            composable(Routes.CHAT) { entry ->
                val fp = entry.arguments?.getString("fp") ?: return@composable
                ChatScreen(vm, fp, onBack = { nav.popBackStack() })
            }
        }
    }

    val requests by vm.incomingRequests.collectAsStateWithLifecycle()
    requests.firstOrNull()?.let { request ->
        FriendRequestDialog(
            request = request,
            onAccept = { vm.respondToRequest(request, true) },
            onDecline = { vm.respondToRequest(request, false) },
        )
    }
}

@Composable
private fun FriendRequestDialog(
    request: WsMessage.FriendRequestIncoming,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { /* must choose */ },
        title = { Text("Friend request") },
        text = {
            Text(
                "${ShareCode.format(request.fromUsername, request.fromFingerprint)} wants to add you. " +
                    "Accepting shares your public key with them.",
            )
        },
        confirmButton = { TextButton(onClick = onAccept) { Text("Accept") } },
        dismissButton = { TextButton(onClick = onDecline) { Text("Decline", color = PipiColors.Error) } },
    )
}
