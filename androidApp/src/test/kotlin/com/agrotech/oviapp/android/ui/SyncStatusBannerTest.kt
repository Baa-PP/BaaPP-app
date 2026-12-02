package com.agrotech.oviapp.android.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class SyncStatusBannerTest {

    @Test
    fun showsOnlineSyncedWhenConnectedWithZeroPending() {
        val state = resolveSyncStatusPresentation(isOnline = true, pendingCount = 0L, isSyncing = false)
        assertEquals("En línea · Todo sincronizado", state.label)
        assertEquals(SyncStatusTone.ONLINE_SYNCED, state.tone)
    }

    @Test
    fun showsOfflinePendingSingularAndPluralCounts() {
        val one = resolveSyncStatusPresentation(isOnline = false, pendingCount = 1L)
        assertEquals("Sin señal · 1 cambio guardado en teléfono", one.label)
        assertEquals(SyncStatusTone.OFFLINE_PENDING, one.tone)

        val many = resolveSyncStatusPresentation(isOnline = false, pendingCount = 4L)
        assertEquals("Sin señal · 4 cambios guardados en teléfono", many.label)
        assertEquals(SyncStatusTone.OFFLINE_PENDING, many.tone)
    }

    @Test
    fun changesWhenLosingAndRecoveringNetwork() {
        val offline = resolveSyncStatusPresentation(isOnline = false, pendingCount = 2L)
        assertEquals("Sin señal · 2 cambios guardados en teléfono", offline.label)
        assertEquals(SyncStatusTone.OFFLINE_PENDING, offline.tone)

        val recoveredPending = resolveSyncStatusPresentation(isOnline = true, pendingCount = 2L)
        assertEquals("En línea · 2 cambios guardados en teléfono", recoveredPending.label)
        assertEquals(SyncStatusTone.PENDING_OR_SYNCING, recoveredPending.tone)

        val syncing = resolveSyncStatusPresentation(isOnline = true, pendingCount = 2L, isSyncing = true)
        assertEquals("En línea · Sincronizando (2)...", syncing.label)
        assertEquals(SyncStatusTone.PENDING_OR_SYNCING, syncing.tone)

        val synced = resolveSyncStatusPresentation(isOnline = true, pendingCount = 0L, isSyncing = false)
        assertEquals("En línea · Todo sincronizado", synced.label)
        assertEquals(SyncStatusTone.ONLINE_SYNCED, synced.tone)
    }

    @Test
    fun showsOfflineIdleWhenDisconnectedWithZeroPendingAndClampsNegatives() {
        val state = resolveSyncStatusPresentation(isOnline = false, pendingCount = -3L)
        assertEquals("Sin señal · Todo sincronizado", state.label)
        assertEquals(SyncStatusTone.OFFLINE_IDLE, state.tone)
    }

    @Test
    fun showsUnownedPendingRecoveryStatusWhenUnownedCountIsNonZero() {
        val onlineUnowned = resolveSyncStatusPresentation(
            isOnline = true,
            pendingCount = 0L,
            unownedPendingCount = 1L,
        )
        assertEquals("En línea · 1 cambio sin cuenta por asignar", onlineUnowned.label)
        assertEquals(SyncStatusTone.PENDING_OR_SYNCING, onlineUnowned.tone)

        val offlineUnowned = resolveSyncStatusPresentation(
            isOnline = false,
            pendingCount = 0L,
            unownedPendingCount = 2L,
        )
        assertEquals("Sin señal · 2 cambios sin cuenta por asignar", offlineUnowned.label)
        assertEquals(SyncStatusTone.OFFLINE_PENDING, offlineUnowned.tone)

        val bothCounts = resolveSyncStatusPresentation(
            isOnline = false,
            pendingCount = 3L,
            unownedPendingCount = 2L,
        )
        assertEquals("Sin señal · 3 cambios guardados en teléfono (+2 sin cuenta)", bothCounts.label)
        assertEquals(SyncStatusTone.OFFLINE_PENDING, bothCounts.tone)
    }
}
