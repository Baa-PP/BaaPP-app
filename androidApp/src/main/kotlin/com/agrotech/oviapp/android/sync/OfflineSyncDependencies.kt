package com.agrotech.oviapp.android.sync

import android.content.Context
import com.agrotech.oviapp.android.AppContainer
import com.agrotech.oviapp.sync.SyncOutcome

/**
 * Fachada de sincronización offline-first para Workers y ViewModel delegando al AppContainer único.
 */
object OfflineSyncDependencies {
    suspend fun claimUnownedPendingForAccount(context: Context, expectedAccountId: String): Long =
        AppContainer.from(context).claimUnownedPendingForAccount(expectedAccountId)

    suspend fun syncNow(context: Context): SyncOutcome =
        AppContainer.from(context).syncNow()

    suspend fun resetSessionCache(context: Context) =
        AppContainer.from(context).resetSessionCache()
}
