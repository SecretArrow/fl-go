package com.secretarrow.flgo.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The extra palette is THEME-DEPENDENT: the bright FL identity only passes
 * contrast on the dark scheme, so light mode deepens the CTA gradient
 * (white onPrimary label stays readable) and swaps the warning container pair
 * for a light-amber one (no inverted dark Warning banners).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThemeExtraColorsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var captured: FlExtraColors? = null

    @Test
    fun `dark theme keeps the bright identity gradient and the dark warning pair`() {
        composeRule.setContent { FlTheme(darkTheme = true) { captured = LocalFlExtraColors.current } }
        composeRule.waitForIdle()

        val extra = captured
        assertEquals(FlPrimary, extra?.gradientStart)
        assertEquals(FlSecondary, extra?.gradientEnd)
        assertEquals(FlWarningContainer, extra?.warningContainer)
        assertEquals(FlOnWarningContainer, extra?.onWarningContainer)
    }

    @Test
    fun `light theme deepens the CTA gradient and lightens the warning container pair`() {
        composeRule.setContent { FlTheme(darkTheme = false) { captured = LocalFlExtraColors.current } }
        composeRule.waitForIdle()

        val extra = captured
        assertEquals(Color(0xFF0891B2), extra?.gradientStart)
        assertEquals(Color(0xFF6D28D9), extra?.gradientEnd)
        assertEquals(Color(0xFFFEF3C7), extra?.warningContainer)
        assertEquals(Color(0xFF713F12), extra?.onWarningContainer)
    }
}
