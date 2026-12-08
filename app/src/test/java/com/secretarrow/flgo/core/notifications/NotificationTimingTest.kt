package com.secretarrow.flgo.core.notifications

import com.secretarrow.flgo.core.data.model.NotificationPrefs
import java.time.LocalTime
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Quiet-hours window logic (notification timing rules). */
class NotificationTimingTest {
    private fun prefs(
        enabled: Boolean = true,
        start: Int = 22,
        end: Int = 8,
    ) = NotificationPrefs(
        quietHoursEnabled = enabled,
        quietStartHour = start,
        quietEndHour = end,
    )

    @Test
    fun `window crossing midnight contains the night hours`() {
        val p = prefs(start = 22, end = 8)
        assertTrue(NotificationTiming.isQuietHours(p, LocalTime.of(23, 0)))
        assertTrue(NotificationTiming.isQuietHours(p, LocalTime.of(0, 30)))
        assertTrue(NotificationTiming.isQuietHours(p, LocalTime.of(7, 59)))
        assertFalse(NotificationTiming.isQuietHours(p, LocalTime.of(8, 0)))
        assertFalse(NotificationTiming.isQuietHours(p, LocalTime.of(12, 0)))
        assertFalse(NotificationTiming.isQuietHours(p, LocalTime.of(22, 0).minusMinutes(1)))
    }

    @Test
    fun `same-day window contains only the day span`() {
        val p = prefs(start = 13, end = 15)
        assertTrue(NotificationTiming.isQuietHours(p, LocalTime.of(13, 0)))
        assertTrue(NotificationTiming.isQuietHours(p, LocalTime.of(14, 59)))
        assertFalse(NotificationTiming.isQuietHours(p, LocalTime.of(15, 0)))
        assertFalse(NotificationTiming.isQuietHours(p, LocalTime.of(3, 0)))
    }

    @Test
    fun `equal start and end never silence anything`() {
        val p = prefs(start = 8, end = 8)
        assertFalse(NotificationTiming.isQuietHours(p, LocalTime.of(8, 0)))
        assertFalse(NotificationTiming.isQuietHours(p, LocalTime.of(23, 0)))
    }

    @Test
    fun `disabled quiet hours never silence anything`() {
        val p = prefs(enabled = false, start = 0, end = 23)
        assertFalse(NotificationTiming.isQuietHours(p, LocalTime.of(3, 0)))
    }

    @Test
    fun `hours are coerced into the valid range`() {
        val p = NotificationPrefs(quietHoursEnabled = true, quietStartHour = 30, quietEndHour = -4)
        // start coerces to 23, end to 0 → window 23:00-00:00
        assertTrue(NotificationTiming.isQuietHours(p, LocalTime.of(23, 30)))
        assertFalse(NotificationTiming.isQuietHours(p, LocalTime.of(12, 0)))
    }
}
