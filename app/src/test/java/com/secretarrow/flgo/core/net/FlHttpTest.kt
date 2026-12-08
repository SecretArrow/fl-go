package com.secretarrow.flgo.core.net

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * FlHttp: timeout budgets and transport-failure mapping.
 *
 * The transport-retry policy is exercised by construction: `postJson` opts in
 * via `retryOnTransportError = true` (default) while `AiClient` chat POSTs
 * pass `false` so a lost paid generation is never re-sent. Wire-level
 * disconnect simulation would need mockwebserver socket effects, which the
 * pinned 5.1.0 API does not expose portably — so the failure mapping is
 * verified against a real closed port instead.
 */
class FlHttpTest {
    @Test
    fun `the shared client keeps the 60 second budget`() {
        val http = FlHttp()
        assertEquals(60L, http.callTimeoutSeconds)
        assertEquals(60L, http.readTimeoutSeconds)
    }

    @Test
    fun `the AI variant gets the long generation budget`() {
        val http = FlHttp().withAiTimeouts()
        assertEquals(FlHttp.AI_TOTAL_TIMEOUT_SECONDS, http.callTimeoutSeconds)
        assertEquals(FlHttp.AI_TOTAL_TIMEOUT_SECONDS, http.readTimeoutSeconds)
    }

    @Test
    fun `a connection failure surfaces as an IOException`() {
        val server = mockwebserver3.MockWebServer()
        server.start()
        val url = server.url("/closed").toString()
        server.close()
        assertThrows(IOException::class.java) {
            FlHttp().getText(url)
        }
        assertThrows(IOException::class.java) {
            FlHttp().postJson(url, """{"a":1}""")
        }
    }
}
