package com.agrotech.oviapp.android

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import com.agrotech.oviapp.animals.data.SqlDelightAnimalCommandRepository
import com.agrotech.oviapp.animals.data.SqlDelightAnimalInventoryRepository
import com.agrotech.oviapp.animals.domain.repository.AnimalCommandRepository
import com.agrotech.oviapp.animals.domain.repository.AnimalInventoryRepository
import com.agrotech.oviapp.auth.data.AndroidEncryptedSessionStorage
import com.agrotech.oviapp.auth.data.KtorAuthService
import com.agrotech.oviapp.auth.data.TokenRefreshInterceptor
import com.agrotech.oviapp.auth.domain.AuthRepository
import com.agrotech.oviapp.auth.domain.AuthSession
import com.agrotech.oviapp.auth.domain.SessionStorage
import com.agrotech.oviapp.births.data.SqlDelightBirthEventRepository
import com.agrotech.oviapp.births.domain.repository.BirthEventRepository
import com.agrotech.oviapp.db.DatabaseDriverFactory
import com.agrotech.oviapp.db.OviAppDatabase
import com.agrotech.oviapp.notifications.DeviceTokenRequest
import com.agrotech.oviapp.notifications.KtorDeviceTokenApi
import com.agrotech.oviapp.summary.RanchSummaryUseCase
import com.agrotech.oviapp.sync.KtorSyncBatchApi
import com.agrotech.oviapp.sync.OfflineSyncEngine
import com.agrotech.oviapp.sync.PendingSyncQueue
import com.agrotech.oviapp.sync.SyncBatchAuth
import com.agrotech.oviapp.sync.SyncOutcome
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Raíz de composición única del proceso: comparte un único SqlDriver (WAL), OviAppDatabase,
 * SessionStorage cifrado, HttpClient autenticado y syncGate entre UI y Workers.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val lock = Any()
    private val syncGate = Mutex()

    @Volatile
    private var cachedDriver: SqlDriver? = null

    @Volatile
    private var cachedDatabase: OviAppDatabase? = null

    @Volatile
    private var cachedSessionStorage: SessionStorage? = null

    @Volatile
    private var cachedHttpClient: HttpClient? = null

    @Volatile
    private var cachedAuthRepository: AuthRepository? = null

    @Volatile
    private var cachedInventoryRepository: AnimalInventoryRepository? = null

    @Volatile
    private var cachedCommandRepository: AnimalCommandRepository? = null

    @Volatile
    private var cachedBirthEventRepository: BirthEventRepository? = null

    @Volatile
    private var cachedRanchSummary: RanchSummaryUseCase? = null

    fun sessionStorage(): SessionStorage =
        cachedSessionStorage ?: synchronized(lock) {
            cachedSessionStorage ?: AndroidEncryptedSessionStorage(appContext)
                .also { cachedSessionStorage = it }
        }

    fun currentSession(): AuthSession? = sessionStorage().getSession()

    private fun httpClient(): HttpClient =
        cachedHttpClient ?: synchronized(lock) {
            cachedHttpClient ?: TokenRefreshInterceptor.createAuthenticatedClient(
                sessionStorage = sessionStorage(),
                baseUrl = AppConfig.apiBaseUrl,
            ).also { cachedHttpClient = it }
        }

    fun database(): OviAppDatabase =
        cachedDatabase ?: synchronized(lock) {
            cachedDatabase ?: run {
                val driver = cachedDriver ?: DatabaseDriverFactory(appContext)
                    .createDriver()
                    .also { cachedDriver = it }
                OviAppDatabase(driver).also { cachedDatabase = it }
            }
        }

    fun appDependencies(): AppDependencies {
        val db = database()
        val storage = sessionStorage()
        return synchronized(lock) {
            val auth = cachedAuthRepository ?: AuthRepository(
                authService = KtorAuthService(AppConfig.apiBaseUrl),
                sessionStorage = storage,
            ).also { cachedAuthRepository = it }
            val inventory = cachedInventoryRepository ?: SqlDelightAnimalInventoryRepository(
                database = db,
                ioDispatcher = Dispatchers.IO,
            ).also { cachedInventoryRepository = it }
            val command = cachedCommandRepository ?: SqlDelightAnimalCommandRepository(
                database = db,
                ioDispatcher = Dispatchers.IO,
                sessionStorage = storage,
            ).also { cachedCommandRepository = it }
            val births = cachedBirthEventRepository ?: SqlDelightBirthEventRepository(
                database = db,
                ioDispatcher = Dispatchers.IO,
                sessionStorage = storage,
            ).also { cachedBirthEventRepository = it }
            val summary = cachedRanchSummary ?: RanchSummaryUseCase(db)
                .also { cachedRanchSummary = it }
            AppDependencies(auth, inventory, command, births, summary)
        }
    }

    fun pendingSyncCounts(accountId: String?): Pair<Long, Long> {
        val queue = PendingSyncQueue(database())
        return queue.pendingCountForAccount(accountId) to queue.unownedPendingCount()
    }

    suspend fun syncNow(): SyncOutcome = syncGate.withLock {
        withContext(Dispatchers.IO) {
            val storage = sessionStorage()
            val snapshotAccount = storage.getSession()?.username?.takeIf { it.isNotBlank() }
                ?: return@withContext SyncOutcome.NotAuthenticated
            val queue = PendingSyncQueue(database())
            val api = KtorSyncBatchApi.withAuth(
                httpClient = httpClient(),
                baseUrl = AppConfig.apiBaseUrl,
            ) {
                val session = storage.getSession()
                val currentAccount = session?.username?.takeIf { it.isNotBlank() }
                if (session != null && currentAccount == snapshotAccount) {
                    SyncBatchAuth(accessToken = session.accessToken, ranchId = session.ranchId)
                } else {
                    null
                }
            }
            OfflineSyncEngine(
                queue = queue,
                api = api,
                pendingProvider = { queue.pendingForAccount(snapshotAccount) },
            ).syncPending(
                isAuthenticated = {
                    val session = storage.getSession()
                    !session?.accessToken.isNullOrBlank() &&
                        session?.username?.takeIf { it.isNotBlank() } == snapshotAccount
                },
            )
        }
    }

    suspend fun claimUnownedPendingForAccount(expectedAccountId: String): Long = syncGate.withLock {
        withContext(Dispatchers.IO) {
            val currentAccount = sessionStorage().getSession()?.username?.takeIf { it.isNotBlank() }
            if (currentAccount != expectedAccountId) {
                return@withContext 0L
            }
            PendingSyncQueue(database()).claimUnownedPendingForAccount(expectedAccountId)
        }
    }

    suspend fun registerDeviceToken(request: DeviceTokenRequest) = syncGate.withLock {
        withContext(Dispatchers.IO) {
            val storage = sessionStorage()
            KtorDeviceTokenApi(
                httpClient = httpClient(),
                baseUrl = AppConfig.apiBaseUrl,
                accessToken = { storage.getSession()?.accessToken },
            ).register(request)
        }
    }

    /**
     * Espera bajo syncGate a que terminen peticiones HTTP en vuelo antes de cerrar el HttpClient
     * y descartar cachés dependientes de sesión.
     */
    suspend fun resetSessionCache() = syncGate.withLock {
        val (clientToClose, authToClose) = synchronized(lock) {
            cachedSessionStorage = null
            cachedCommandRepository = null
            cachedBirthEventRepository = null
            val client = cachedHttpClient.also { cachedHttpClient = null }
            val auth = cachedAuthRepository.also { cachedAuthRepository = null }
            client to auth
        }
        withContext(Dispatchers.IO) {
            clientToClose?.close()
            authToClose?.close()
        }
    }

    suspend fun resetEncryptedSessionStorage(): Boolean = syncGate.withLock {
        val (clientToClose, authToClose) = synchronized(lock) {
            cachedSessionStorage = null
            cachedCommandRepository = null
            cachedBirthEventRepository = null
            val client = cachedHttpClient.also { cachedHttpClient = null }
            val auth = cachedAuthRepository.also { cachedAuthRepository = null }
            client to auth
        }
        withContext(Dispatchers.IO) {
            clientToClose?.close()
            authToClose?.close()
            appContext.deleteSharedPreferences(SECURE_SESSION_PREFS_NAME)
        }
    }

    companion object {
        private const val SECURE_SESSION_PREFS_NAME = "baapp_secure_session_prefs"
        private val fallbackLock = Any()

        @Volatile
        private var fallbackContainer: AppContainer? = null

        fun from(context: Context): AppContainer {
            val app = context.applicationContext
            if (app is OviApplication) return app.container
            return fallbackContainer ?: synchronized(fallbackLock) {
                fallbackContainer ?: AppContainer(app).also { fallbackContainer = it }
            }
        }
    }
}
