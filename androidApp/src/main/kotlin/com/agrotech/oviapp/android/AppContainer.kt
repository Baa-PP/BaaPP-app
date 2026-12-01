package com.agrotech.oviapp.android

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import com.agrotech.oviapp.android.photos.PendingPhotoManager
import com.agrotech.oviapp.animals.data.SqlDelightAnimalCommandRepository
import com.agrotech.oviapp.animals.data.SqlDelightAnimalInventoryRepository
import com.agrotech.oviapp.animals.domain.repository.AnimalCommandRepository
import com.agrotech.oviapp.animals.domain.repository.AnimalInventoryRepository
import com.agrotech.oviapp.auth.data.AndroidEncryptedSessionStorage
import com.agrotech.oviapp.auth.data.KtorAuthService
import com.agrotech.oviapp.auth.data.TokenRefreshInterceptor
import com.agrotech.oviapp.auth.domain.AuthRepository
import com.agrotech.oviapp.auth.domain.AuthService
import com.agrotech.oviapp.auth.domain.AuthSession
import com.agrotech.oviapp.auth.domain.SessionAuthorizationGuard
import com.agrotech.oviapp.auth.domain.SessionStorage
import com.agrotech.oviapp.births.data.SqlDelightBirthEventRepository
import com.agrotech.oviapp.births.domain.repository.BirthEventRepository
import com.agrotech.oviapp.db.DatabaseDriverFactory
import com.agrotech.oviapp.db.OviAppDatabase
import com.agrotech.oviapp.disposal.DisposeAnimalUseCase
import com.agrotech.oviapp.media.KtorMediaUploadApi
import com.agrotech.oviapp.notifications.DeviceTokenRequest
import com.agrotech.oviapp.notifications.KtorDeviceTokenApi
import com.agrotech.oviapp.photos.LocalPhotoFileOps
import com.agrotech.oviapp.photos.LocalPhotoRetentionManager
import com.agrotech.oviapp.photos.PhotoCompressionConfig
import com.agrotech.oviapp.summary.RanchSummaryUseCase
import com.agrotech.oviapp.sync.IncrementalPullEngine
import com.agrotech.oviapp.sync.KtorSyncBatchApi
import com.agrotech.oviapp.sync.KtorSyncPullApi
import com.agrotech.oviapp.sync.OfflineSyncEngine
import com.agrotech.oviapp.sync.PendingSyncQueue
import com.agrotech.oviapp.sync.PullOutcome
import com.agrotech.oviapp.sync.SyncBatchAuth
import com.agrotech.oviapp.sync.SyncOutcome
import com.agrotech.oviapp.weaning.ConfirmWeaningUseCase
import com.agrotech.oviapp.weaning.PendingWeaningsUseCase
import com.agrotech.oviapp.weaning.SqlDelightWeaningStore
import com.agrotech.oviapp.weights.RecordWeightUseCase
import com.agrotech.oviapp.weights.SqlDelightWeightStore
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Raíz de composición única del proceso: comparte un único SqlDriver (WAL), OviAppDatabase,
 * SessionStorage cifrado, HttpClient autenticado y syncGate entre UI y Workers.
 */
class AppContainer internal constructor(
    private val createDatabaseDriver: () -> SqlDriver,
    private val createSessionStorage: () -> SessionStorage,
    private val createAuthService: () -> AuthService,
    private val createHttpClient: (SessionStorage) -> HttpClient,
    private val deleteSessionPrefs: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val apiBaseUrlProvider: () -> String = { AppConfig.apiBaseUrl },
    private val filesDirProvider: () -> File? = { null },
) {
    constructor(context: Context) : this(appContext = context.applicationContext, marker = false)

    private constructor(appContext: Context, @Suppress("UNUSED_PARAMETER") marker: Boolean) : this(
        createDatabaseDriver = { DatabaseDriverFactory(appContext).createDriver() },
        createSessionStorage = { AndroidEncryptedSessionStorage(appContext) },
        createAuthService = { KtorAuthService(AppConfig.apiBaseUrl) },
        createHttpClient = { storage ->
            TokenRefreshInterceptor.createAuthenticatedClient(
                sessionStorage = storage,
                baseUrl = AppConfig.apiBaseUrl,
            )
        },
        deleteSessionPrefs = {
            appContext.deleteSharedPreferences(SECURE_SESSION_PREFS_NAME)
        },
        filesDirProvider = { appContext.filesDir },
    )

    private val lock = Any()
    private val sessionLock = Any()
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

    @Volatile
    private var cachedRecordWeight: RecordWeightUseCase? = null

    @Volatile
    private var cachedPendingWeanings: PendingWeaningsUseCase? = null

    @Volatile
    private var cachedConfirmWeaning: ConfirmWeaningUseCase? = null

    @Volatile
    private var cachedDisposeAnimal: DisposeAnimalUseCase? = null

    fun sessionStorage(): SessionStorage =
        cachedSessionStorage ?: synchronized(sessionLock) {
            cachedSessionStorage ?: createSessionStorage()
                .also { cachedSessionStorage = it }
        }

    fun currentSession(): AuthSession? = sessionStorage().getSession()

    private fun httpClient(): HttpClient =
        cachedHttpClient ?: synchronized(lock) {
            cachedHttpClient ?: createHttpClient(sessionStorage())
                .also { cachedHttpClient = it }
        }

    fun database(): OviAppDatabase =
        cachedDatabase ?: synchronized(lock) {
            cachedDatabase ?: run {
                val driver = cachedDriver ?: createDatabaseDriver()
                    .also { cachedDriver = it }
                OviAppDatabase(driver).also { cachedDatabase = it }
            }
        }

    fun appDependencies(): AppDependencies {
        val db = database()
        val storage = sessionStorage()
        return synchronized(lock) {
            val auth = cachedAuthRepository ?: AuthRepository(
                authService = createAuthService(),
                sessionStorage = storage,
            ).also { cachedAuthRepository = it }
            val inventory = cachedInventoryRepository ?: SqlDelightAnimalInventoryRepository(
                database = db,
                ioDispatcher = ioDispatcher,
            ).also { cachedInventoryRepository = it }
            val command = cachedCommandRepository ?: SqlDelightAnimalCommandRepository(
                database = db,
                ioDispatcher = ioDispatcher,
                sessionStorage = storage,
            ).also { cachedCommandRepository = it }
            val births = cachedBirthEventRepository ?: SqlDelightBirthEventRepository(
                database = db,
                ioDispatcher = ioDispatcher,
                sessionStorage = storage,
            ).also { cachedBirthEventRepository = it }
            val summary = cachedRanchSummary ?: RanchSummaryUseCase(db)
                .also { cachedRanchSummary = it }
            val accountQueue = PendingSyncQueue(
                database = db,
                currentAccountId = {
                    SessionAuthorizationGuard.normalizeAccountId(sessionStorage().getSession()?.username)
                },
            )
            val recordWeight = cachedRecordWeight
                ?: RecordWeightUseCase(SqlDelightWeightStore(db, accountQueue))
                    .also { cachedRecordWeight = it }
            val pendingWeanings = cachedPendingWeanings
                ?: PendingWeaningsUseCase(SqlDelightWeaningStore(db))
                    .also { cachedPendingWeanings = it }
            val confirmWeaning = cachedConfirmWeaning
                ?: ConfirmWeaningUseCase(db, accountQueue)
                    .also { cachedConfirmWeaning = it }
            val disposeAnimal = cachedDisposeAnimal
                ?: DisposeAnimalUseCase(db, accountQueue)
                    .also { cachedDisposeAnimal = it }
            AppDependencies(
                authRepository = auth,
                inventoryRepository = inventory,
                commandRepository = command,
                birthEventRepository = births,
                ranchSummary = summary,
                recordWeight = recordWeight,
                pendingWeanings = pendingWeanings,
                confirmWeaning = confirmWeaning,
                disposeAnimal = disposeAnimal,
            )
        }
    }

    fun pendingSyncCounts(accountId: String?): Pair<Long, Long> {
        val queue = PendingSyncQueue(database())
        return queue.pendingCountForAccount(accountId) to queue.unownedPendingCount()
    }

    suspend fun syncNow(): SyncOutcome = syncGate.withLock {
        withContext(ioDispatcher) {
            val storage = sessionStorage()
            val snapshotSession = storage.getSession()
            val snapshotAccount = SessionAuthorizationGuard.normalizeAccountId(snapshotSession?.username)
                ?: return@withContext SyncOutcome.NotAuthenticated
            val snapshotSessionId = snapshotSession?.sessionId
            val snapshotRanchId = snapshotSession?.ranchId
            val db = database()
            val queue = PendingSyncQueue(db)
            val client = httpClient()
            val baseUrl = apiBaseUrlProvider()
            val authProvider: suspend () -> SyncBatchAuth? = {
                val session = storage.getSession()
                val currentAccount = SessionAuthorizationGuard.normalizeAccountId(session?.username)
                if (session != null &&
                    currentAccount == snapshotAccount &&
                    session.sessionId == snapshotSessionId &&
                    session.ranchId == snapshotRanchId
                ) {
                    SyncBatchAuth(accessToken = session.accessToken, ranchId = session.ranchId)
                } else {
                    null
                }
            }
            val api = KtorSyncBatchApi.withAuth(
                httpClient = client,
                baseUrl = baseUrl,
                auth = authProvider,
            )
            val mediaApi = KtorMediaUploadApi.withAuth(
                httpClient = client,
                baseUrl = baseUrl,
                auth = authProvider,
            )
            val filesDir = filesDirProvider()
            val retentionManager = LocalPhotoRetentionManager(db)
            val isStillSameSession: () -> Boolean = {
                val session = storage.getSession()
                !session?.accessToken.isNullOrBlank() &&
                    session?.sessionId == snapshotSessionId &&
                    session.ranchId == snapshotRanchId &&
                    SessionAuthorizationGuard.normalizeAccountId(session.username) == snapshotAccount
            }
            val pushOutcome = OfflineSyncEngine(
                queue = queue,
                api = api,
                pendingProvider = { queue.pendingForAccount(snapshotAccount) },
                mediaUploadApi = mediaApi,
                readPhotoBytes = { path ->
                    if (filesDir != null) {
                        PendingPhotoManager.readOwnedLocalPhotoBytes(
                            filesDir = filesDir,
                            path = path,
                            maxBytes = PhotoCompressionConfig.MAX_TARGET_BYTES,
                        )
                    } else {
                        LocalPhotoFileOps.readBytes(path)
                    }
                },
                onPhotoSynced = { path ->
                    filesDir?.let { dir ->
                        PhotoCompressionConfig.OWNED_PENDING_PHOTO_DIRS.forEach { subDir ->
                            val allowedDir = runCatching { File(dir, subDir).canonicalPath }.getOrNull()
                            if (allowedDir != null) {
                                retentionManager.deleteIfUploadedAndUnreferenced(path, allowedDir)
                            }
                        }
                    }
                },
            ).syncPending(isAuthenticated = isStillSameSession)

            // Después de enviar mutaciones pendientes sin errores, traemos cambios del servidor (APP-23).
            if (pushOutcome is SyncOutcome.NothingToSync ||
                (pushOutcome is SyncOutcome.Success && pushOutcome.failedCount == 0)
            ) {
                val pullApi = KtorSyncPullApi.withAuth(
                    httpClient = client,
                    baseUrl = baseUrl,
                    auth = authProvider,
                )
                val pullOutcome = IncrementalPullEngine(
                    database = db,
                    api = pullApi,
                ).pullIncremental(
                    ranchId = snapshotRanchId,
                    isAuthenticated = isStillSameSession,
                )
                if (pullOutcome is PullOutcome.NotAuthenticated) {
                    return@withContext SyncOutcome.NotAuthenticated
                }
                if (pullOutcome is PullOutcome.RetryLater) {
                    return@withContext SyncOutcome.RetryLater(pullOutcome.reason, pullOutcome.cause)
                }
            }

            pushOutcome
        }
    }

    suspend fun claimUnownedPendingForAccount(expectedAccountId: String): Long = syncGate.withLock {
        val normalizedExpected = SessionAuthorizationGuard.normalizeAccountId(expectedAccountId)
            ?: return@withLock 0L
        withContext(ioDispatcher) {
            val currentAccount = SessionAuthorizationGuard.normalizeAccountId(sessionStorage().getSession()?.username)
            if (currentAccount != normalizedExpected) {
                return@withContext 0L
            }
            PendingSyncQueue(database()).claimUnownedPendingForAccount(normalizedExpected)
        }
    }

    internal fun currentAccountKey(): String? =
        currentSession()?.let(::resolveAccountKey)

    suspend fun registerDeviceToken(
        request: DeviceTokenRequest,
        expectedAccountId: String,
        isGenerationCurrent: suspend () -> Boolean = { true },
    ): String? = syncGate.withLock {
        val expected = expectedAccountId.trim().takeIf { it.isNotEmpty() }
            ?: return@withLock null
        withContext(ioDispatcher) {
            KtorDeviceTokenApi(
                httpClient = httpClient(),
                baseUrl = apiBaseUrlProvider(),
                accessToken = { null },
                accessTokenForAccount = { boundAccount ->
                    if (!isGenerationCurrent()) {
                        null
                    } else {
                        val liveSession = sessionStorage().getSession()
                        val liveAccount = liveSession?.let(::resolveAccountKey)
                        if (liveSession != null && liveAccount == boundAccount) {
                            liveSession.accessToken.takeIf { it.isNotBlank() }
                        } else {
                            null
                        }
                    }
                },
            ).registerForAccount(
                request = request,
                expectedAccountId = expected,
                isGenerationCurrent = isGenerationCurrent,
            )
        }
    }

    /**
     * Espera bajo syncGate a que terminen peticiones HTTP en vuelo antes de cerrar el HttpClient
     * autenticado; mantiene vivo [cachedAuthRepository] para que el siguiente login siga operativo.
     */
    suspend fun resetSessionCache() = syncGate.withLock {
        val clientToClose = synchronized(lock) {
            cachedCommandRepository = null
            cachedBirthEventRepository = null
            cachedHttpClient.also { cachedHttpClient = null }
        }
        synchronized(sessionLock) {
            cachedSessionStorage = null
        }
        withContext(ioDispatcher) {
            clientToClose?.close()
        }
    }

    suspend fun resetEncryptedSessionStorage(): Boolean = syncGate.withLock {
        val (clientToClose, authToClose) = synchronized(lock) {
            cachedCommandRepository = null
            cachedBirthEventRepository = null
            val client = cachedHttpClient.also { cachedHttpClient = null }
            val auth = cachedAuthRepository.also { cachedAuthRepository = null }
            client to auth
        }
        withContext(ioDispatcher) {
            try {
                clientToClose?.close()
            } finally {
                authToClose?.close()
            }
            // Invalida el caché y borra las preferencias en el mismo candado que sessionStorage().
            synchronized(sessionLock) {
                cachedSessionStorage = null
                deleteSessionPrefs()
            }
        }
    }

    companion object {
        private const val SECURE_SESSION_PREFS_NAME = "baapp_secure_session_prefs"
        private val fallbackLock = Any()

        @Volatile
        private var fallbackContainer: AppContainer? = null

        internal fun resolveAccountKey(session: AuthSession): String? =
            session.username.trim().ifEmpty { session.sessionId.trim() }.takeIf { it.isNotEmpty() }

        fun from(context: Context): AppContainer {
            val app = context.applicationContext
            if (app is OviApplication) return app.container
            return fallbackContainer ?: synchronized(fallbackLock) {
                fallbackContainer ?: AppContainer(app).also { fallbackContainer = it }
            }
        }
    }
}
