package com.secretarrow.flgo.feature.ai

import androidx.test.core.app.ApplicationProvider
import com.secretarrow.flgo.core.data.model.GuideContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Loads the real bundled guide.json through Robolectric (assets are included). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AiContextAssetsTest {
    /** updatedAt as written in the bundled asset — the loader must mirror the asset, not a pinned date. */
    private fun bundledGuideUpdatedAt(): String {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val text =
            context
                .assets
                .open("guide.json")
                .bufferedReader()
                .use { it.readText() }
        return Regex("\"updatedAt\"\\s*:\\s*\"([^\"]+)\"").find(text)!!.groupValues[1]
    }

    @Test
    fun `loadGuide reads the bundled guide asset`() {
        val guide: GuideContent? = AiContext.loadGuide(ApplicationProvider.getApplicationContext())
        assertNotNull(guide)
        assertEquals(bundledGuideUpdatedAt(), guide?.updatedAt)
    }

    @Test
    fun `bundled guide has seven sections with ids and steps`() {
        val guide = AiContext.loadGuide(ApplicationProvider.getApplicationContext())!!
        assertEquals(7, guide.sections.size)
        assertEquals(
            listOf(
                "what-is-flop",
                "testnet-setup",
                "scored-phase",
                "airdrop-structure",
                "roles",
                "safety-anti-sybil",
                "official-links",
            ),
            guide.sections.map { it.id },
        )
        assertTrue(guide.sections.all { it.intro.isNotBlank() })
        assertTrue(guide.sections.all { it.steps.isNotEmpty() })
    }

    @Test
    fun `bundled guide feeds section titles into the system prompt`() {
        val guide = AiContext.loadGuide(ApplicationProvider.getApplicationContext())!!
        val prompt = AiContext.buildSystemPrompt(guide, emptyList(), null, faucet = null)
        assertTrue(prompt.contains("(Guide updated ${bundledGuideUpdatedAt()})"))
        assertTrue(prompt.contains("- What is FLOP?:"))
        assertTrue(prompt.contains("- Safety and anti-sybil rules:"))
        assertTrue(prompt.contains("User progress: 0 of 0 airdrop tasks done."))
    }
}
