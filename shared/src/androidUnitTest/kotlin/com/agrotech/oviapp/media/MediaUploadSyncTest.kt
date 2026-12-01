package com.agrotech.oviapp.media

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.agrotech.oviapp.auth.data.TokenRefreshInterceptor
import com.agrotech.oviapp.db.OviAppDatabase
import com.agrotech.oviapp.sync.KtorSyncBatchApi
import com.agrotech.oviapp.sync.OfflineSyncEngine
import com.agrotech.oviapp.sync.PendingSyncQueue
import com.agrotech.oviapp.sync.SyncBatchAuth
import com.agrotech.oviapp.sync.SyncBatchRequest
import com.agrotech.oviapp.sync.SyncEntityType
import com.agrotech.oviapp.sync.SyncOperation
import com.agrotech.oviapp.sync.SyncOutcome
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaUploadSyncTest {

    private lateinit var database: OviAppDatabase
    private lateinit var queue: PendingSyncQueue
    private val json = Json { ignoreUnknownKeys = true }

    @BeforeTest
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        OviAppDatabase.Schema.create(driver)
        database = OviAppDatabase(driver)
        queue = PendingSyncQueue(database, nowMillis = { 1_795_361_405_000L })
    }

    @Test
    fun uploadsPhotoToPresignedUrlBeforeSendingBatchAndAttachesS3Key() = runTest {
        val mutation = queue.writeAndEnqueue(
            entityType = SyncEntityType.BIRTH_EVENT,
            operation = SyncOperation.CREATE,
            payloadJson = """{"id":"b1","evidencePhotoS3Key":null}""",
            localPhotoPath = "/app/files/pending_birth_photos/photo_1.webp",
            accountId = "dueno",
        ) {}

        val webpBytes = byteArrayOf(
            'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
            0, 0, 0, 0,
            'W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte(),
        )

        val requests = mutableListOf<HttpRequestData>()
        var capturedBatch: SyncBatchRequest? = null
        val client = HttpClient(MockEngine { request ->
            requests += request
            when {
                request.url.encodedPath.endsWith("/api/v1/media/presigned-upload") -> {
                    val reqBody = json.decodeFromString<PresignedUploadRequest>(
                        (request.body as TextContent).text,
                    )
                    assertEquals("image/webp", reqBody.contentType)
                    assertEquals(webpBytes.size.toLong(), reqBody.sizeBytes)
                    assertEquals("births", reqBody.category)
                    assertEquals("Bearer jwt-token", request.headers[HttpHeaders.Authorization])
                    assertEquals("ranch-1", request.headers[TokenRefreshInterceptor.HEADER_ACTIVE_RANCH_ID])
                    respond(
                        content = """
                            {
                              "uploadUrl": "https://s3.us-east-2.amazonaws.com/bucket/r1/births/p1.webp?X-Amz-Signature=sig",
                              "s3Key": "r1/births/p1.webp",
                              "expiresInSeconds": 300
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
                request.url.host.contains("amazonaws.com") -> {
                    assertEquals(HttpMethod.Put, request.method)
                    assertNull(request.headers[HttpHeaders.Authorization], "S3 PUT no debe llevar Authorization")
                    assertNull(
                        request.headers[TokenRefreshInterceptor.HEADER_ACTIVE_RANCH_ID],
                        "S3 PUT no debe llevar X-Active-Ranch-Id",
                    )
                    val putBytes = (request.body as ByteArrayContent).bytes()
                    assertTrue(putBytes.contentEquals(webpBytes))
                    respond(content = "", status = HttpStatusCode.OK)
                }
                request.url.encodedPath.endsWith("/api/v1/sync/batch") -> {
                    capturedBatch = json.decodeFromString<SyncBatchRequest>(
                        (request.body as TextContent).text,
                    )
                    respond(
                        content = """{"results":[{"mutation_id":"${mutation.mutationId}","status":"APPLIED"}]}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
                else -> error("Unexpected request: ${request.url}")
            }
        })

        val cleanedPaths = mutableListOf<String>()
        val auth: suspend () -> SyncBatchAuth = { SyncBatchAuth("jwt-token", "ranch-1") }
        val engine = OfflineSyncEngine(
            queue = queue,
            api = KtorSyncBatchApi.withAuth(client, "https://api.baapp.mx", auth = auth),
            pendingProvider = { queue.pendingForAccount("dueno") },
            mediaUploadApi = KtorMediaUploadApi.withAuth(client, "https://api.baapp.mx", auth = auth),
            readPhotoBytes = { webpBytes },
            onPhotoSynced = { cleanedPaths += it },
        )

        val outcome = engine.syncPending()

        assertEquals(SyncOutcome.Success(syncedCount = 1, failedCount = 0), outcome)
        assertEquals(
            listOf(
                "/api/v1/media/presigned-upload",
                "/bucket/r1/births/p1.webp",
                "/api/v1/sync/batch",
            ),
            requests.map { it.url.encodedPath },
        )
        val payloadObj = capturedBatch!!.mutations.single().payload.jsonObject
        assertEquals("r1/births/p1.webp", payloadObj["s3Key"]?.jsonPrimitive?.contentOrNull)
        assertEquals("r1/births/p1.webp", payloadObj["evidencePhotoS3Key"]?.jsonPrimitive?.contentOrNull)
        assertEquals(listOf("/app/files/pending_birth_photos/photo_1.webp"), cleanedPaths)
        assertEquals(0L, queue.pendingCountForAccount("dueno"))
    }

    @Test
    fun retryAfterBatchFailureReusesPersistedS3KeyWithoutReuploadingPhoto() = runTest {
        val mutation = queue.writeAndEnqueue(
            entityType = SyncEntityType.ANIMAL,
            operation = SyncOperation.CREATE,
            payloadJson = """{"id":"a1","photoS3Key":null}""",
            localPhotoPath = "/app/files/pending_animal_photos/animal_1.jpg",
            accountId = "dueno",
        ) {
            insertAnimal("a1", "A-001", "2026-11-22T15:30:05.000Z")
        }

        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        var presignCalls = 0
        var s3PutCalls = 0
        var batchCalls = 0

        val client = HttpClient(MockEngine { request ->
            when {
                request.url.encodedPath.endsWith("/api/v1/media/presigned-upload") -> {
                    presignCalls += 1
                    respond(
                        content = """{"uploadUrl":"https://s3.us-east-2.amazonaws.com/bucket/r1/animals/a1.jpg","s3Key":"r1/animals/a1.jpg","expiresInSeconds":300}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
                request.url.host.contains("amazonaws.com") -> {
                    s3PutCalls += 1
                    respond(content = "", status = HttpStatusCode.OK)
                }
                request.url.encodedPath.endsWith("/api/v1/sync/batch") -> {
                    batchCalls += 1
                    if (batchCalls == 1) {
                        respondError(HttpStatusCode.ServiceUnavailable)
                    } else {
                        val batch = json.decodeFromString<SyncBatchRequest>((request.body as TextContent).text)
                        val obj = batch.mutations.single().payload.jsonObject
                        assertEquals("r1/animals/a1.jpg", obj["photoS3Key"]?.jsonPrimitive?.contentOrNull)
                        respond(
                            content = """{"results":[{"mutation_id":"${mutation.mutationId}","status":"APPLIED"}]}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                    }
                }
                else -> error("Unexpected request: ${request.url}")
            }
        })

        val engine = OfflineSyncEngine(
            queue = queue,
            api = KtorSyncBatchApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            pendingProvider = { queue.pendingForAccount("dueno") },
            mediaUploadApi = KtorMediaUploadApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            readPhotoBytes = { jpegBytes },
        )

        val first = engine.syncPending()
        assertIs<SyncOutcome.RetryLater>(first)
        assertEquals(1, presignCalls)
        assertEquals(1, s3PutCalls)
        assertEquals(1, batchCalls)

        val second = engine.syncPending()
        assertEquals(SyncOutcome.Success(syncedCount = 1, failedCount = 0), second)
        assertEquals(1, presignCalls, "No debe pedir otra URL pre-firmada si el s3Key ya se persistió")
        assertEquals(1, s3PutCalls, "No debe volver a subir la foto a S3 si ya se subió")
        assertEquals(2, batchCalls)
        assertEquals(
            "r1/animals/a1.jpg",
            database.oviAppDatabaseQueries.selectAnimalById("a1").executeAsOne().photo_s3_key,
        )
    }

    @Test
    fun failedS3PutReturnsRetryLaterAndDoesNotSendBatch() = runTest {
        queue.writeAndEnqueue(
            entityType = SyncEntityType.BIRTH_EVENT,
            operation = SyncOperation.CREATE,
            payloadJson = """{"id":"b1"}""",
            localPhotoPath = "/app/files/pending_birth_photos/photo_1.jpg",
            accountId = "dueno",
        ) {}

        var batchCalled = false
        val client = HttpClient(MockEngine { request ->
            when {
                request.url.encodedPath.endsWith("/api/v1/media/presigned-upload") -> {
                    respond(
                        content = """{"uploadUrl":"https://s3.us-east-2.amazonaws.com/bucket/r1/births/p1.jpg","s3Key":"r1/births/p1.jpg","expiresInSeconds":300}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
                request.url.host.contains("amazonaws.com") -> respondError(HttpStatusCode.InternalServerError)
                request.url.encodedPath.endsWith("/api/v1/sync/batch") -> {
                    batchCalled = true
                    respondError(HttpStatusCode.InternalServerError)
                }
                else -> error("Unexpected request: ${request.url}")
            }
        })

        val engine = OfflineSyncEngine(
            queue = queue,
            api = KtorSyncBatchApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            pendingProvider = { queue.pendingForAccount("dueno") },
            mediaUploadApi = KtorMediaUploadApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            readPhotoBytes = { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x00) },
        )

        val outcome = engine.syncPending()
        assertIs<SyncOutcome.RetryLater>(outcome)
        assertTrue(!batchCalled, "El lote no debe enviarse si falló la subida a S3")
        assertEquals(1L, queue.pendingCountForAccount("dueno"))
    }

    @Test
    fun unauthorizedPresignReturnsNotAuthenticated() = runTest {
        queue.writeAndEnqueue(
            entityType = SyncEntityType.BIRTH_EVENT,
            operation = SyncOperation.CREATE,
            payloadJson = """{"id":"b1"}""",
            localPhotoPath = "/app/files/pending_birth_photos/photo_1.jpg",
            accountId = "dueno",
        ) {}

        val presignPaths = mutableListOf<String>()
        val client = HttpClient(MockEngine { request ->
            if (request.url.encodedPath.endsWith("/api/v1/media/presigned-upload")) {
                presignPaths += request.url.encodedPath
                respondError(HttpStatusCode.Unauthorized)
            } else {
                error("Unexpected request: ${request.url}")
            }
        })
        val engine = OfflineSyncEngine(
            queue = queue,
            api = KtorSyncBatchApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            pendingProvider = { queue.pendingForAccount("dueno") },
            mediaUploadApi = KtorMediaUploadApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            readPhotoBytes = { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x00) },
        )

        assertEquals(SyncOutcome.NotAuthenticated, engine.syncPending())
        assertEquals(listOf("/api/v1/media/presigned-upload"), presignPaths)
    }

    @Test
    fun missingLocalPhotoDefersItsMutationAndDependentsWithoutBlockingIndependentMutations() = runTest {
        val mMissing = queue.writeAndEnqueue(
            entityType = SyncEntityType.ANIMAL,
            operation = SyncOperation.CREATE,
            payloadJson = """{"id":"a-missing","photoS3Key":null}""",
            localPhotoPath = "/app/files/pending_animal_photos/missing.jpg",
            accountId = "dueno",
        ) {
            insertAnimal("a-missing", "A-MISS", "2026-11-22T15:30:05.000Z")
        }
        val mDependent = queue.writeAndEnqueue(
            entityType = SyncEntityType.WEIGHT_MEASUREMENT,
            operation = SyncOperation.CREATE,
            payloadJson = """{"id":"w-dep","animalId":"a-missing"}""",
            accountId = "dueno",
        ) {}
        val mTransitive = queue.writeAndEnqueue(
            entityType = SyncEntityType.ANIMAL,
            operation = SyncOperation.UPDATE,
            payloadJson = """{"id":"w-dep","animalId":"a-transitive"}""",
            accountId = "dueno",
        ) {}
        val mTransitiveChild = queue.writeAndEnqueue(
            entityType = SyncEntityType.WEIGHT_MEASUREMENT,
            operation = SyncOperation.CREATE,
            payloadJson = """{"id":"w-trans","animalId":"a-transitive"}""",
            accountId = "dueno",
        ) {}
        val mIndependent = queue.writeAndEnqueue(
            entityType = SyncEntityType.ANIMAL,
            operation = SyncOperation.CREATE,
            payloadJson = """{"id":"a-ok"}""",
            accountId = "dueno",
        ) {
            insertAnimal("a-ok", "A-OK", "2026-11-22T15:30:06.000Z")
        }

        var sentBatchIds: List<String> = emptyList()
        val client = HttpClient(MockEngine { request ->
            if (request.url.encodedPath.endsWith("/api/v1/sync/batch")) {
                val batch = json.decodeFromString<SyncBatchRequest>((request.body as TextContent).text)
                sentBatchIds = batch.mutations.map { it.mutationId }
                respond(
                    content = """{"results":[{"mutation_id":"${mIndependent.mutationId}","status":"APPLIED"}]}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            } else {
                error("Unexpected request: ${request.url}")
            }
        })

        val engine = OfflineSyncEngine(
            queue = queue,
            api = KtorSyncBatchApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            pendingProvider = { queue.pendingForAccount("dueno") },
            mediaUploadApi = KtorMediaUploadApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            readPhotoBytes = { null },
        )

        val outcome = engine.syncPending()
        assertEquals(SyncOutcome.Success(syncedCount = 1, failedCount = 0, missingPhotoCount = 1), outcome)
        assertEquals(listOf(mIndependent.mutationId), sentBatchIds)
        assertEquals(
            listOf(mMissing.mutationId, mDependent.mutationId, mTransitive.mutationId, mTransitiveChild.mutationId),
            queue.pendingForAccount("dueno").map { it.mutationId },
        )
    }

    @Test
    fun photoReadIoExceptionReturnsRetryLater() = runTest {
        queue.writeAndEnqueue(
            entityType = SyncEntityType.BIRTH_EVENT,
            operation = SyncOperation.CREATE,
            payloadJson = """{"id":"b1"}""",
            localPhotoPath = "/app/files/pending_birth_photos/photo_1.jpg",
            accountId = "dueno",
        ) {}

        val engine = OfflineSyncEngine(
            queue = queue,
            api = KtorSyncBatchApi(HttpClient(MockEngine { error("No network") }), "https://api.baapp.mx", { "jwt" }),
            pendingProvider = { queue.pendingForAccount("dueno") },
            mediaUploadApi = KtorMediaUploadApi(HttpClient(MockEngine { error("No network") }), "https://api.baapp.mx", { "jwt" }),
            readPhotoBytes = { throw IllegalStateException("I/O error") },
        )

        assertIs<SyncOutcome.RetryLater>(engine.syncPending())
    }

    @Test
    fun twoConfirmedPhotoMutationsOnSameAnimalRetainLaterConfirmedPhotoKeyEvenIfClockMovesBackward() = runTest {
        var clockMillis = 1_795_361_405_000L
        val timedQueue = PendingSyncQueue(database, nowMillis = { clockMillis })
        val m1 = timedQueue.writeAndEnqueue(
            entityType = SyncEntityType.ANIMAL,
            operation = SyncOperation.CREATE,
            payloadJson = """{"id":"a-two","photoS3Key":null}""",
            localPhotoPath = "/app/files/pending_animal_photos/photo_v1.jpg",
            accountId = "dueno",
        ) {
            insertAnimal("a-two", "A-002", "2026-11-22T15:30:05.000Z")
        }
        // Reloj retrocede 10s, pero la secuencia causal es mayor que m1.
        clockMillis -= 10_000L
        val m2 = timedQueue.writeAndEnqueue(
            entityType = SyncEntityType.ANIMAL,
            operation = SyncOperation.UPDATE,
            payloadJson = """{"id":"a-two","photoS3Key":null}""",
            localPhotoPath = "/app/files/pending_animal_photos/photo_v2.jpg",
            accountId = "dueno",
        ) {}

        var presignIndex = 0
        val client = HttpClient(MockEngine { request ->
            when {
                request.url.encodedPath.endsWith("/api/v1/media/presigned-upload") -> {
                    presignIndex += 1
                    val key = "r1/animals/photo_v$presignIndex.jpg"
                    respond(
                        content = """{"uploadUrl":"https://s3.us-east-2.amazonaws.com/bucket/$key","s3Key":"$key","expiresInSeconds":300}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
                request.url.host.contains("amazonaws.com") -> respond(content = "", status = HttpStatusCode.OK)
                request.url.encodedPath.endsWith("/api/v1/sync/batch") -> respond(
                    content = """
                        {
                          "results": [
                            {"mutation_id":"${m1.mutationId}","status":"APPLIED"},
                            {"mutation_id":"${m2.mutationId}","status":"APPLIED"}
                          ]
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
                else -> error("Unexpected request: ${request.url}")
            }
        })

        val engine = OfflineSyncEngine(
            queue = timedQueue,
            api = KtorSyncBatchApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            pendingProvider = { timedQueue.pendingForAccount("dueno") },
            mediaUploadApi = KtorMediaUploadApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            readPhotoBytes = { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x00) },
        )

        val outcome = engine.syncPending()
        assertEquals(SyncOutcome.Success(syncedCount = 2, failedCount = 0), outcome)
        assertEquals(0L, timedQueue.pendingCountForAccount("dueno"))
        assertEquals(
            "r1/animals/photo_v2.jpg",
            database.oviAppDatabaseQueries.selectAnimalById("a-two").executeAsOne().photo_s3_key,
        )
    }

    @Test
    fun olderConfirmationCannotRestorePhotoAfterLocalRemoval() = runTest {
        val m1 = queue.writeAndEnqueue(
            entityType = SyncEntityType.ANIMAL,
            operation = SyncOperation.CREATE,
            payloadJson = """{"id":"a-cleared","photoS3Key":null}""",
            localPhotoPath = "/app/files/pending_animal_photos/photo_v1.jpg",
            accountId = "dueno",
        ) {
            insertAnimal("a-cleared", "A-003", "2026-11-22T15:30:05.000Z")
        }
        val m2 = queue.writeAndEnqueue(
            entityType = SyncEntityType.ANIMAL,
            operation = SyncOperation.UPDATE,
            payloadJson = """{"id":"a-cleared","photoS3Key":null}""",
            localPhotoPath = null,
            accountId = "dueno",
        ) {
            database.oviAppDatabaseQueries.updateAnimalPhotoSequence(photoSequence = 999L, id = "a-cleared")
        }
        database.oviAppDatabaseQueries.updateAnimalPhotoSequence(photoSequence = m2.sequence, id = "a-cleared")

        val client = HttpClient(MockEngine { request ->
            when {
                request.url.encodedPath.endsWith("/api/v1/media/presigned-upload") -> respond(
                    content = """{"uploadUrl":"https://s3.us-east-2.amazonaws.com/bucket/r1/animals/old.jpg","s3Key":"r1/animals/old.jpg","expiresInSeconds":300}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
                request.url.host.contains("amazonaws.com") -> respond(content = "", status = HttpStatusCode.OK)
                request.url.encodedPath.endsWith("/api/v1/sync/batch") -> respond(
                    content = """
                        {
                          "results": [
                            {"mutation_id":"${m1.mutationId}","status":"APPLIED"},
                            {"mutation_id":"${m2.mutationId}","status":"APPLIED"}
                          ]
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
                else -> error("Unexpected request: ${request.url}")
            }
        })

        val engine = OfflineSyncEngine(
            queue = queue,
            api = KtorSyncBatchApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            pendingProvider = { queue.pendingForAccount("dueno") },
            mediaUploadApi = KtorMediaUploadApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            readPhotoBytes = { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x00) },
        )

        val outcome = engine.syncPending()
        assertEquals(SyncOutcome.Success(syncedCount = 2, failedCount = 0), outcome)
        assertNull(
            database.oviAppDatabaseQueries.selectAnimalById("a-cleared").executeAsOne().photo_s3_key,
            "Una confirmación previa no debe restaurar la foto tras haberla quitado localmente",
        )
    }

    @Test
    fun metadataOnlyEditAfterPendingPhotoReusesUploadedKeyWithoutDuplicateUpload() = runTest {
        val m1 = queue.writeAndEnqueue(
            entityType = SyncEntityType.ANIMAL,
            operation = SyncOperation.CREATE,
            payloadJson = """{"id":"a-meta","photoS3Key":null}""",
            localPhotoPath = "/app/files/pending_animal_photos/photo_1.jpg",
            accountId = "dueno",
        ) {
            insertAnimal("a-meta", "A-004", "2026-11-22T15:30:05.000Z")
        }
        val m2 = queue.writeAndEnqueue(
            entityType = SyncEntityType.ANIMAL,
            operation = SyncOperation.UPDATE,
            payloadJson = """{"animalId":"a-meta","photoS3Key":null}""",
            localPhotoPath = "/app/files/pending_animal_photos/photo_1.jpg",
            accountId = "dueno",
        ) {}

        var presignCalls = 0
        var lastBatch: SyncBatchRequest? = null
        val client = HttpClient(MockEngine { request ->
            when {
                request.url.encodedPath.endsWith("/api/v1/media/presigned-upload") -> {
                    presignCalls += 1
                    respond(
                        content = """{"uploadUrl":"https://s3.us-east-2.amazonaws.com/bucket/r1/animals/p1.jpg","s3Key":"r1/animals/p1.jpg","expiresInSeconds":300}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
                request.url.host.contains("amazonaws.com") -> respond(content = "", status = HttpStatusCode.OK)
                request.url.encodedPath.endsWith("/api/v1/sync/batch") -> {
                    lastBatch = json.decodeFromString<SyncBatchRequest>((request.body as TextContent).text)
                    respond(
                        content = """
                            {
                              "results": [
                                {"mutation_id":"${m1.mutationId}","status":"APPLIED"},
                                {"mutation_id":"${m2.mutationId}","status":"APPLIED"}
                              ]
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
                else -> error("Unexpected request: ${request.url}")
            }
        })

        val engine = OfflineSyncEngine(
            queue = queue,
            api = KtorSyncBatchApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            pendingProvider = { queue.pendingForAccount("dueno") },
            mediaUploadApi = KtorMediaUploadApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            readPhotoBytes = { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x00) },
        )

        val outcome = engine.syncPending()
        assertEquals(SyncOutcome.Success(syncedCount = 2, failedCount = 0), outcome)
        assertEquals(1, presignCalls, "No debe subir la misma foto dos veces en la misma corrida")
        assertEquals(
            "r1/animals/p1.jpg",
            lastBatch!!.mutations[1].payload.jsonObject["photoS3Key"]?.jsonPrimitive?.contentOrNull,
        )
        assertEquals(
            "r1/animals/p1.jpg",
            database.oviAppDatabaseQueries.selectAnimalById("a-meta").executeAsOne().photo_s3_key,
        )
    }

    @Test
    fun retryWithMetadataMutationEnqueuedBetweenAttemptsReusesCheckpointedS3Key() = runTest {
        val m1 = queue.writeAndEnqueue(
            entityType = SyncEntityType.ANIMAL,
            operation = SyncOperation.CREATE,
            payloadJson = """{"id":"a-retry-meta","photoS3Key":null}""",
            localPhotoPath = "/app/files/pending_animal_photos/photo_1.jpg",
            accountId = "dueno",
        ) {
            insertAnimal("a-retry-meta", "A-005", "2026-11-22T15:30:05.000Z")
        }

        var presignCalls = 0
        var s3PutCalls = 0
        var batchCalls = 0
        var secondBatch: SyncBatchRequest? = null

        val client = HttpClient(MockEngine { request ->
            when {
                request.url.encodedPath.endsWith("/api/v1/media/presigned-upload") -> {
                    presignCalls += 1
                    respond(
                        content = """{"uploadUrl":"https://s3.us-east-2.amazonaws.com/bucket/r1/animals/p1.jpg","s3Key":"r1/animals/p1.jpg","expiresInSeconds":300}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
                request.url.host.contains("amazonaws.com") -> {
                    s3PutCalls += 1
                    respond(content = "", status = HttpStatusCode.OK)
                }
                request.url.encodedPath.endsWith("/api/v1/sync/batch") -> {
                    batchCalls += 1
                    if (batchCalls == 1) {
                        respondError(HttpStatusCode.ServiceUnavailable)
                    } else {
                        secondBatch = json.decodeFromString<SyncBatchRequest>((request.body as TextContent).text)
                        val results = secondBatch!!.mutations.joinToString(",") {
                            """{"mutation_id":"${it.mutationId}","status":"APPLIED"}"""
                        }
                        respond(
                            content = """{"results":[$results]}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                    }
                }
                else -> error("Unexpected request: ${request.url}")
            }
        })

        val engine = OfflineSyncEngine(
            queue = queue,
            api = KtorSyncBatchApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            pendingProvider = { queue.pendingForAccount("dueno") },
            mediaUploadApi = KtorMediaUploadApi(client, "https://api.baapp.mx", accessToken = { "jwt-token" }),
            readPhotoBytes = { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x00) },
        )

        assertIs<SyncOutcome.RetryLater>(engine.syncPending())
        assertEquals(1, presignCalls)
        assertEquals(1, s3PutCalls)

        // Entre el primer fallo y el reintento se encola una edición de metadatos con la misma foto pendiente.
        val m2 = queue.writeAndEnqueue(
            entityType = SyncEntityType.ANIMAL,
            operation = SyncOperation.UPDATE,
            payloadJson = """{"animalId":"a-retry-meta","photoS3Key":null}""",
            localPhotoPath = "/app/files/pending_animal_photos/photo_1.jpg",
            accountId = "dueno",
        ) {}

        val retryOutcome = engine.syncPending()
        assertEquals(SyncOutcome.Success(syncedCount = 2, failedCount = 0), retryOutcome)
        assertEquals(1, presignCalls, "El reintento no debe volver a pedir URL pre-firmada")
        assertEquals(1, s3PutCalls, "El reintento no debe volver a subir la foto a S3")
        assertEquals(listOf(m1.mutationId, m2.mutationId), secondBatch!!.mutations.map { it.mutationId })
        assertEquals(
            "r1/animals/p1.jpg",
            secondBatch!!.mutations[1].payload.jsonObject["photoS3Key"]?.jsonPrimitive?.contentOrNull,
        )
    }

    private fun insertAnimal(id: String, folio: String, updatedAt: String) {
        database.oviAppDatabaseQueries.insertAnimal(
            id = id,
            ranch_id = "r1",
            folio_interno = folio,
            siniiga_chip = null,
            registro_uno = null,
            adn = null,
            breed = "DORPER",
            color = "Blanco",
            sex = "FEMALE",
            birth_date = "2026-01-01",
            weaning_date = null,
            parturition_type = "SIMPLE",
            conception_method = "MN",
            sire_id = null,
            dam_id = null,
            external_sire_folio = null,
            external_dam_folio = null,
            entry_reason = "BIRTH",
            criador_name = null,
            photo_s3_key = null,
            birth_event_id = null,
            mortality_date = null,
            mortality_cause = null,
            life_stage = "LAMB_LACTATING",
            reproductive_status = "EMPTY",
            status = "ACTIVE",
            updated_at = updatedAt,
        )
    }
}
