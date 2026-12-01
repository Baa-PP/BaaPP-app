package com.agrotech.oviapp.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.agrotech.oviapp.auth.data.TokenRefreshInterceptor
import com.agrotech.oviapp.auth.domain.AuthSession
import com.agrotech.oviapp.auth.domain.SessionStorage
import com.agrotech.oviapp.db.OviAppDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class OfflineSyncEngineTest {

    private lateinit var database: OviAppDatabase
    private lateinit var queue: PendingSyncQueue
    private var nowMillis = 1_795_361_405_000L
    private val json = Json { ignoreUnknownKeys = true }

    @BeforeTest
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        OviAppDatabase.Schema.create(driver)
        database = OviAppDatabase(driver)
        queue = PendingSyncQueue(database, nowMillis = { nowMillis }, currentAccountId = { "test-account" })
    }

    @Test
    fun sendsOrderedBatchToSyncEndpointAndMarksSyncedByMutationId() = runTest {
        val m1 = queue.writeAndEnqueue(SyncEntityType.ANIMAL, SyncOperation.CREATE, """{"id":"a1"}""") {}
        val m2 = queue.writeAndEnqueue(SyncEntityType.BIRTH_EVENT, SyncOperation.CREATE, """{"id":"b1"}""") {}
        val m3 = queue.writeAndEnqueue(SyncEntityType.WEIGHT_MEASUREMENT, SyncOperation.CREATE, """{"id":"w1"}""") {}

        var capturedMethod: HttpMethod? = null
        var capturedUrl: String? = null
        var capturedAuth: String? = null
        var capturedBody: SyncBatchRequest? = null

        val api = KtorSyncBatchApi(
            httpClient = HttpClient(MockEngine { request ->
                capturedMethod = request.method
                capturedUrl = request.url.toString()
                capturedAuth = request.headers[HttpHeaders.Authorization]
                capturedBody = json.decodeFromString<SyncBatchRequest>((request.body as TextContent).text)
                respond(
                    content = """
                        {
                          "results": [
                            {"mutation_id": "${m1.mutationId}", "status": "APPLIED"},
                            {"mutation_id": "${m2.mutationId}", "status": "DUPLICATE"},
                            {"mutation_id": "${m3.mutationId}", "status": "APPLIED"}
                          ]
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            }),
            baseUrl = "https://api.baapp.mx/api/v1",
            accessToken = { "jwt-token" },
        )

        val engine = OfflineSyncEngine(queue = queue, api = api)
        val outcome = engine.syncPending()

        assertEquals(SyncOutcome.Success(syncedCount = 3, failedCount = 0), outcome)
        assertEquals(HttpMethod.Post, capturedMethod)
        assertEquals("https://api.baapp.mx/api/v1/sync/batch", capturedUrl)
        assertEquals("Bearer jwt-token", capturedAuth)
        assertEquals(
            listOf(m1.mutationId, m2.mutationId, m3.mutationId),
            capturedBody?.mutations?.map { it.mutationId },
        )
        assertEquals(0L, queue.pendingCount())
    }

    @Test
    fun retryAfterFailureDoesNotResendAlreadySyncedChunks() = runTest {
        val m1 = queue.writeAndEnqueue(SyncEntityType.ANIMAL, SyncOperation.CREATE, """{"id":"a1"}""") {}
        val m2 = queue.writeAndEnqueue(SyncEntityType.WEIGHT_MEASUREMENT, SyncOperation.CREATE, """{"id":"w1"}""") {}

        var callCount = 0
        val sentBatches = mutableListOf<List<String>>()
        val api = KtorSyncBatchApi(
            httpClient = HttpClient(MockEngine { request ->
                callCount += 1
                val body = json.decodeFromString<SyncBatchRequest>((request.body as TextContent).text)
                sentBatches += body.mutations.map { it.mutationId }
                when (callCount) {
                    1 -> respond(
                        content = """{"results":[{"mutation_id":"${m1.mutationId}","status":"APPLIED"}]}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                    2 -> respondError(HttpStatusCode.ServiceUnavailable)
                    else -> respond(
                        content = """{"results":[{"mutation_id":"${m2.mutationId}","status":"ALREADY_PROCESSED"}]}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            }),
            baseUrl = "https://api.baapp.mx",
            accessToken = { "jwt-token" },
        )

        val engine = OfflineSyncEngine(queue = queue, api = api, batchSize = 1)

        val firstAttempt = engine.syncPending()
        assertIs<SyncOutcome.RetryLater>(firstAttempt)
        assertEquals(listOf(m2.mutationId), queue.pending().map { it.mutationId })

        val secondAttempt = engine.syncPending()
        assertEquals(SyncOutcome.Success(syncedCount = 1, failedCount = 0), secondAttempt)
        assertEquals(0L, queue.pendingCount())
        assertEquals(listOf(listOf(m1.mutationId), listOf(m2.mutationId), listOf(m2.mutationId)), sentBatches)
    }

    @Test
    fun returnsNothingToSyncOrNotAuthenticatedWithoutCallingApi() = runTest {
        var called = false
        val api = object : SyncBatchApi {
            override suspend fun sendBatch(request: SyncBatchRequest): SyncBatchResponse {
                called = true
                return SyncBatchResponse()
            }
        }
        val engine = OfflineSyncEngine(queue = queue, api = api)

        assertEquals(SyncOutcome.NothingToSync, engine.syncPending())
        queue.writeAndEnqueue(SyncEntityType.ANIMAL, SyncOperation.CREATE, "{}") {}
        assertEquals(SyncOutcome.NotAuthenticated, engine.syncPending(isAuthenticated = { false }))
        assertTrue(!called)
    }

    @Test
    fun partialChunkConfirmationRetainsSyncedMarksAndReturnsRetryLaterBeforeNextChunk() = runTest {
        val m1 = queue.writeAndEnqueue(SyncEntityType.ANIMAL, SyncOperation.CREATE, """{"id":"a1"}""") {}
        val m2 = queue.writeAndEnqueue(SyncEntityType.ANIMAL, SyncOperation.CREATE, """{"id":"a2"}""") {}
        val m3 = queue.writeAndEnqueue(SyncEntityType.WEIGHT_MEASUREMENT, SyncOperation.CREATE, """{"id":"w1"}""") {}

        var callCount = 0
        val api = KtorSyncBatchApi(
            httpClient = HttpClient(MockEngine {
                callCount += 1
                respond(
                    content = """
                        {
                          "results": [
                            {"mutation_id": "${m1.mutationId}", "status": "APPLIED"},
                            {"mutation_id": "${m2.mutationId}", "status": "FAILED", "error": "transient"}
                          ]
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            }),
            baseUrl = "https://api.baapp.mx",
            accessToken = { "jwt-token" },
        )

        val engine = OfflineSyncEngine(queue = queue, api = api, batchSize = 2)
        val outcome = engine.syncPending()

        assertIs<SyncOutcome.RetryLater>(outcome)
        assertEquals(1, callCount, "No debe avanzar al segundo lote si el primero tuvo un fallo")
        assertEquals(listOf(m2.mutationId, m3.mutationId), queue.pending().map { it.mutationId })
    }

    @Test
    fun pendingForAccountExcludesNullOwnerAndOtherAccounts() {
        val qAlice = PendingSyncQueue(database, nowMillis = { nowMillis }, currentAccountId = { "alice" })
        val qBob = PendingSyncQueue(database, nowMillis = { nowMillis }, currentAccountId = { "bob" })
        val qAnon = PendingSyncQueue(database, nowMillis = { nowMillis }, currentAccountId = { null }, allowUnownedWrites = true)

        val a1 = qAlice.writeAndEnqueue(SyncEntityType.ANIMAL, SyncOperation.CREATE, "{}") {}
        qBob.writeAndEnqueue(SyncEntityType.ANIMAL, SyncOperation.CREATE, "{}") {}
        qAnon.writeAndEnqueue(SyncEntityType.ANIMAL, SyncOperation.CREATE, "{}") {}

        assertEquals(listOf(a1.mutationId), queue.pendingForAccount("alice").map { it.mutationId })
        assertEquals(1L, queue.pendingCountForAccount("alice"))
        assertEquals(1L, queue.unownedPendingCount())
        assertEquals(emptyList(), queue.pendingForAccount(null))
        assertEquals(0L, queue.pendingCountForAccount(null))

        val claimed = queue.claimUnownedPendingForAccount("alice")
        assertEquals(1L, claimed)
        assertEquals(0L, queue.unownedPendingCount())
        assertEquals(2L, queue.pendingCountForAccount("alice"))
    }

    @Test
    fun stopsBeforeSendingNextChunkWhenSessionAccountChangesMidRun() = runTest {
        val qAlice = PendingSyncQueue(database, nowMillis = { nowMillis }, currentAccountId = { "alice" })
        val m1 = qAlice.writeAndEnqueue(SyncEntityType.ANIMAL, SyncOperation.CREATE, """{"id":"a1"}""") {}
        qAlice.writeAndEnqueue(SyncEntityType.ANIMAL, SyncOperation.CREATE, """{"id":"a2"}""") {}

        var activeAccount = "alice"
        var callCount = 0
        val api = KtorSyncBatchApi(
            httpClient = HttpClient(MockEngine {
                callCount += 1
                // Simula cambio de cuenta después del primer lote.
                activeAccount = "bob"
                respond(
                    content = """{"results":[{"mutation_id":"${m1.mutationId}","status":"APPLIED"}]}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            }),
            baseUrl = "https://api.baapp.mx",
            accessToken = { if (activeAccount == "alice") "alice-jwt" else null },
        )

        val engine = OfflineSyncEngine(
            queue = queue,
            api = api,
            batchSize = 1,
            pendingProvider = { queue.pendingForAccount("alice") },
        )
        val outcome = engine.syncPending(isAuthenticated = { activeAccount == "alice" })

        assertEquals(SyncOutcome.NotAuthenticated, outcome)
        assertEquals(1, callCount, "No debe enviar el segundo lote tras cambiar de cuenta")
    }

    @Test
    fun sendsBearerTokenAndActiveRanchHeaderAtomicallyFromAuthSnapshot() = runTest {
        val qAlice = PendingSyncQueue(database, nowMillis = { nowMillis }, currentAccountId = { "alice" })
        val m1 = qAlice.writeAndEnqueue(SyncEntityType.ANIMAL, SyncOperation.CREATE, """{"id":"a1"}""") {}

        val sessionStorage = object : SessionStorage {
            private var session: AuthSession? = AuthSession(
                accessToken = "alice-jwt",
                refreshToken = "alice-refresh",
                username = "alice",
                role = "OWNER",
                ranchId = "ranch-alice",
                sessionId = "sess-alice",
            )
            override fun saveSession(session: AuthSession) { this.session = session }
            override fun getSession(): AuthSession? = session
            override fun clearSession() { session = null }
            override fun hasSession(): Boolean = session != null
            override fun updateSessionIfMatches(
                expectedSessionId: String,
                expectedRefreshToken: String?,
                expectedAccessToken: String?,
                transform: (AuthSession) -> AuthSession,
            ): Boolean = false
            override fun clearSessionIfMatches(
                expectedSessionId: String,
                expectedRefreshToken: String?,
                expectedAccessToken: String?,
            ): Boolean = false
        }

        var observedAuth: String? = null
        var observedRanch: String? = null
        val client = HttpClient(MockEngine { request ->
            observedAuth = request.headers[HttpHeaders.Authorization]
            observedRanch = request.headers[TokenRefreshInterceptor.HEADER_ACTIVE_RANCH_ID]
            respond(
                content = """{"results":[{"mutation_id":"${m1.mutationId}","status":"APPLIED"}]}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        })
        TokenRefreshInterceptor(
            sessionStorage = sessionStorage,
            baseUrl = "https://api.baapp.mx/api/v1",
            refreshClient = HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        ).attachTo(client)

        val api = KtorSyncBatchApi.withAuth(
            httpClient = client,
            baseUrl = "https://api.baapp.mx/api/v1",
        ) {
            val snapshot = sessionStorage.getSession()
            // Simula cambio concurrente de sesión justo después de tomar el snapshot:
            // el lote debe seguir usando token+rancho coherentes de `snapshot`.
            sessionStorage.saveSession(
                AuthSession(
                    accessToken = "bob-jwt",
                    username = "bob",
                    role = "OWNER",
                    ranchId = "ranch-bob",
                    sessionId = "sess-bob",
                )
            )
            snapshot?.let { SyncBatchAuth(accessToken = it.accessToken, ranchId = it.ranchId) }
        }

        val engine = OfflineSyncEngine(queue = queue, api = api, pendingProvider = { queue.pendingForAccount("alice") })
        val outcome = engine.syncPending()

        assertEquals(SyncOutcome.Success(syncedCount = 1, failedCount = 0), outcome)
        assertEquals("Bearer alice-jwt", observedAuth)
        assertEquals("ranch-alice", observedRanch)
    }

    @Test
    fun http401And403MapToNotAuthenticatedWithoutRetryingIndefinitely() = runTest {
        queue.writeAndEnqueue(SyncEntityType.ANIMAL, SyncOperation.CREATE, """{"id":"a1"}""") {}
        queue.writeAndEnqueue(SyncEntityType.ANIMAL, SyncOperation.CREATE, """{"id":"a2"}""") {}

        for (status in listOf(HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden)) {
            var calls = 0
            val api = KtorSyncBatchApi.withAuth(
                httpClient = HttpClient(MockEngine {
                    calls += 1
                    respondError(status)
                }),
                baseUrl = "https://api.baapp.mx/api/v1",
            ) { SyncBatchAuth(accessToken = "jwt-token", ranchId = "ranch-1") }

            val engine = OfflineSyncEngine(queue = queue, api = api, batchSize = 1)
            val outcome = engine.syncPending()

            assertEquals(SyncOutcome.NotAuthenticated, outcome)
            assertEquals(1, calls, "HTTP ${status.value} must abort immediately and stop WorkManager retries")
            assertEquals(2L, queue.pendingCount())
        }
    }
}
