package com.pipi.client

import android.app.Application
import com.pipi.client.data.ChatLogStore
import com.pipi.client.data.FriendRepository
import com.pipi.client.data.IdentityStore
import com.pipi.client.data.SettingsStore
import com.pipi.client.net.PresenceClient
import com.pipi.client.net.ServerApi
import com.pipi.client.p2p.QuicTunnelManager
import com.pipi.client.p2p.TunnelService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Process-wide service graph (no DI framework needed for an app this size). */
class AppContainer(private val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings = SettingsStore(app)
    val identity = IdentityStore(app)
    val friends = FriendRepository(app)
    val chatLogs = ChatLogStore(app, identity)
    val api = ServerApi { settings.settings.value.serverUrl }
    val presence = PresenceClient(scope, identity, settings, api)
    val tunnels = QuicTunnelManager(scope, identity, friends, chatLogs, settings, presence)

    private var started = false

    fun start() {
        if (started) return
        started = true
        presence.start()
        TunnelService.start(app)
        scope.launch { chatLogs.refresh() }
        // Emits immediately with the current port, then again whenever the port changes.
        scope.launch {
            settings.settings.map { it.quicPort }.distinctUntilChanged().collectLatest { tunnels.startListener() }
        }
    }

    /** Destroys logs, friends and keys; a fresh identity is generated. */
    suspend fun nuke() {
        tunnels.closeAll(saveLogs = false)
        chatLogs.nukeAll()
        friends.clear()
        identity.regenerate()
        chatLogs.refresh()
    }
}

class PipiApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
