package com.secretarrow.flgo.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Ready-check scheduling: the pure [readyCheckDelay] computation, plus the
 * real WorkManager enqueue path through a Robolectric test WorkManager.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FaucetRetrySchedulerImplTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `ready check delay is null for null past and imminent moments`() {
        val now = 1_000_000L
        assertNull(readyCheckDelay(now, null))
        assertNull(readyCheckDelay(now, now - 10_000L))
        assertNull(readyCheckDelay(now, now + READY_CHECK_LEAD_MS - 1L))
    }

    @Test
    fun `ready check delay is the exact span once the lead time is met`() {
        val now = 1_000_000L
        assertEquals(READY_CHECK_LEAD_MS, readyCheckDelay(now, now + READY_CHECK_LEAD_MS))
        assertEquals(90_000L, readyCheckDelay(now, now + 90_000L))
    }

    @Test
    fun `ready check scheduler enqueues the unique one-time work`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val scheduler = FaucetRetrySchedulerImpl(context)

        scheduler.scheduleReadyCheck(System.currentTimeMillis() + 60_000L)

        val workManager = WorkManager.getInstance(context)
        val infos: List<WorkInfo> =
            workManager.getWorkInfosForUniqueWork(FaucetReadyWorker.UNIQUE_NAME).get()
        assertEquals(1, infos.size)
        assertEquals(WorkInfo.State.ENQUEUED, infos.single().state)
    }

    @Test
    fun `ready check scheduler ignores null and past moments`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val scheduler = FaucetRetrySchedulerImpl(context)

        scheduler.scheduleReadyCheck(null)
        scheduler.scheduleReadyCheck(System.currentTimeMillis() - 5_000L)

        val workManager = WorkManager.getInstance(context)
        val infos: List<WorkInfo> =
            workManager.getWorkInfosForUniqueWork(FaucetReadyWorker.UNIQUE_NAME).get()
        assertTrue(infos.isEmpty())
    }
}
