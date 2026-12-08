package com.secretarrow.flgo.core.chain

import com.secretarrow.flgo.core.net.FlHttp

/**
 * Ecosystem announcement sources (module E):
 * - `https://docs.flop.network/llms.txt` — the curated docs knowledge-base
 *   index. Every page is one markdown bullet `- [Title](url): description`
 *   (the live file also accepts entries without a description and other
 *   separator dashes); a page whose title or text changes is treated as an
 *   announcement by [com.secretarrow.flgo.core.data.repo.AnnouncementRepositoryImpl].
 * - `https://github.com/flop-labs/network/releases.atom` — the GitHub
 *   releases feed (Atom XML) with one `<entry>` per published release.
 *
 * Parsing is dependency-free on purpose: the markdown bullets and the atom XML
 * are read by small hand-rolled scanners, so no parser library is added to the
 * app. Timeouts and HTTP errors propagate as exceptions from [FlHttp] — the
 * caller decides how tolerant to be (the repository wraps each source).
 *
 * The class and both fetchers are `open` so tests can substitute canned
 * sources without going through the network.
 */
open class AnnouncementClient(
    private val http: FlHttp,
    private val llmsUrl: String = DOCS_LLMS_URL,
    private val releasesUrl: String = RELEASES_ATOM_URL,
) {
    /** One page of the docs knowledge base (a single llms.txt bullet). */
    data class DocsPage(
        val title: String,
        val url: String,
        val description: String,
    )

    /**
     * One published GitHub release. [updatedIso] keeps the raw ISO-8601
     * timestamp of the atom `<updated>` element ("" when absent) so the
     * repository owns date interpretation.
     */
    data class ReleaseEntry(
        val id: String,
        val title: String,
        val updatedIso: String,
        val url: String?,
    )

    /** Fetches and parses the docs index (llms.txt). */
    open fun fetchDocsPages(): List<DocsPage> = parseDocsPages(http.getText(llmsUrl))

    /** Fetches and parses the releases atom feed. */
    open fun fetchReleases(): List<ReleaseEntry> = parseReleases(http.getText(releasesUrl))

    /**
     * Parses llms.txt markdown into pages. Header lines, quotes and anything
     * that is not a `- [Title](url)` bullet is skipped; `*` bullets, leading
     * indentation, `:`, em/en dash and `-` separators, and entries without a
     * description are all tolerated.
     */
    internal fun parseDocsPages(text: String): List<DocsPage> =
        text
            .lineSequence()
            .mapNotNull { line ->
                val match = docsLineRegex.matchEntire(line) ?: return@mapNotNull null
                val (title, url, description) = match.destructured
                DocsPage(
                    title = title.trim(),
                    url = url.trim(),
                    description = description.trim(),
                )
            }.filter { it.title.isNotEmpty() && it.url.isNotEmpty() }
            .toList()

    /**
     * Parses the atom XML feed into release entries. `<entry>` blocks are
     * extracted with a manual scanner; each block yields the first `<id>`,
     * `<title>`, `<updated>` and the `rel="alternate"` `<link>` href (falling
     * back to the first link). Entries without an id are skipped; XML entity
     * references are unescaped.
     */
    internal fun parseReleases(text: String): List<ReleaseEntry> {
        val entries = mutableListOf<ReleaseEntry>()
        var cursor = 0
        while (true) {
            val (block, next) = nextEntry(text, cursor) ?: break
            cursor = next
            parseEntry(block)?.let { entries += it }
        }
        return entries
    }

    /**
     * Locates the next `<entry>` block at or after [cursor]. Returns the block's
     * inner text and the scan cursor just past `</entry>`, or null when scanning
     * must stop: no further open tag, no `>` on it, no closing tag, or the open
     * tag's `>` landing after the closing tag.
     */
    private fun nextEntry(
        text: String,
        cursor: Int,
    ): Pair<String, Int>? {
        val start = text.indexOf("<entry", cursor)
        if (start < 0) return null
        val openEnd = text.indexOf('>', start)
        val end = text.indexOf(ENTRY_CLOSE, start)
        if (openEnd < 0 || end < 0 || openEnd > end) return null
        return text.substring(openEnd + 1, end) to end + ENTRY_CLOSE.length
    }

    /** Maps one `<entry>` block; returns null when the block has no usable id. */
    private fun parseEntry(block: String): ReleaseEntry? {
        val id = tagContent(block, "id")?.let(::xmlUnescape) ?: return null
        val title = tagContent(block, "title")?.let(::xmlUnescape)
        return ReleaseEntry(
            id = id,
            title = title?.takeIf { it.isNotEmpty() } ?: id,
            updatedIso = tagContent(block, "updated")?.let(::xmlUnescape) ?: "",
            url = linkHref(block),
        )
    }

    /** First text content of `<tag>…</tag>`, tolerating attributes on the open tag. */
    private fun tagContent(
        block: String,
        tag: String,
    ): String? {
        val open = "<$tag"
        val start = block.indexOf(open)
        if (start < 0) return null
        val contentStart = block.indexOf('>', start)
        if (contentStart < 0) return null
        val close = "</$tag>"
        val end = block.indexOf(close, contentStart)
        if (end < 0) return null
        return block.substring(contentStart + 1, end).trim().takeIf { it.isNotEmpty() }
    }

    /** href of the `rel="alternate"` link (the first link otherwise), or null. */
    private fun linkHref(block: String): String? {
        var cursor = 0
        var fallback: String? = null
        while (true) {
            val start = block.indexOf("<link", cursor)
            if (start < 0) return fallback
            val end = block.indexOf('>', start)
            if (end < 0) return fallback
            val tag = block.substring(start, end)
            cursor = end + 1
            val href = attrValue(tag, "href") ?: continue
            val unescaped = xmlUnescape(href)
            if (attrValue(tag, "rel") == "alternate") return unescaped
            if (fallback == null) fallback = unescaped
        }
    }

    /** Value of a double- or single-quoted attribute inside an XML tag string. */
    private fun attrValue(
        tag: String,
        name: String,
    ): String? {
        val double = tag.indexOf("$name=\"")
        if (double >= 0) {
            val from = double + name.length + 2
            val to = tag.indexOf('"', from)
            if (to > from) return tag.substring(from, to)
        }
        val single = tag.indexOf("$name='")
        if (single >= 0) {
            val from = single + name.length + 2
            val to = tag.indexOf('\'', from)
            if (to > from) return tag.substring(from, to)
        }
        return null
    }

    /** Minimal XML entity unescape; `&amp;` last so `&amp;lt;` stays escaped. */
    private fun xmlUnescape(text: String): String =
        text
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&amp;", "&")

    companion object {
        /** Docs knowledge-base index (markdown bullets, one per page). */
        const val DOCS_LLMS_URL: String = "https://docs.flop.network/llms.txt"

        /** GitHub releases atom feed of the network repositories. */
        const val RELEASES_ATOM_URL: String = "https://github.com/flop-labs/network/releases.atom"

        private const val ENTRY_CLOSE = "</entry>"

        /** One llms.txt bullet: `- [Title](url): description` (separator and description optional). */
        private val docsLineRegex = Regex("""^\s*[-*]\s*\[([^\]]+)]\(([^)\s]+)\)\s*(?:[:—–-]\s*(.*))?$""")
    }
}
