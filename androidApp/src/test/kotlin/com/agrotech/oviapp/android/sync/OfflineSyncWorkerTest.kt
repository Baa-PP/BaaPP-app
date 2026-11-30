package com.agrotech.oviapp.android.sync

import androidx.work.BackoffPolicy
import androidx.work.NetworkType
import androidx.work.WorkInfo
import com.agrotech.oviapp.android.shouldRefreshPendingSyncCount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OfflineSyncWorkerTest {

    @Test
    fun buildWorkRequestRequiresConnectedNetworkAndExponentialBackoff() {
        val workSpec = OfflineSyncWorker.buildWorkRequest().workSpec

        assertEquals(NetworkType.CONNECTED, workSpec.constraints.requiredNetworkType)
        assertEquals(BackoffPolicy.EXPONENTIAL, workSpec.backoffPolicy)
        assertEquals(OfflineSyncWorker.BACKOFF_DELAY_SECONDS * 1000L, workSpec.backoffDelayDuration)
    }

    @Test
    fun refreshesPendingCountWhenWorkerTransitionsOutOfRunningOrSucceeds() {
        assertFalse(shouldRefreshPendingSyncCount(wasRunning = false, states = listOf(WorkInfo.State.ENQUEUED)))
        assertFalse(shouldRefreshPendingSyncCount(wasRunning = false, states = listOf(WorkInfo.State.RUNNING)))
        assertTrue(shouldRefreshPendingSyncCount(wasRunning = true, states = listOf(WorkInfo.State.ENQUEUED)))
        assertTrue(shouldRefreshPendingSyncCount(wasRunning = true, states = listOf(WorkInfo.State.FAILED)))
        assertTrue(shouldRefreshPendingSyncCount(wasRunning = true, states = listOf(WorkInfo.State.CANCELLED)))
        assertTrue(shouldRefreshPendingSyncCount(wasRunning = false, states = listOf(WorkInfo.State.SUCCEEDED)))
    }
}
