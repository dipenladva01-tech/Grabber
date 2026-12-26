package com.linksaver.grabber

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/** Our own downloader. Blocking: call from a background thread. */
class Grabber(private val listener: Listener, private val rules: Rules? = null) {
    private val http = Http(listener)
    private var page: Page? = null

    /**
     * Downloads what [url] points to into [dir].
     * Throws [NoMediaException] when this library can't find anything it can handle.
     */
    fun grab(url: String, want: Want, dir: File): List<Grabbed> {
        listener.status("Checking the link", null)
        val uri = runCatching { URI(url) }.getOrNull()
        // Downloaded rules go first, so they can correct what is built in.
        val site = uri?.let { u -> (rules?.load()?.sites.orEmpty() + sites).firstOrNull { it.matches(u) } }
        if (site != null) {
            val media = try { reading { site.extract(uri, want, http) } } catch (e: NoMediaException) { emptyList() }
            val saved = media.mapNotNull { listener.check(); fetch(it, url, want, dir) }
            if (saved.isNotEmpty()) return saved
            // The site may have changed; it can still work as an ordinary page.
        }

        val c = reading { http.open(url) }
        try {
            val address = c.url.toString()
            if (Types.isHls(c.contentType, address)) return listOf(stream(Media(address, Kind.VIDEO), null, want, dir))
            if (Types.isFile(c.contentType)) return listOf(file(c, null, null, dir))
            if ("html" !in Types.mime(c.contentType)) throw NoMediaException("Not a page or a file this can read")
            page = Page(address, reading { http.readText(c.inputStream) })
        } finally {
            c.disconnect()
        }
        val p = page!!
        if (want == Want.IMAGE) return listOf(picture(dir) ?: throw NoMediaException("No picture found"))
        return listOf(firstWorking(WebPage.declared(p, want), p.url, want, dir) ?: throw NoMediaException("No media declared in the page"))
    }

    /** Second try after [grab] found nothing: looks inside the page's scripts. */
    fun grabBuried(want: Want, dir: File): Grabbed? {
        val p = page ?: return null
        return firstWorking(WebPage.buried(p, want).take(5), p.url, want, dir)
    }

    /** The main picture of the page [grab] opened. */
    fun picture(dir: File): Grabbed? {
        val p = page ?: return null
        return WebPage.picture(p)?.let { fetch(it, p.url, Want.IMAGE, dir) }
    }

    private fun firstWorking(all: List<Media>, referer: String, want: Want, dir: File): Grabbed? =
        all.firstNotNullOfOrNull { listener.check(); fetch(it, referer, want, dir) }

    /** Null when the address doesn't lead to the promised kind of media, such as an embedded player page. */
    private fun fetch(m: Media, referer: String, want: Want, dir: File): Grabbed? {
        val c = try { http.open(m.url, referer) } catch (e: IOException) { return null }
        try {
            if (Types.isHls(c.contentType, c.url.toString())) {
                return try { stream(m, referer, want, dir) } catch (e: NoMediaException) { null }
            }
            if (!Types.isFile(c.contentType)) return null
            if (m.kind == Kind.IMAGE && !Types.mime(c.contentType).startsWith("image/")) return null
            return file(c, m, referer, dir)
        } finally {
            c.disconnect()
        }
    }

    private fun file(c: HttpURLConnection, m: Media?, referer: String?, dir: File): Grabbed {
        var name = Types.fileName(c.getHeaderField("Content-Disposition"), c.url.toString(), c.contentType)
        if (m?.title != null) {
            val ext = Types.extension(c.contentType) ?: name.substringAfterLast('.', "").ifEmpty { null }
            name = m.title + (ext?.let { ".$it" } ?: "")
        }
        val out = unused(dir, name)
        http.save(c, out, referer)
        return Grabbed(out.name, Types.kindOf(c.contentType, name), listOf(out), needsMuxing = false)
    }

    private fun stream(m: Media, referer: String?, want: Want, dir: File): Grabbed {
        val parts = Hls(http, listener).download(m.url, referer, dir, want)
        val audio = want == Want.AUDIO
        val base = m.title ?: Types.fileName(null, m.url, null).substringBeforeLast('.').ifEmpty { "stream" }
        return Grabbed(base + if (audio) ".m4a" else ".mp4", if (audio) Kind.AUDIO else Kind.VIDEO, parts, needsMuxing = true)
    }

    private fun unused(dir: File, name: String): File {
        val base = name.substringBeforeLast('.')
        val ext = name.substring(base.length)
        return generateSequence(1) { it + 1 }.map { File(dir, if (it == 1) name else "$base ($it)$ext") }.first { !it.exists() }
    }

    /** Failing to read a link isn't final: the caller may have another way to open it. */
    private inline fun <T> reading(block: () -> T): T = try { block() } catch (e: IOException) {
        throw NoMediaException(e.message ?: "Couldn't open the link", e)
    } catch (e: IllegalArgumentException) {
        throw NoMediaException("Couldn't understand the site's reply", e)
    }

    companion object {
        /** Sites with their own rules. Add new ones here. */
        val sites: List<Site> = listOf(ArchiveOrg)
    }
}
