package com.pipi.client.net

import com.pipi.shared.Api
import com.pipi.shared.ApiError
import com.pipi.shared.DiscoverUserDto
import com.pipi.shared.FriendRequestCreate
import com.pipi.shared.FriendRequestCreated
import com.pipi.shared.FriendRespond
import com.pipi.shared.LookupRequest
import com.pipi.shared.LookupResponse
import com.pipi.shared.OnlineFriendDto
import com.pipi.shared.PipiJson
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class ApiException(val code: String, override val message: String) : Exception(message)

/** Thin REST client for the presence server. The bearer token is set by [PresenceClient]. */
class ServerApi(private val baseUrl: () -> String) {

    val http: HttpClient = HttpClient(OkHttp) {
        install(ContentNegotiation) { json(PipiJson) }
        install(WebSockets)
        install(HttpTimeout) {
            requestTimeoutMillis = 15_000
            connectTimeoutMillis = 10_000
        }
        expectSuccess = false
    }

    private val _token = MutableStateFlow<String?>(null)
    val token: StateFlow<String?> = _token

    fun setToken(token: String?) {
        _token.value = token
    }

    private fun HttpRequestBuilder.auth() {
        val t = _token.value ?: throw ApiException("NOT_CONNECTED", "Not connected to the server yet")
        header(Api.AUTH_HEADER, "Bearer $t")
    }

    private fun url(path: String) = baseUrl().trimEnd('/') + path

    private suspend inline fun <reified T> HttpResponse.bodyOrThrow(): T {
        if (status.value in 200..299) return body()
        val err = runCatching { PipiJson.decodeFromString(ApiError.serializer(), bodyAsText()) }.getOrNull()
        throw ApiException(err?.code ?: "HTTP_${status.value}", err?.message ?: "Server error ${status.value}")
    }

    suspend fun discover(query: String): List<DiscoverUserDto> =
        http.get(url(Api.DISCOVER)) { auth(); parameter("q", query) }.bodyOrThrow()

    suspend fun lookup(fingerprints: List<String>): List<OnlineFriendDto> {
        if (fingerprints.isEmpty()) return emptyList()
        return http.post(url(Api.FRIENDS_LOOKUP)) {
            auth(); contentType(ContentType.Application.Json); setBody(LookupRequest(fingerprints))
        }.bodyOrThrow<LookupResponse>().online
    }

    suspend fun sendFriendRequest(username: String, fingerprint: String): FriendRequestCreated =
        http.post(url(Api.FRIENDS_REQUEST)) {
            auth(); contentType(ContentType.Application.Json); setBody(FriendRequestCreate(username, fingerprint))
        }.bodyOrThrow()

    suspend fun respondFriendRequest(requestId: String, accept: Boolean) {
        http.post(url(Api.FRIENDS_RESPOND)) {
            auth(); contentType(ContentType.Application.Json); setBody(FriendRespond(requestId, accept))
        }.bodyOrThrow<Map<String, Boolean>>()
    }
}
