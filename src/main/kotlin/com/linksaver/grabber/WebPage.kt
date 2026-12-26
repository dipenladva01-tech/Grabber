package com.linksaver.grabber

import java.net.URI

/** Finds media that an ordinary web page points to. */
object WebPage {
    private val flags = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    private val metaTag = Regex("""<meta\s[^>]*>""", flags)
    private val attr = Regex("""([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""")
    private val titleTag = Regex("""<title[^>]*>(.*?)</title>""", flags)
    private val jsonLd = Regex("""<script[^>]*application/ld\+json[^>]*>(.*?)</script>""", flags)
    private val player = Regex("""<(video|audio)\b([^>]*)>(.*?)</\1>""", flags)
    private val source = Regex("""<source\b[^>]*>""", flags)
    private val hidden = Regex("""https?:(?:\\?/){2}[^\s"'<>]+?\.(m3u8|mp4|mp3|m4a)(?:\?[^\s"'<>]*)?(?=["'\s<])""", RegexOption.IGNORE_CASE)

    /** Media the page openly declares, best guess first. */
    fun declared(page: Page, want: Want): List<Media> {
        val title = title(page.html)
        val found = ArrayList<Media>()
        fun add(raw: String?, kind: Kind) { resolve(raw, page.url)?.let { found += Media(it, kind, title) } }

        for (m in jsonLd.findAll(page.html)) {
            val root = runCatching { Json.parse(m.groupValues[1].trim()) }.getOrNull()
            walk(root) { o ->
                val types = (o["@type"] as? String)?.let(::listOf) ?: o["@type"].list().orEmpty()
                if ("VideoObject" in types) add(o["contentUrl"] as? String, Kind.VIDEO)
                if ("AudioObject" in types) add(o["contentUrl"] as? String, Kind.AUDIO)
            }
        }
        for (k in listOf("og:video:secure_url", "og:video:url", "og:video", "twitter:player:stream")) add(meta(page.html, k), Kind.VIDEO)
        for (k in listOf("og:audio:secure_url", "og:audio:url", "og:audio")) add(meta(page.html, k), Kind.AUDIO)
        for (m in player.findAll(page.html)) {
            val kind = if (m.groupValues[1].equals("audio", true)) Kind.AUDIO else Kind.VIDEO
            add(attrs(m.groupValues[2])["src"], kind)
            source.findAll(m.groupValues[3]).map { attrs(it.value) }
                .sortedByDescending { "mp4" in (it["type"].orEmpty() + it["src"].orEmpty()) }
                .forEach { add(it["src"], kind) }
        }
        return order(found, want)
    }

    /** Media addresses buried in the page's scripts. Less certain: it could be an advert or a preview. */
    fun buried(page: Page, want: Want): List<Media> = order(
        hidden.findAll(page.html).mapNotNull { m ->
            val kind = if (m.groupValues[1].lowercase() in setOf("mp3", "m4a")) Kind.AUDIO else Kind.VIDEO
            resolve(m.value.replace("\\/", "/").replace("\\u0026", "&"), page.url)?.let { Media(it, kind, title(page.html)) }
        }.toList(), want
    )

    fun picture(page: Page): Media? =
        listOf("og:image:secure_url", "og:image", "og:image:url", "twitter:image", "twitter:image:src")
            .firstNotNullOfOrNull { resolve(meta(page.html, it), page.url) }
            ?.let { Media(it, Kind.IMAGE, title(page.html)) }

    fun title(html: String): String? =
        (meta(html, "og:title") ?: titleTag.find(html)?.groupValues?.get(1))?.let { Types.clean(unescape(it)) }?.ifEmpty { null }

    private fun order(all: List<Media>, want: Want): List<Media> {
        val unique = all.distinctBy { it.url }
        return if (want == Want.AUDIO) unique.sortedByDescending { it.kind == Kind.AUDIO }
        else if (want == Want.VIDEO) unique.filter { it.kind == Kind.VIDEO } else unique.sortedByDescending { it.kind == Kind.VIDEO }
    }

    private fun meta(html: String, key: String): String? = metaTag.findAll(html).map { attrs(it.value) }
        .firstOrNull { (it["property"] ?: it["name"]).equals(key, true) && !it["content"].isNullOrBlank() }?.get("content")

    private fun attrs(tag: String) = attr.findAll(tag).associate { m ->
        m.groupValues[1].lowercase() to m.groupValues.drop(2).firstOrNull { it.isNotEmpty() }.orEmpty()
    }

    private fun walk(v: Any?, visit: (Map<String, Any?>) -> Unit) {
        v.obj()?.let { o -> visit(o); o.values.forEach { walk(it, visit) } }
        v.list()?.forEach { walk(it, visit) }
    }

    fun resolve(raw: String?, base: String): String? {
        val clean = unescape(raw?.trim().orEmpty()).replace(" ", "%20")
        if (clean.isEmpty()) return null
        val full = runCatching { URI(base).resolve(clean).toString() }.getOrDefault(clean)
        return full.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }

    private val entity = Regex("""&(#x[0-9a-f]{1,6}|#\d{1,7}|amp|quot|apos|lt|gt|nbsp);""", RegexOption.IGNORE_CASE)
    private fun unescape(s: String) = entity.replace(s) { m ->
        val e = m.groupValues[1].lowercase()
        val code = if (e.startsWith("#x")) e.drop(2).toInt(16) else if (e.startsWith("#")) e.drop(1).toInt() else -1
        when {
            code >= 0 -> if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else ""
            else -> mapOf("amp" to "&", "quot" to "\"", "apos" to "'", "lt" to "<", "gt" to ">", "nbsp" to " ").getValue(e)
        }
    }
}
