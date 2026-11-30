package com.agrotech.oviapp.media

import com.agrotech.oviapp.auth.data.KtorAuthService
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class PresignedUploadRequest(
    val contentType: String,
    val sizeBytes: Long,
    val category: String? = null,
)

@Serializable
data class PresignedUploadResponse(
    val uploadUrl: String,
    val s3Key: String,
    val expiresInSeconds: Long,
)

interface MediaUploadApi {
    suspend fun requestPresignedUpload(request: PresignedUploadRequest): PresignedUploadResponse
    suspend fun uploadToPresignedUrl(uploadUrl: String, contentType: String, bytes: ByteArray)
}

open class MediaUploadException(message: String, cause: Throwable? = null) : Exception(message, cause)

class MediaUploadHttpException(
    val statusCode: Int,
    message: String,
) : MediaUploadException(message)

class MediaUploadAuthException(message: String) : MediaUploadException(message)

/**
 * Cliente Ktor para solicitar URLs pre-firmadas (`POST /api/v1/media/presigned-upload`)
 * y subir fotografías directamente a S3 mediante PUT sin almacenar credenciales AWS en la app (APP-22).
 */
class KtorMediaUploadApi(
    private val httpClient: HttpClient,
    baseUrl: String,
    private val accessToken: suspend () -> String?,
    private val expectedRanchId: String? = null,
) : MediaUploadApi {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    private val presignedEndpoint =
        baseUrl.trimEnd('/').removeSuffix("/api/v1") + "/api/v1/media/presigned-upload"

    init {
        KtorAuthService.enforceHttps(presignedEndpoint)
    }

    override suspend fun requestPresignedUpload(request: PresignedUploadRequest): PresignedUploadResponse {
        val jwt = accessToken()?.takeIf { it.isNotBlank() }
            ?: throw MediaUploadAuthException("No hay sesión activa para solicitar la subida de fotografía.")

        val response: HttpResponse = httpClient.post(presignedEndpoint) {
            bearerAuth(jwt)
            expectedRanchId?.takeIf { it.isNotBlank() }?.let { header("X-Active-Ranch-Id", it) }
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(request))
        }

        if (response.status == HttpStatusCode.Unauthorized) {
            throw MediaUploadAuthException("Sesión no autorizada para solicitar URL de subida (HTTP 401).")
        }
        if (!response.status.isSuccess()) {
            throw MediaUploadHttpException(
                statusCode = response.status.value,
                message = "El servidor respondió ${response.status.value} al solicitar URL de subida.",
            )
        }

        val bodyText = response.bodyAsText()
        return json.decodeFromString<PresignedUploadResponse>(bodyText)
    }

    override suspend fun uploadToPresignedUrl(uploadUrl: String, contentType: String, bytes: ByteArray) {
        KtorAuthService.enforceHttps(uploadUrl)
        val parsedContentType = ContentType.parse(contentType)
        val response: HttpResponse = httpClient.put(uploadUrl) {
            setBody(ByteArrayContent(bytes = bytes, contentType = parsedContentType))
        }
        if (!response.status.isSuccess()) {
            throw MediaUploadHttpException(
                statusCode = response.status.value,
                message = "Error al subir fotografía a S3 (HTTP ${response.status.value}).",
            )
        }
    }
}
