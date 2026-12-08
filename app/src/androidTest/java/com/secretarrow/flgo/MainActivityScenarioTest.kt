package com.secretarrow.flgo

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented smoke test (API 34 emulator in CI): launches the real MainActivity through
 * ActivityScenario and asserts that a real bottom-nav label from nav/FlNav.kt
 * ("Airdrop" — labelFor in FlRoot's NavigationBar) is on screen.
 */
@RunWith(AndroidJUnit4::class)
class MainActivityScenarioTest {
    @Test
    fun launch_showsBottomNavAirdropLabel() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals("com.secretarrow.flgo", activity.packageName)
            }

            val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
            // The app asks for POST_NOTIFICATIONS a moment after the first
            // frame ("Allow FL Toolkit to send you notifications?"). If that
            // exact system dialog is up, accept it so the app content becomes
            // the active window again. Tolerant: the smoke test must not fail
            // on the cosmetic permission step.
            runCatching {
                if (device.findObject(UiSelector().textContains("to send you notifications")).waitForExists(6_000)) {
                    device.findObject(UiSelector().text("Allow")).click()
                }
            }
            val airdropLabel = device.findObject(UiSelector().text("Airdrop"))
            assertTrue(
                "Bottom-nav label 'Airdrop' from nav/FlNav.kt should be displayed after launch",
                airdropLabel.waitForExists(10_000),
            )
        }
    }
}
