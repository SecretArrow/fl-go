package com.secretarrow.flgo.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The one-shot "faucet-reconcile-once" work booked for still-Unknown claim
 * outcomes: unique name, REPLACE policy (a newer pass wins), and no-op for
 * non-positive delays.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FaucetReconcileOnceSchedulingTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
    }

    @Test
    fun `reconcile check enqueues the unique one-time reconcile work`() {
        val scheduler = FaucetRetrySchedulerImpl(context)

        scheduler.scheduleReconcileCheck(60_000L)

        val infos: List<WorkInfo> =
            WorkManager
                .getInstance(context)
                .getWorkInfosForUniqueWork(FaucetRetrySchedulerImpl.RECONCILE_ONCE_UNIQUE_NAME)
                .get()
        assertEquals(1, infos.size)
        assertEquals(WorkInfo.State.ENQUEUED, infos.single().state)
    }

    @Test
    fun `a newer reconcile check replaces the pending one`() {
        val scheduler = FaucetRetrySchedulerImpl(context)

        scheduler.scheduleReconcileCheck(300_000L)
        scheduler.scheduleReconcileCheck(120_000L)

        val infos: List<WorkInfo> =
            WorkManager
                .getInstance(context)
                .getWorkInfosForUniqueWork(FaucetRetrySchedulerImpl.RECONCILE_ONCE_UNIQUE_NAME)
                .get()
        assertEquals(1, infos.size)
        assertEquals(WorkInfo.State.ENQUEUED, infos.single().state)
    }

    @Test
    fun `non-positive delays are ignored`() {
        val scheduler = FaucetRetrySchedulerImpl(context)

        scheduler.scheduleReconcileCheck(0L)

        val infos: List<WorkInfo> =
            WorkManager
                .getInstance(context)
                .getWorkInfosForUniqueWork(FaucetRetrySchedulerImpl.RECONCILE_ONCE_UNIQUE_NAME)
                .get()
        assertTrue(infos.isEmpty())
    }
}
