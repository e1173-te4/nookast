package ru.e1173.nookast.data.remote

import java.io.InputStream
import java.util.Locale
import javax.xml.parsers.SAXParserFactory
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import ru.e1173.nookast.data.local.boundedDescription

/**
 * The RSS handler as it was before the refresh GC storm work (BL-046), kept verbatim as the
 * reference: the current parser must give the same feed for every input. Only the date parsing
 * calls the current [normalizeRssDate], whose equivalence RssDateNormalizationTest checks.
 */
internal fun referenceParsePublicRssFeed(input: InputStream): PublicRssFeed {
    val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
    val handler = ReferencePublicRssHandler()
    factory.newSAXParser().parse(input, handler)
    return handler.result()
}

private const val MAX_FIELD_CHARS = 64 * 1024
private const val MAX_DEPTH = 64
private const val MAX_ELEMENTS = 200_000

private class ReferencePublicRssHandler : DefaultHandler() {
    private data class Frame(val name: String, val text: StringBuilder = StringBuilder())
    private data class EpisodeBuilder(
        var guid: String = "",
        var title: String = "",
        var description: String = "",
        var publishedAt: String = "",
        var durationSeconds: Int = 0,
        var artworkUrl: String = "",
        var mediaUrl: String = "",
        var season: Int? = null,
        var episodeNumber: Int? = null,
    )

    private val stack = ArrayDeque<Frame>()
    private val episodes = mutableListOf<PublicRssEpisode>()
    private var item: EpisodeBuilder? = null
    private var feedTitle = ""
    private var feedDescription = ""
    private var feedAuthor = ""
    private var feedArtwork = ""
    private var channelImageDepth = -1
    private var elementCount = 0

    override fun startElement(
        uri: String?,
        localName: String?,
        qName: String?,
        attributes: Attributes,
    ) {
        if (stack.size >= MAX_DEPTH || ++elementCount > MAX_ELEMENTS) {
            throw org.xml.sax.SAXException("Feed structure exceeds limits")
        }
        val name = elementName(localName, qName)
        stack.addLast(Frame(name))
        when (name) {
            "item", "entry" -> item = EpisodeBuilder()
            "image" -> if (item == null && namespacePrefix(qName).isEmpty()) {
                channelImageDepth = stack.size
            }
            "enclosure" -> item?.mediaUrl = attributes.value("url").safePublicUrl()
            "link" -> if (item != null && attributes.value("rel").equals("enclosure", true)) {
                item?.mediaUrl = attributes.value("href").safePublicUrl()
            }
            "itunes:image", "media:thumbnail" -> {
                val image = (attributes.value("href") ?: attributes.value("url")).safePublicUrl()
                if (item == null) feedArtwork = image.ifBlank { feedArtwork }
                else item?.artworkUrl = image.ifBlank { item?.artworkUrl.orEmpty() }
            }
            "media:content" -> {
                val isImage = attributes.value("medium").equals("image", true) ||
                    attributes.value("type")?.startsWith("image/", true) == true
                if (isImage) {
                    val image = attributes.value("url").safePublicUrl()
                    if (item == null) feedArtwork = image.ifBlank { feedArtwork }
                    else item?.artworkUrl = image.ifBlank { item?.artworkUrl.orEmpty() }
                }
            }
        }
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        // Only the innermost element collects text, up to a limit (X-08, N-06): appending to every
        // open frame copied a large feed once per nesting level.
        val frame = stack.lastOrNull() ?: return
        val room = MAX_FIELD_CHARS - frame.text.length
        if (room > 0) frame.text.append(ch, start, minOf(length, room))
    }

    override fun endElement(uri: String?, localName: String?, qName: String?) {
        val name = elementName(localName, qName)
        val frame = stack.removeLastOrNull() ?: return
        val value = frame.text.toString().trim()
        val active = item
        if (active != null && name !in setOf("item", "entry")) {
            when (name) {
                "guid", "id" -> active.guid = value.ifBlank { active.guid }
                "title" -> active.title = value.ifBlank { active.title }
                "description", "summary", "content", "itunes:summary" ->
                    active.description = value.ifBlank { active.description }
                "pubdate", "published", "updated" ->
                    active.publishedAt = normalizeRssDate(value).ifBlank { active.publishedAt }
                "itunes:duration", "duration" ->
                    active.durationSeconds = parseRssDuration(value).coerceAtLeast(active.durationSeconds)
                // itunes:season / itunes:episode, or podcast:season / podcast:episode (Podcasting 2.0).
                "itunes:season", "season" -> active.season = value.toIntOrNull()?.takeIf { it > 0 } ?: active.season
                "itunes:episode", "episode" -> active.episodeNumber = value.toIntOrNull()?.takeIf { it >= 0 } ?: active.episodeNumber
            }
        } else if (active == null) {
            when (name) {
                "title" -> feedTitle = value.ifBlank { feedTitle }
                "description", "subtitle" -> feedDescription = value.ifBlank { feedDescription }
                "itunes:author", "managingeditor", "name" -> feedAuthor = value.ifBlank { feedAuthor }
                "logo", "icon" -> feedArtwork = value.safePublicUrl().ifBlank { feedArtwork }
                "url" -> if (channelImageDepth > 0) {
                    feedArtwork = value.safePublicUrl().ifBlank { feedArtwork }
                }
            }
        }
        if (name == "item" || name == "entry") {
            item?.let { candidate ->
                val mediaUrl = candidate.mediaUrl.safePublicUrl()
                if (candidate.title.isNotBlank() && mediaUrl.isNotBlank()) {
                    episodes += PublicRssEpisode(
                        guid = candidate.guid.trim(),
                        title = candidate.title.trim(),
                        description = candidate.description.trim().boundedDescription(),
                        publishedAt = candidate.publishedAt.trim(),
                        durationSeconds = candidate.durationSeconds.coerceAtLeast(0),
                        artworkUrl = candidate.artworkUrl.safePublicUrl(),
                        mediaUrl = mediaUrl,
                        season = candidate.season,
                        episodeNumber = candidate.episodeNumber,
                    )
                }
            }
            item = null
        }
        if (name == "image" && channelImageDepth == stack.size + 1) channelImageDepth = -1
    }

    fun result(): PublicRssFeed {
        if (episodes.isEmpty() && feedTitle.isBlank()) {
            throw IllegalArgumentException("RSS/Atom document contains no feed data")
        }
        return PublicRssFeed(
            title = feedTitle.trim(),
            description = feedDescription.trim().boundedDescription(),
            author = feedAuthor.trim(),
            artworkUrl = feedArtwork.safePublicUrl(),
            episodes = episodes,
        )
    }
}

private fun Attributes.value(name: String): String? = (0 until length)
    .firstOrNull { index -> getLocalName(index).equals(name, true) || getQName(index).equals(name, true) }
    ?.let(::getValue)

private fun elementName(localName: String?, qName: String?): String {
    val local = localName.orEmpty().lowercase(Locale.ROOT)
    val qualified = qName.orEmpty().lowercase(Locale.ROOT)
    val prefix = namespacePrefix(qName)
    return if (prefix in setOf("itunes", "media")) "$prefix:$local" else local.ifBlank { qualified }
}

private fun namespacePrefix(qName: String?): String = qName.orEmpty()
    .substringBefore(':', "")
    .lowercase(Locale.ROOT)

private fun String?.safePublicUrl(): String = this?.trim()?.toHttpUrlOrNull()
    ?.takeIf { it.scheme == "https" || it.scheme == "http" }
    ?.toString()
    .orEmpty()
