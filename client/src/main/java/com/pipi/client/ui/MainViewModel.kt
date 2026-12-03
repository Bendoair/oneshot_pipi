package com.pipi.client.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.pipi.client.AppContainer
import com.pipi.client.data.ConversationSummary
import com.pipi.client.data.Friend
import com.pipi.client.data.IdentitySnapshot
import com.pipi.client.net.ApiException
import com.pipi.client.net.ConnectionState
import com.pipi.client.p2p.ChatSession
import com.pipi.client.p2p.TunnelException
import com.pipi.shared.Api
import com.pipi.shared.DiscoverUserDto
import com.pipi.shared.OnlineFriendDto
import com.pipi.shared.ShareCode
import com.pipi.shared.StoredConversation
import com.pipi.shared.UserStatus
import com.pipi.shared.WsMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed class UiEvent {
    data class Toast(val text: String) : UiEvent()
    data class OpenChat(val fingerprint: String) : UiEvent()
}

data class OutgoingRequest(val requestId: String, val username: String, val fingerprint: String)

class MainViewModel(private val container: AppContainer) : ViewModel() {

    val identity: StateFlow<IdentitySnapshot> = container.identity.snapshot
    val connection: StateFlow<ConnectionState> = container.presence.state
    val settings = container.settings.settings
    val listener = container.tunnels.listener
    val friends: StateFlow<List<Friend>> = container.friends.friends
    val sessions: StateFlow<Map<String, ChatSession>> = container.tunnels.sessions
    val conversations: StateFlow<List<ConversationSummary>> = container.chatLogs.summaries

    private val _online = MutableStateFlow<Map<String, OnlineFriendDto>>(emptyMap())
    val onlineFriends: StateFlow<Map<String, OnlineFriendDto>> = _online

    private val _incomingRequests = MutableStateFlow<List<WsMessage.FriendRequestIncoming>>(emptyList())
    val incomingRequests: StateFlow<List<WsMessage.FriendRequestIncoming>> = _incomingRequests

    private val _outgoingRequests = MutableStateFlow<List<OutgoingRequest>>(emptyList())
    val outgoingRequests: StateFlow<List<OutgoingRequest>> = _outgoingRequests

    private val _discoverQuery = MutableStateFlow("")
    val discoverQuery: StateFlow<String> = _discoverQuery
    private val _discoverResults = MutableStateFlow<List<DiscoverUserDto>>(emptyList())
    val discoverResults: StateFlow<List<DiscoverUserDto>> = _discoverResults
    private val _discoverLoading = MutableStateFlow(false)
    val discoverLoading: StateFlow<Boolean> = _discoverLoading

    private val _connecting = MutableStateFlow<Set<String>>(emptySet())
    val connecting: StateFlow<Set<String>> = _connecting

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<UiEvent> = _events.asSharedFlow()

    private var discoverJob: Job? = null

    init {
        container.start()

        viewModelScope.launch { container.presence.incoming.collect(::onServerMessage) }
        viewModelScope.launch { container.tunnels.events.collect { toast(it) } }

        // Poll online status for friends while connected.
        viewModelScope.launch {
            combine(connection, friends) { c, f -> (c is ConnectionState.Connected) to f.map { it.fingerprint } }
                .collect { (connected, _) ->
                    if (!connected) _online.value = emptyMap()
                }
        }
        viewModelScope.launch {
            while (true) {
                refreshOnline()
                delay(Api.HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    // --------------------------------------------------------------- helpers

    private fun toast(text: String) {
        _events.tryEmit(UiEvent.Toast(text))
    }

    private fun describe(e: Throwable): String = when (e) {
        is ApiException -> e.message
        is TunnelException -> e.message ?: "Connection failed"
        else -> e.message ?: "Something went wrong"
    }

    private fun onServerMessage(msg: WsMessage) {
        when (msg) {
            is WsMessage.FriendRequestIncoming -> {
                _incomingRequests.update { list -> if (list.any { it.requestId == msg.requestId }) list else list + msg }
            }
            is WsMessage.FriendRequestResolved -> {
                _outgoingRequests.update { list -> list.filterNot { it.requestId == msg.requestId } }
                if (msg.accepted) {
                    val ok = container.friends.upsert(msg.peerUsername, msg.peerFingerprint, msg.peerPublicKey)
                    toast(if (ok) "${msg.peerUsername} accepted your request" else "Received an invalid key from ${msg.peerUsername}")
                    refreshOnline()
                } else {
                    toast("${msg.peerUsername} declined your request")
                }
            }
            is WsMessage.FriendRequestCancelled -> {
                _incomingRequests.update { list -> list.filterNot { it.requestId == msg.requestId } }
                _outgoingRequests.update { list -> list.filterNot { it.requestId == msg.requestId } }
                toast("Friend request cancelled: ${msg.reason}")
            }
            is WsMessage.Error -> toast("Server: ${msg.message}")
            else -> Unit
        }
    }

    // -------------------------------------------------------------- identity

    fun setUsername(name: String): Boolean {
        val ok = container.identity.setUsername(name)
        if (!ok) toast("Username must be 2-24 letters, digits, _ . or -")
        return ok
    }

    fun setStatus(status: UserStatus) = container.identity.setStatus(status)

    fun setServerUrl(url: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            toast("Server URL must start with http:// or https://")
            return
        }
        container.settings.setServerUrl(url)
    }

    fun setAdvertisedHost(host: String) = container.settings.setAdvertisedHost(host)

    fun setQuicPort(port: Int) {
        if (port !in 1024..65535) {
            toast("Port must be between 1024 and 65535")
            return
        }
        container.settings.setQuicPort(port)
    }

    fun setAdvertisedPort(port: Int) {
        if (port != 0 && port !in 1..65535) {
            toast("Advertised port must be between 1 and 65535 (or empty)")
            return
        }
        container.settings.setAdvertisedPort(port)
    }

    fun reconnect() = container.presence.reconnect()

    fun nuke() {
        viewModelScope.launch {
            _incomingRequests.value = emptyList()
            _outgoingRequests.value = emptyList()
            _online.value = emptyMap()
            container.nuke()
            toast("Identity regenerated. Logs and friends destroyed.")
        }
    }

    // --------------------------------------------------------------- friends

    fun refreshOnline() {
        viewModelScope.launch {
            if (connection.value !is ConnectionState.Connected) return@launch
            val fps = friends.value.map { it.fingerprint }
            if (fps.isEmpty()) {
                _online.value = emptyMap()
                return@launch
            }
            runCatching { container.api.lookup(fps) }
                .onSuccess { list ->
                    _online.value = list.associateBy { it.fingerprint }
                    list.forEach { container.friends.updateUsername(it.fingerprint, it.username) }
                }
        }
    }

    fun removeFriend(fingerprint: String) {
        container.tunnels.end(fingerprint)
        container.friends.remove(fingerprint)
        _online.update { it - fingerprint }
    }

    fun setDiscoverQuery(q: String) {
        _discoverQuery.value = q
        discoverJob?.cancel()
        discoverJob = viewModelScope.launch {
            delay(300)
            discover()
        }
    }

    fun discover() {
        viewModelScope.launch {
            if (connection.value !is ConnectionState.Connected) {
                _discoverResults.value = emptyList()
                return@launch
            }
            _discoverLoading.value = true
            runCatching { container.api.discover(_discoverQuery.value) }
                .onSuccess { _discoverResults.value = it }
                .onFailure { toast(describe(it)) }
            _discoverLoading.value = false
        }
    }

    fun sendFriendRequest(username: String, fingerprint: String) {
        val fp = ShareCode.normalizeFingerprint(fingerprint)
        if (fp == identity.value.fingerprint) {
            toast("That is you")
            return
        }
        if (container.friends.isFriend(fp)) {
            toast("$username is already your friend")
            return
        }
        viewModelScope.launch {
            runCatching { container.api.sendFriendRequest(username, fp) }
                .onSuccess { created ->
                    _outgoingRequests.update { it + OutgoingRequest(created.requestId, username, fp) }
                    toast("Friend request sent to $username")
                }
                .onFailure { toast(describe(it)) }
        }
    }

    fun addByShareCode(raw: String) {
        val code = ShareCode.parse(raw)
        if (code == null) {
            toast("Use the format username#CODE")
            return
        }
        sendFriendRequest(code.username, code.fingerprint)
    }

    fun respondToRequest(request: WsMessage.FriendRequestIncoming, accept: Boolean) {
        _incomingRequests.update { list -> list.filterNot { it.requestId == request.requestId } }
        viewModelScope.launch {
            runCatching { container.api.respondFriendRequest(request.requestId, accept) }
                .onSuccess {
                    if (accept) {
                        val ok = container.friends.upsert(request.fromUsername, request.fromFingerprint, request.fromPublicKey)
                        toast(if (ok) "You are now friends with ${request.fromUsername}" else "Invalid key from ${request.fromUsername}")
                        refreshOnline()
                    }
                }
                .onFailure { toast(describe(it)) }
        }
    }

    // ------------------------------------------------------------------ chat

    fun sessionFlow(fingerprint: String): StateFlow<ChatSession?> =
        sessions.map { it[fingerprint] }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(1_000), sessions.value[fingerprint])

    fun friend(fingerprint: String): Friend? = container.friends.get(fingerprint)

    suspend fun loadHistory(fingerprint: String): StoredConversation? = container.chatLogs.load(fingerprint)

    fun startChat(fingerprint: String) {
        val friend = container.friends.get(fingerprint) ?: run { toast("Unknown friend"); return }
        if (sessions.value[fingerprint]?.open?.value == true) {
            _events.tryEmit(UiEvent.OpenChat(fingerprint))
            return
        }
        if (fingerprint in _connecting.value) return
        viewModelScope.launch {
            _connecting.update { it + fingerprint }
            try {
                val online = runCatching { container.api.lookup(listOf(fingerprint)) }
                    .getOrElse { toast(describe(it)); return@launch }
                    .firstOrNull()
                if (online == null) {
                    _online.update { it - fingerprint }
                    toast("${friend.username} is offline")
                    return@launch
                }
                _online.update { it + (fingerprint to online) }
                container.tunnels.connect(friend, online.ip, online.port)
                _events.tryEmit(UiEvent.OpenChat(fingerprint))
            } catch (e: Exception) {
                toast(describe(e))
            } finally {
                _connecting.update { it - fingerprint }
            }
        }
    }

    fun sendMessage(fingerprint: String, text: String): Boolean =
        sessions.value[fingerprint]?.send(text) ?: false

    fun endChat(fingerprint: String) = container.tunnels.end(fingerprint)

    fun deleteConversation(fingerprint: String) {
        viewModelScope.launch { container.chatLogs.delete(fingerprint) }
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = MainViewModel(container) as T
    }
}
