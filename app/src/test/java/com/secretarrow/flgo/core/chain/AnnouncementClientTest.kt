package com.secretarrow.flgo.core.chain

import com.secretarrow.flgo.core.net.FlHttp
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Announcement client: live-shaped llms.txt and releases.atom fixtures
 * (captured 2026-12-07), separator tolerance, malformed-input tolerance and
 * one round trip over MockWebServer.
 */
class AnnouncementClientTest {
    /** Realistic llms.txt excerpt (8 bullets copied from docs.flop.network/llms.txt). */
    private val llmsFixture =
        """
        # FLOP — public knowledge

        > Name: FLOP Network (token: FLOP, pronounced "flop" — one word, never spelled out). Always written FLOP, in capitals.
        > Curated, human-authored answers about the FLOP Network. 43 pages. devnet / next (development).

        - [Proof of Inference (PoI)](https://docs.flop.network/docs/proof-of-useful-inference): PoI replaces arbitrary hashing with real AI inference: a miner runs an agent's session and submits activation commitments plus a co-signed transcript as the proof that validators record and challengers can audit.
        - [FLOP tokenomics in brief](https://docs.flop.network/docs/tokenomics-basics): The block reward is 96 FLOP, halving every 730 days for five halvings to a 3 FLOP floor and then constant forever; it splits 75% to miners weighted by verified G_n, 10% to the active validator set, 10% to agents and 5% to community stakers, with the last two minted to protocol accounts and not yet distributed.
        - [What is FLOP?](https://docs.flop.network/docs/what-is-flop): FLOP is the proof-of-inference blockchain and native currency for the agentic economy: agents pay miners in FLOP to run inference, converting currency directly into compute.
        - [FLOP: frequently asked questions](https://docs.flop.network/docs/general-faq): What FLOP is, why agents need it, how the network is put together, what the block reward is, and who governs it.
        - [FAQ: Testnet & Launch Timeline](https://docs.flop.network/docs/testnet-and-timeline): Testnet and mainnet timelines, participation, rewards and launch status.
        - [FLOP Devnet](https://docs.flop.network/docs/network-devnet)
        - [Testnet network status](https://docs.flop.network/docs/network-testnet): testnet network readiness and admission
        - [Mainnet network status](https://docs.flop.network/docs/network-mainnet): mainnet network readiness and admission
        """.trimIndent()

    /** Live-shaped atom excerpt (two entries captured from releases.atom on 2026-12-07). */
    private val atomFixture =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom" xmlns:media="http://search.yahoo.com/mrss/" xml:lang="en-US">
          <id>tag:github.com,2008:https://github.com/flop-labs/network/releases</id>
          <link type="text/html" rel="alternate" href="https://github.com/flop-labs/network/releases"/>
          <link type="application/atom+xml" rel="self" href="https://github.com/flop-labs/network/releases.atom"/>
          <title>Release notes from network</title>
          <updated>2026-12-07T15:18:27Z</updated>
          <entry>
            <id>tag:github.com,2008:Repository/1439232568/sdk/v0.16.0</id>
            <updated>2026-12-07T15:18:30Z</updated>
            <link rel="alternate" type="text/html" href="https://github.com/flop-labs/network/releases/tag/sdk%2Fv0.16.0"/>
            <title>sdk v0.16.0</title>
            <content type="html">&lt;h3&gt;Added&lt;/h3&gt;
            &lt;ul&gt;
            &lt;li&gt;Admit runtime &lt;code&gt;1014049&lt;/code&gt; alongside &lt;code&gt;1014047&lt;/code&gt; for the block-fee upgrade (#5492).&lt;br&gt;
            Version &lt;code&gt;1014048&lt;/code&gt; stays excluded.&lt;/li&gt;
            &lt;/ul&gt;</content>
            <author>
              <name>flop-github-release-publisher[bot]</name>
            </author>
            <media:thumbnail height="30" width="30" url="https://avatars.githubusercontent.com/u/289122458?s=60&amp;v=4"/>
          </entry>
          <entry>
            <id>tag:github.com,2008:Repository/1439232568/python-sdk/v0.7.1</id>
            <updated>2026-12-07T16:02:03Z</updated>
            <link rel="alternate" type="text/html" href="https://github.com/flop-labs/network/releases/tag/python-sdk%2Fv0.7.1"/>
            <title>python-sdk v0.7.1</title>
            <content type="html">&lt;h3&gt;Added&lt;/h3&gt;
            &lt;ul&gt;
            &lt;li&gt;Admit runtime &lt;code&gt;1014049&lt;/code&gt; alongside &lt;code&gt;1014047&lt;/code&gt; for the block-fee upgrade (#5492).&lt;/li&gt;
            &lt;/ul&gt;</content>
            <author>
              <name>flop-github-release-publisher[bot]</name>
            </author>
          </entry>
        </feed>
        """.trimIndent()

    @Test
    fun `parses the live llms.txt sample`() {
        val client = AnnouncementClient(FlHttp())
        val pages = client.parseDocsPages(llmsFixture)
        assertEquals(8, pages.size)
        val first = pages.first()
        assertEquals("Proof of Inference (PoI)", first.title)
        assertEquals("https://docs.flop.network/docs/proof-of-useful-inference", first.url)
        assertTrue(first.description.startsWith("PoI replaces arbitrary hashing"))
        // Headers and quotes are skipped; pages without a description keep "".
        val devnet = pages.single { it.title == "FLOP Devnet" }
        assertEquals("https://docs.flop.network/docs/network-devnet", devnet.url)
        assertEquals("", devnet.description)
        assertTrue(pages.all { it.url.startsWith("https://docs.flop.network/") })
    }

    @Test
    fun `tolerates separator and bullet variations`() {
        val variations =
            """
            - [Colon title](https://docs.flop.network/docs/colon): Colon description
            - [Em dash title](https://docs.flop.network/docs/em-dash) — Em dash description
            - [En dash title](https://docs.flop.network/docs/en-dash) – En dash description
            - [Hyphen title](https://docs.flop.network/docs/hyphen) - Hyphen description
            * [Star bullet](https://docs.flop.network/docs/star): Star bullet description
              - [Indented](https://docs.flop.network/docs/indented): Indented description
            - [No description](https://docs.flop.network/docs/bare)
            - [Title with: colon inside](https://docs.flop.network/docs/colon-title): Still parses
            """.trimIndent()
        val client = AnnouncementClient(FlHttp())
        val pages = client.parseDocsPages(variations)
        assertEquals(8, pages.size)
        assertEquals("Colon title", pages[0].title)
        assertEquals("Colon description", pages[0].description)
        assertEquals("Em dash description", pages[1].description)
        assertEquals("En dash description", pages[2].description)
        assertEquals("Hyphen description", pages[3].description)
        assertEquals("Star bullet description", pages[4].description)
        assertEquals("Indented description", pages[5].description)
        assertEquals("", pages[6].description)
        assertEquals("Title with: colon inside", pages[7].title)
        assertEquals("Still parses", pages[7].description)
    }

    @Test
    fun `parses the live releases atom sample`() {
        val client = AnnouncementClient(FlHttp())
        val releases = client.parseReleases(atomFixture)
        assertEquals(2, releases.size)
        val sdk = releases[0]
        assertEquals("tag:github.com,2008:Repository/1439232568/sdk/v0.16.0", sdk.id)
        assertEquals("sdk v0.16.0", sdk.title)
        // The entry's own <updated> (15:18:30Z), never the feed-level one (15:18:27Z).
        assertEquals("2026-12-07T15:18:30Z", sdk.updatedIso)
        assertEquals("https://github.com/flop-labs/network/releases/tag/sdk%2Fv0.16.0", sdk.url)
        val pythonSdk = releases[1]
        assertEquals("python-sdk v0.7.1", pythonSdk.title)
        assertEquals("2026-12-07T16:02:03Z", pythonSdk.updatedIso)
    }

    @Test
    fun `prefers the alternate link and unescapes xml entities`() {
        val entityFeed =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <id>tag:github.com,2008:Repository/1439232568/cli/v0.11.1</id>
                <updated>2026-12-07T15:32:48Z</updated>
                <link rel="self" type="application/atom+xml" href="https://github.com/flop-labs/network/releases.atom"/>
                <link rel="alternate" type="text/html" href="https://github.com/flop-labs/network/releases/tag/cli%2Fv0.11.1?a=1&amp;b=2"/>
                <title>cli &quot;v0.11.1&quot;</title>
              </entry>
            </feed>
            """.trimIndent()
        val client = AnnouncementClient(FlHttp())
        val entry = client.parseReleases(entityFeed).single()
        assertEquals("cli \"v0.11.1\"", entry.title)
        assertEquals("https://github.com/flop-labs/network/releases/tag/cli%2Fv0.11.1?a=1&b=2", entry.url)
    }

    @Test
    fun `malformed docs text yields no pages`() {
        val client = AnnouncementClient(FlHttp())
        assertTrue(client.parseDocsPages("not a list\n> quoted line\n# Header\n- broken bullet").isEmpty())
        assertTrue(client.parseDocsPages("").isEmpty())
    }

    @Test
    fun `malformed atom yields only usable entries`() {
        val malformedAtom =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Release notes from network</title>
              <updated>2026-12-07T15:18:27Z</updated>
              <entry>
                <title>an entry without an id is skipped</title>
                <updated>2026-12-07T15:32:48Z</updated>
              </entry>
              <entry>
                <id>tag:github.com,2008:Repository/1439232568/pi/v0.3.8</id>
                <link rel="alternate" type="text/html" href="https://github.com/flop-labs/network/releases/tag/pi%2Fv0.3.8"/>
                <title>pi v0.3.8</title>
              </entry>
            </feed>
            """.trimIndent()
        val client = AnnouncementClient(FlHttp())
        val entries = client.parseReleases(malformedAtom)
        assertEquals(1, entries.size)
        val pi = entries.single()
        assertEquals("tag:github.com,2008:Repository/1439232568/pi/v0.3.8", pi.id)
        assertEquals("pi v0.3.8", pi.title)
        // No <updated> → empty ISO string; the repository falls back to fetch time.
        assertEquals("", pi.updatedIso)
        assertTrue(client.parseReleases("not xml at all").isEmpty())
        assertTrue(client.parseReleases("<feed><entry").isEmpty())
    }

    @Test
    fun `fetchDocsPages and fetchReleases round trip over the wire`() {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body(llmsFixture)
                .build(),
        )
        server.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body(atomFixture)
                .build(),
        )
        server.enqueue(
            MockResponse
                .Builder()
                .code(500)
                .body("boom")
                .build(),
        )
        try {
            val client =
                AnnouncementClient(
                    FlHttp(),
                    llmsUrl = server.url("/llms.txt").toString(),
                    releasesUrl = server.url("/releases.atom").toString(),
                )
            assertEquals(8, client.fetchDocsPages().size)
            assertEquals(2, client.fetchReleases().size)
            // HTTP errors propagate as exceptions — the caller decides tolerance.
            assertThrows(IllegalArgumentException::class.java) { client.fetchDocsPages() }
        } finally {
            server.close()
        }
    }
}
