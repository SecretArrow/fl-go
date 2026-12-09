package com.secretarrow.flgo.feature.guide

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.secretarrow.flgo.core.designsystem.FlTheme
import com.secretarrow.flgo.testing.HiltTestActivity
import com.secretarrow.flgo.testing.RecordingNav
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The real GuideScreen with the real GuideViewModel (Hilt-created with the application
 * context) loading the bundled guide.json, hosted in a Hilt test activity.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = dagger.hilt.android.testing.HiltTestApplication::class, sdk = [36])
class GuideScreenTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<HiltTestActivity>()

    private val nav = RecordingNav()

    /** updatedAt as written in the bundled asset — the screen must mirror the asset, not a pinned date. */
    private fun bundledGuideUpdatedAt(): String {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val text =
            context
                .assets
                .open("guide.json")
                .bufferedReader()
                .use { it.readText() }
        return Regex("\"updatedAt\"\\s*:\\s*\"([^\"]+)\"").find(text)!!.groupValues[1]
    }

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(30_000) {
            composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun guideScreen_showsTheBundledGuide() {
        composeRule.setContent { FlTheme { GuideScreen(nav) } }

        waitForText("FLOP field guide")
        composeRule.onNodeWithText("FLOP field guide").assertIsDisplayed()
        waitForText("Never share your seed phrase")
        composeRule.onNodeWithText("Never share your seed phrase", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Bundled ${bundledGuideUpdatedAt()}", substring = true).assertIsDisplayed()
    }

    @Test
    fun guideScreen_expandsTheSecondSectionOnTap() {
        composeRule.setContent { FlTheme { GuideScreen(nav) } }

        waitForText("Testnet setup: wallet, network and faucet")
        composeRule.onNodeWithText("Testnet setup: wallet, network and faucet").performScrollTo()
        composeRule.onNodeWithText("Testnet setup: wallet, network and faucet").performClick()

        waitForText("Create a testnet wallet")
        assertTrue(
            composeRule
                .onAllNodesWithText("Create a testnet wallet", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
    }

    @Test
    fun guideScreen_firstSectionStartsExpanded() {
        composeRule.setContent { FlTheme { GuideScreen(nav) } }

        waitForText("What is FLOP?")
        assertTrue(
            composeRule
                .onAllNodesWithText("FLOP is a Substrate Layer-1 blockchain", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
    }
}
