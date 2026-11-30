package com.agrotech.oviapp.sync

import com.agrotech.oviapp.auth.data.KtorAuthService
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class RemoteAnimalSummaryDto(
    val id: String,
    val ranchId: String,
    val folioInterno: String,
    val siniigaChip: String? = null,
    val registroUno: String? = null,
    val sex: String,
    val lifeStage: String,
    val reproductiveStatus: String,
    val breed: String,
    val color: String,
    val birthDate: String,
    val weaningDate: String? = null,
    val entryReason: String = "BIRTH",
    val criador: String? = null,
    val photoS3Key: String? = null,
    val status: String = "ACTIVE",
    val mortalityDate: String? = null,
    val mortalityCause: String? = null,
    val sireId: String? = null,
    val damId: String? = null,
    val updatedAt: String,
)

@Serializable
data class RemoteAnimalPageDto(
    val items: List<RemoteAnimalSummaryDto> = emptyList(),
    val page: Int = 0,
    val size: Int = 50,
    val totalElements: Long = 0L,
    val totalPages: Int = 0,
)

interface SyncPullApi {
    suspend fun fetchAnimals(
        updatedAfter: String?,
        page: Int,
        size: Int,
    ): RemoteAnimalPageDto
}

class SyncPullHttpException(
    val statusCode: Int,
    message: String,
) : Exception(message)

class SyncPullAuthException(message: String) : Exception(message)

/**
 * Cliente Ktor para `GET /api/v1/animals?updated_after=...` (BE-005 / APP-23).
 */
class KtorSyncPullApi(
    private val httpClient: HttpClient,
    baseUrl: String,
    private val accessToken: suspend () -> String?,
    private val expectedRanchId: String? = null,
) : SyncPullApi {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val endpoint = baseUrl.trimEnd('/').removeSuffix("/api/v1") + "/api/v1/animals"

    init {
        KtorAuthService.enforceHttps(endpoint)
    }

    override suspend fun fetchAnimals(
        updatedAfter: String?,
        page: Int,
        size: Int,
    ): RemoteAnimalPageDto {
        val jwt = accessToken()?.takeIf { it.isNotBlank() }
            ?: throw SyncPullAuthException("No hay sesión activa para descargar cambios.")

        val response: HttpResponse = httpClient.get(endpoint) {
            bearerAuth(jwt)
            expectedRanchId?.takeIf { it.isNotBlank() }?.let { header("X-Active-Ranch-Id", it) }
            parameter("page", page)
            parameter("size", size)
            if (!updatedAfter.isNullOrBlank()) {
                parameter("updated_after", updatedAfter)
            }
        }

        if (response.status == HttpStatusCode.Unauthorized) {
            throw SyncPullAuthException("Sesión no autorizada al descargar cambios (HTTP 401).")
        }
        if (!response.status.isSuccess()) {
            throw SyncPullHttpException(
                statusCode = response.status.value,
                message = "El servidor respondió ${response.status.value} al descargar cambios.",
            )
        }

        val bodyText = response.bodyAsText()
        if (bodyText.isBlank()) {
            return RemoteAnimalPageDto()
        }
        return json.decodeFromString<RemoteAnimalPageDto>(bodyText)
    }
}
