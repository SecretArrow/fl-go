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
    @Test
    fun `loadGuide reads the bundled guide asset`() {
        val guide: GuideContent? = AiContext.loadGuide(ApplicationProvider.getApplicationContext())
        assertNotNull(guide)
        assertEquals("2026-12-07", guide?.updatedAt)
    }

    @Test
    fun `bundled guide has five sections with ids and steps`() {
        val guide = AiContext.loadGuide(ApplicationProvider.getApplicationContext())!!
        assertEquals(5, guide.sections.size)
        assertEquals(
            listOf("about-flop", "how-to-join", "anti-sybil-rules", "snapshot-timeline", "seed-safety-faq"),
            guide.sections.map { it.id },
        )
        assertTrue(guide.sections.all { it.intro.isNotBlank() })
        assertTrue(guide.sections.all { it.steps.isNotEmpty() })
    }

    @Test
    fun `bundled guide feeds section titles into the system prompt`() {
        val guide = AiContext.loadGuide(ApplicationProvider.getApplicationContext())!!
        val prompt = AiContext.buildSystemPrompt(guide, emptyList(), null, null)
        assertTrue(prompt.contains("(Guide updated 2026-12-07)"))
        assertTrue(prompt.contains("- What is the FLOP Network and the genesis airdrop?:"))
        assertTrue(prompt.contains("- Seed phrase safety FAQ:"))
        assertTrue(prompt.contains("User progress: 0 of 0 airdrop tasks done."))
    }
}
