package ru.e1173.nookast.data.remote

import java.io.ByteArrayInputStream
import java.lang.management.ManagementFactory
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The RSS handler allocates little per element (refresh GC storm, BL-046) and still reads every
 * feed exactly as the handler before it did ([referenceParsePublicRssFeed]).
 */
class RssParserAllocationTest {
    @Test
    fun feedsReadExactlyAsBefore() {
        listOf(richFeed(items = 40), atomFeed(), oddFeed()).forEach { xml ->
            assertEquals(parse(xml, ::referenceParsePublicRssFeed), parse(xml, ::parsePublicRssFeed))
        }
    }

    /**
     * Real feeds, when a folder of them is given (`NOOKAST_FEEDS_DIR`, files `*.xml`): they never go
     * into the repository, so this runs only by hand (docs/PERFORMANCE.md).
     */
    @Test
    fun realFeedsReadExactlyAsBefore() {
        val dir = System.getenv("NOOKAST_FEEDS_DIR")?.let { java.io.File(it) }
        org.junit.Assume.assumeTrue(dir != null && dir.isDirectory)
        val feeds = dir!!.listFiles { file -> file.name.endsWith(".xml") }.orEmpty()
        assertTrue(feeds.isNotEmpty())
        feeds.forEach { file ->
            val xml = file.readText()
            assertEquals(file.name, parse(xml, ::referenceParsePublicRssFeed), parse(xml, ::parsePublicRssFeed))
        }
    }

    /**
     * safePublicUrl's result reads back unchanged, which lets an item keep the URLs it already
     * checked instead of parsing them again when it closes.
     */
    @Test
    fun aCheckedUrlReadsBackUnchanged() {
        listOf(
            "https://cdn.example.test/a b.mp3", "HTTPS://CDN.Example.TEST:443/x.mp3?q=a b&r=%41#frag",
            "http://example.test:80/../x/./y.mp3", "https://пример.рф/эпизод.mp3?ключ=значение",
            "https://example.test/%7e/%2F/x.mp3?a=%zz", "https://user:pa ss@example.test/x.mp3",
            "https://example.test/x.mp3?url=https://other.test/y.mp3#t=10",
            "https://op3.dev/e/https://pscrb.fm/rss/p/https://cdn.example.test/1.mp3",
            "https://example.test/été.mp3", "https://[::1]:8443/x.mp3", "https://example.test/x?a=1;b=2|c",
        ).forEach { raw ->
            val once = raw.toHttpUrlOrNull()!!.toString()
            assertEquals(raw, once, once.toHttpUrlOrNull()!!.toString())
        }
    }

    /**
     * A long feed of nested Podcasting 2.0 tags, as the longest feeds of the test account are
     * (80 elements an item). The handler now costs a fraction of the one before it; the rest is
     * the XML parser's own work.
     */
    @Test
    fun aLongFeedAllocatesAFractionOfWhatItDid() {
        val xml = richFeed(items = 800)
        repeat(5) { parse(xml, ::parsePublicRssFeed); parse(xml, ::referenceParsePublicRssFeed) }
        val before = allocatedBytes { parse(xml, ::referenceParsePublicRssFeed) }
        val after = allocatedBytes { parse(xml, ::parsePublicRssFeed) }
        assertTrue("$after bytes now, $before before", after * 2 < before)
    }

    private fun parse(xml: String, parser: (java.io.InputStream) -> PublicRssFeed) =
        parser(ByteArrayInputStream(xml.toByteArray()))

    /** The least of three runs, so a JIT or GC hiccup in one run does not decide the test. */
    private fun allocatedBytes(block: () -> Unit): Long {
        val threads = ManagementFactory.getThreadMXBean()
        // Per-thread allocation counts are a HotSpot extension; elsewhere the bound is not checked.
        assumeTrue(threads is com.sun.management.ThreadMXBean)
        threads as com.sun.management.ThreadMXBean
        val id = Thread.currentThread().id
        return (1..3).minOf {
            val start = threads.getThreadAllocatedBytes(id)
            block()
            threads.getThreadAllocatedBytes(id) - start
        }
    }

    private fun richFeed(items: Int): String = buildString {
        append(
            """<?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"
                xmlns:podcast="https://podcastindex.org/namespace/1.0" xmlns:media="http://search.yahoo.com/mrss/"
                xmlns:content="http://purl.org/rss/1.0/modules/content/" xmlns:atom="http://www.w3.org/2005/Atom">
            <channel><title> Show </title><description>About the show</description>
            <itunes:author>Host</itunes:author><image><url>https://cdn.example.test/show.jpg</url><title>Show</title></image>
            <itunes:image href="https://cdn.example.test/show-itunes.jpg"/>
            <atom:link href="https://feed.example.test/rss" rel="self" type="application/rss+xml"/>
            """,
        )
        for (id in 1..items) {
            append(
                """
                <item><title>Episode $id: a title with &amp; entities</title>
                <guid isPermaLink="false">guid-$id</guid>
                <pubDate>Tue, ${id % 28 + 1} Dec 2026 21:00:00 GMT</pubDate>
                <description><![CDATA[<p>Show notes for episode $id with <a href="https://example.test/$id">a link</a>.</p>]]></description>
                <content:encoded><![CDATA[<p>Longer notes $id</p>]]></content:encoded>
                <enclosure url="https://cdn.example.test/episodes/$id.mp3?source=rss" length="123" type="audio/mpeg"/>
                <itunes:duration>${id % 3}:${id % 60}:07</itunes:duration>
                <itunes:season>${id % 4 + 1}</itunes:season><itunes:episode>$id</itunes:episode>
                <itunes:image href="https://cdn.example.test/episodes/$id.jpg"/>
                <itunes:explicit>false</itunes:explicit><itunes:episodeType>full</itunes:episodeType>
                <podcast:transcript url="https://cdn.example.test/$id.vtt" type="text/vtt"/>
                <podcast:chapters url="https://cdn.example.test/$id.json" type="application/json+chapters"/>
                <podcast:person role="host" img="https://cdn.example.test/host.jpg">Host</podcast:person>
                <podcast:person role="guest">Guest $id</podcast:person>
                <podcast:soundbite startTime="${id * 10}" duration="30">Soundbite</podcast:soundbite>
                <media:content url="https://cdn.example.test/$id-cover.png" medium="image"/>
                </item>
                """,
            )
        }
        append("</channel></rss>")
    }

    private fun atomFeed(): String = """<?xml version="1.0" encoding="utf-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom"><title>Atom show</title><subtitle>Sub</subtitle>
        <author><name>Writer</name></author><logo>https://cdn.example.test/logo.png</logo>
        <entry><id>urn:1</id><title>First</title><updated>2026-12-15T21:00:00+03:00</updated>
        <summary>Sum</summary><link rel="alternate" href="https://example.test/1"/>
        <link rel="enclosure" href="https://cdn.example.test/1.m4a" type="audio/mp4"/></entry>
        <entry><id>urn:2</id><title>Second</title><published>2026-12-16T21:00:00Z</published>
        <link rel="Enclosure" href="HTTP://CDN.example.test:80/2 two.m4a"/></entry>
        </feed>"""

    private fun oddFeed(): String = """<?xml version="1.0"?>
        <rss xmlns:ITUNES="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:Media="http://search.yahoo.com/mrss/">
        <channel><TITLE>Upper</TITLE><ITUNES:IMAGE HREF="https://cdn.example.test/u.jpg"/>
        <item><Title>  Spaced  </Title><enclosure URL=" https://cdn.example.test/u 1.mp3 "/>
        <pubDate>2026-12-15T21:00:00</pubDate><ITUNES:DURATION>3600</ITUNES:DURATION>
        <Media:thumbnail url="ftp://cdn.example.test/no.jpg"/><itunes:season>0</itunes:season>
        <itunes:episode>-1</itunes:episode><guid></guid></item>
        <item><title>No media</title><enclosure url="ftp://cdn.example.test/x.mp3"/></item>
        <item><title></title><enclosure url="https://cdn.example.test/blank-title.mp3"/></item>
        <item><title>Nested <b>bold</b> text</title><enclosure url="https://cdn.example.test/n.mp3"/>
        <description>Before <![CDATA[inside]]> after</description></item>
        </channel></rss>"""
}
