package com.secretarrow.flgo.core.net

import java.io.IOException
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** FlHttp: timeout budgets, the transport retry policy and its AI opt-out. */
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
    fun `postJson retries the transport failure once by default`() {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DISCONNECT_AT_START).build())
        server.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body("ok")
                .build(),
        )
        try {
            val response = FlHttp().postJson(server.url("/x").toString(), """{"a":1}""")
            assertTrue(response.isSuccessful)
            assertEquals(2, server.requestCount) // disconnected first attempt + retry
        } finally {
            server.close()
        }
    }

    @Test
    fun `postJson without the transport retry sends the request exactly once`() {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DISCONNECT_AT_START).build())
        server.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body("never consumed")
                .build(),
        )
        try {
            assertThrows(IOException::class.java) {
                FlHttp().postJson(
                    server.url("/x").toString(),
                    """{"a":1}""",
                    retryOnTransportError = false,
                )
            }
            // The second response stays queued: a paid generation is never re-sent.
            assertEquals(1, server.requestCount)
        } finally {
            server.close()
        }
    }
}
