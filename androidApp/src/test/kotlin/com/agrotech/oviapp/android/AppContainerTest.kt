package com.agrotech.oviapp.android

import app.cash.sqldelight.db.SqlDriver
import com.agrotech.oviapp.auth.domain.AuthRepository
import com.agrotech.oviapp.auth.domain.AuthService
import com.agrotech.oviapp.auth.domain.AuthSession
import com.agrotech.oviapp.auth.domain.SessionStorage
import com.agrotech.oviapp.notifications.DeviceTokenRequest
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AppContainerTest {

    @Test
    fun resetSessionCacheKeepsAuthRepositoryAliveForNextLoginWhileClosingHttpClient() = runBlocking {
        val prefsBacking = AtomicReference<AuthSession?>(
            AuthSession(
                accessToken = "tok-1",
                refreshToken = "ref-1",
                username = "alice",
                role = "OWNER",
                ranchId = "r1",
                sessionId = "s1",
            )
        )
        val createdServices = mutableListOf<FakeAuthService>()
        val createdClients = mutableListOf<HttpClient>()
        val container = AppContainer(
            createDatabaseDriver = { dummySqlDriver() },
            createSessionStorage = { BackingSessionStorage(prefsBacking, generation = 1) },
            createAuthService = { FakeAuthService().also { createdServices += it } },
            createHttpClient = { _ ->
                HttpClient(MockEngine { respond("", HttpStatusCode.NoContent) }).also { createdClients += it }
            },
            deleteSessionPrefs = {
                prefsBacking.set(null)
                true
            },
            ioDispatcher = Dispatchers.Unconfined,
            apiBaseUrlProvider = { "https://api.baapp.mx/api/v1" },
        )

        val depsBeforeLogout = container.appDependencies()
        container.registerDeviceToken(DeviceTokenRequest("fcm-1"), expectedAccountId = "alice")
        assertEquals(1, createdClients.size)
        assertTrue(createdClients.single().isActive)

        // Logout ordinario: cierra HttpClient autenticado pero mantiene vivo AuthRepository.
        depsBeforeLogout.authRepository.logout()
        container.resetSessionCache()
        createdClients.single().coroutineContext[Job]?.join()

        assertFalse(createdClients.single().isActive)
        assertFalse(createdServices.single().wasClosed)
        assertSame(depsBeforeLogout.authRepository, container.appDependencies().authRepository)

        // El AuthRepository retenido por InitialState.Ready sigue funcionando en el siguiente login.
        val relogin = depsBeforeLogout.authRepository.login("bob", "secret")
        assertTrue(relogin.isSuccess)
        assertEquals("bob", prefsBacking.get()?.username)
    }

    @Test
    fun resetEncryptedSessionStorageClosesAuthRepositoryAndAtomicallyReopensCleanStorage() = runBlocking {
        val prefsBacking = AtomicReference<AuthSession?>(
            AuthSession(
                accessToken = "tok-old",
                username = "alice",
                role = "OWNER",
                ranchId = "r1",
                sessionId = "s1",
            )
        )
        val storageOpenCount = AtomicInteger(0)
        val createdServices = mutableListOf<FakeAuthService>()
        val deleteEntered = CountDownLatch(1)
        val allowDeleteFinish = CountDownLatch(1)

        val container = AppContainer(
            createDatabaseDriver = { dummySqlDriver() },
            createSessionStorage = {
                val gen = storageOpenCount.incrementAndGet()
                BackingSessionStorage(prefsBacking, generation = gen)
            },
            createAuthService = { FakeAuthService().also { createdServices += it } },
            createHttpClient = { _ -> HttpClient(MockEngine { respond("", HttpStatusCode.NoContent) }) },
            deleteSessionPrefs = {
                deleteEntered.countDown()
                assertTrue(allowDeleteFinish.await(5, TimeUnit.SECONDS))
                prefsBacking.set(null)
                true
            },
            ioDispatcher = Dispatchers.IO,
            apiBaseUrlProvider = { "https://api.baapp.mx/api/v1" },
        )

        val depsBefore = container.appDependencies()
        assertEquals(1, (container.sessionStorage() as BackingSessionStorage).generation)

        val resetThread = launch(Dispatchers.IO) {
            assertTrue(container.resetEncryptedSessionStorage())
        }
        assertTrue(deleteEntered.await(5, TimeUnit.SECONDS))

        val reopenedGen = AtomicInteger(-1)
        val workerReopen = Thread {
            reopenedGen.set((container.sessionStorage() as BackingSessionStorage).generation)
        }
        workerReopen.start()
        // Mientras borra, un worker concurrente no puede abrir ni cachear un wrapper previo al borrado.
        Thread.sleep(50)
        assertEquals(-1, reopenedGen.get())

        allowDeleteFinish.countDown()
        workerReopen.join(5_000)
        resetThread.join()

        assertEquals(2, reopenedGen.get())
        assertNull(container.currentSession())
        assertTrue(createdServices.single().wasClosed)
        assertNotSame(depsBefore.authRepository, container.appDependencies().authRepository)
    }

    @Test
    fun registerDeviceTokenBindsToCapturedAccountAndSkipsOnMismatchOrStaleGeneration() = runBlocking {
        val prefsBacking = AtomicReference<AuthSession?>(
            AuthSession(
                accessToken = "alice-jwt",
                username = " alice ",
                role = "OWNER",
                ranchId = "r1",
                sessionId = "s-alice",
            )
        )
        val sentAuthHeaders = mutableListOf<String?>()
        val container = AppContainer(
            createDatabaseDriver = { dummySqlDriver() },
            createSessionStorage = { BackingSessionStorage(prefsBacking, generation = 1) },
            createAuthService = { FakeAuthService() },
            createHttpClient = { _ ->
                HttpClient(MockEngine { request ->
                    sentAuthHeaders += request.headers[HttpHeaders.Authorization]
                    respond("", HttpStatusCode.NoContent)
                })
            },
            deleteSessionPrefs = { true },
            ioDispatcher = Dispatchers.Unconfined,
            apiBaseUrlProvider = { "https://api.baapp.mx/api/v1" },
        )

        // Cuenta coincide tras trim -> envía con el accessToken de esa instantánea.
        val sentAccount = container.registerDeviceToken(
            request = DeviceTokenRequest("fcm-tok"),
            expectedAccountId = "alice",
        )
        assertEquals("alice", sentAccount)
        assertEquals(listOf<String?>("Bearer alice-jwt"), sentAuthHeaders)

        // Generación inválida -> omite envío.
        val staleGen = container.registerDeviceToken(
            request = DeviceTokenRequest("fcm-tok"),
            expectedAccountId = "alice",
            isGenerationCurrent = { false },
        )
        assertNull(staleGen)
        assertEquals(1, sentAuthHeaders.size)

        // Cambia la sesión a Bob antes del envío -> omite envío.
        prefsBacking.set(
            AuthSession(
                accessToken = "bob-jwt",
                username = "bob",
                role = "OWNER",
                ranchId = "r2",
                sessionId = "s-bob",
            )
        )
        val mismatched = container.registerDeviceToken(
            request = DeviceTokenRequest("fcm-tok"),
            expectedAccountId = "alice",
        )
        assertNull(mismatched)
        assertEquals(1, sentAuthHeaders.size)
    }

    @Test
    fun performLogoutStillClearsInMemorySessionWhenCallerJobIsCancelledMidLogout() = runBlocking {
        val storage = BackingSessionStorage(
            AtomicReference(
                AuthSession(
                    accessToken = "tok",
                    username = "alice",
                    role = "OWNER",
                    ranchId = "r1",
                    sessionId = "s1",
                )
            ),
            generation = 1,
        )
        val logoutEntered = CompletableDeferred<Unit>()
        val allowLogoutFinish = CompletableDeferred<Unit>()
        val gatingStorage = object : SessionStorage by storage {
            override fun clearSession() {
                logoutEntered.complete(Unit)
                runBlocking { allowLogoutFinish.await() }
                storage.clearSession()
            }
        }
        val repo = AuthRepository(FakeAuthService(), gatingStorage)
        var sessionClearedInUi = false

        val parentJob = Job()
        val logoutJob = launch(parentJob, start = CoroutineStart.DEFAULT) {
            performLogout(repo, ioDispatcher = Dispatchers.IO) {
                sessionClearedInUi = true
            }
        }
        withTimeout(5_000) { logoutEntered.await() }
        parentJob.cancel()
        allowLogoutFinish.complete(Unit)
        logoutJob.join()

        assertNull(storage.getSession())
        assertTrue(sessionClearedInUi)
    }

    @Test
    fun appContainerConstructionDefersApiBaseUrlValidationUntilUsed() = runBlocking {
        val prefsBacking = AtomicReference<AuthSession?>(
            AuthSession(
                accessToken = "tok-1",
                username = "alice",
                role = "OWNER",
                ranchId = "r1",
                sessionId = "s1",
            )
        )
        // La construcción no debe lanzar SecurityException; solo al usarla (p. ej. en initializeInternal / syncNow).
        val container = AppContainer(
            createDatabaseDriver = { dummySqlDriver() },
            createSessionStorage = { BackingSessionStorage(prefsBacking, generation = 1) },
            createAuthService = { FakeAuthService() },
            createHttpClient = { _ -> HttpClient(MockEngine { respond("", HttpStatusCode.NoContent) }) },
            deleteSessionPrefs = { true },
            ioDispatcher = Dispatchers.Unconfined,
            apiBaseUrlProvider = { AppConfig.normalizeApiBaseUrl("http://staging.baapp.mx") },
        )

        assertFailsWith<SecurityException> {
            container.registerDeviceToken(DeviceTokenRequest("fcm-1"), expectedAccountId = "alice")
        }
        Unit
    }

    private fun dummySqlDriver(): SqlDriver =
        Proxy.newProxyInstance(SqlDriver::class.java.classLoader, arrayOf(SqlDriver::class.java)) { _, _, _ ->
            null
        } as SqlDriver

    private class FakeAuthService : AuthService {
        var wasClosed = false
            private set

        override suspend fun login(username: String, password: String): AuthSession =
            AuthSession(
                accessToken = "jwt-$username",
                refreshToken = "ref-$username",
                username = username,
                role = "OWNER",
                ranchId = "r1",
                sessionId = "sess-$username",
            )

        override fun close() {
            wasClosed = true
        }
    }

    private class BackingSessionStorage(
        private val backing: AtomicReference<AuthSession?>,
        val generation: Int,
    ) : SessionStorage {
        override fun saveSession(session: AuthSession) = backing.set(session)
        override fun getSession(): AuthSession? = backing.get()
        override fun clearSession() = backing.set(null)
        override fun hasSession(): Boolean = backing.get() != null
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
}
