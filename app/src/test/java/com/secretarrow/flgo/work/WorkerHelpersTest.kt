package com.secretarrow.flgo.work

import com.secretarrow.flgo.core.data.model.AppSettings
import com.secretarrow.flgo.core.util.Formatters
import com.secretarrow.flgo.testing.FakeNotifier
import com.secretarrow.flgo.testing.FakeSettingsRepository
import com.secretarrow.flgo.testing.testNotifications
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Tests the pure snapshot-alert helper used by the sync workers. The countdown target is a
 * fixed instant (2027-02-28T00:00Z), so the "post or not" decision is asserted to match
 * [SNAPSHOT_ALERT_WINDOW_DAYS] exactly, whatever the machine clock says.
 */
class WorkerHelpersTest {
    @Test
    fun `does not post a snapshot alert when the user disabled it`() =
        runTest {
            val settings =
                FakeSettingsRepository().apply {
                    settingsFlow.value = AppSettings(notifications = testNotifications(snapshotAlertsEnabled = false))
                }
            val notifier = FakeNotifier()

            maybePostSnapshotAlert(settings, notifier)

            assertEquals(0, notifier.snapshotAlerts.size)
        }

    @Test
    fun `does not crash and does not post when settings fail to load`() =
        runTest {
            val settings = FakeSettingsRepository().apply { failSettings() }
            val notifier = FakeNotifier()

            maybePostSnapshotAlert(settings, notifier)

            assertEquals(0, notifier.snapshotAlerts.size)
        }

    @Test
    fun `posts exactly when the snapshot is inside the alert window`() =
        runTest {
            val settings =
                FakeSettingsRepository().apply {
                    settingsFlow.value = AppSettings(notifications = testNotifications(snapshotAlertsEnabled = true))
                }
            val notifier = FakeNotifier()

            maybePostSnapshotAlert(settings, notifier)

            val daysLeft = Formatters.daysUntil(Formatters.snapshotTargetEpochMs)
            val expectedPosts = if (daysLeft in 0..SNAPSHOT_ALERT_WINDOW_DAYS) 1 else 0
            assertEquals(expectedPosts, notifier.snapshotAlerts.size)
            if (notifier.snapshotAlerts.isNotEmpty()) {
                assertEquals(true, notifier.snapshotAlerts.single().first)
                assertEquals(daysLeft, notifier.snapshotAlerts.single().second)
            }
        }

    // ------------------------------------------------------------------
    // runSuspendCatching: the worker-safe runCatching
    // ------------------------------------------------------------------

    @Test
    fun `runSuspendCatching captures failures like runCatching`() =
        runTest {
            val result = runSuspendCatching<String> { throw IllegalStateException("boom") }

            assertTrue(result.isFailure)
            assertEquals("boom", result.exceptionOrNull()?.message)
        }

    @Test
    fun `runSuspendCatching returns the success value`() =
        runTest {
            assertEquals("ok", runSuspendCatching { "ok" }.getOrThrow())
        }

    @Test
    fun `runSuspendCatching rethrows cancellation instead of capturing it`() =
        runTest {
            try {
                runSuspendCatching { throw CancellationException("cancelled") }
                fail("cancellation must propagate to the caller")
            } catch (expected: CancellationException) {
                assertEquals("cancelled", expected.message)
            }
        }
}
