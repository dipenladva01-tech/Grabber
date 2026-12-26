package com.linksaver.grabber

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

class HttpStatusException(val code: Int, url: String) : IOException("HTTP $code from ${URL(url).host}")

class Http(private val listener: Listener) {
    /** Opens a link, following redirects (including http <-> https). Error statuses throw. */
    fun open(start: String, referer: String? = null, range: String? = null, timeoutMs: Int = 30_000, agent: String = USER_AGENT): HttpURLConnection {
        var url = URL(start)
        repeat(10) {
            if (url.protocol !in setOf("http", "https")) throw IOException("Unsupported link")
            val c = url.openConnection() as HttpURLConnection
            c.connectTimeout = timeoutMs.coerceAtMost(20_000)
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", agent)
            c.setRequestProperty("Accept", "*/*")
            c.setRequestProperty("Accept-Language", "en")
            // Byte counts must match the saved file, so no transparent compression.
            c.setRequestProperty("Accept-Encoding", "identity")
            referer?.let { c.setRequestProperty("Referer", it) }
            range?.let { c.setRequestProperty("Range", it) }
            val code = c.responseCode
            if (code in 200..299) return c
            val next = c.getHeaderField("Location")
            c.disconnect()
            if (code !in setOf(301, 302, 303, 307, 308)) throw HttpStatusException(code, url.toString())
            url = URL(url, next ?: throw IOException("Broken redirect"))
        }
        throw IOException("Too many redirects")
    }

    fun text(url: String, referer: String? = null, agent: String = USER_AGENT): String = open(url, referer, agent = agent).let { c ->
        try { readText(c.inputStream) } finally { c.disconnect() }
    }

    fun readText(input: InputStream, max: Int = 8_000_000): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < max) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toString("UTF-8")
    }

    /** One small piece of a stream, retried a few times. [length] below 0 means the whole file. */
    fun bytes(url: String, referer: String?, offset: Long = 0, length: Long = -1): ByteArray {
        var tries = 0
        while (true) {
            listener.check()
            try {
                val c = open(url, referer, if (length < 0) null else "bytes=$offset-${offset + length - 1}")
                try {
                    val all = c.inputStream.readBytes()
                    val want = c.contentLengthLong
                    if (want >= 0 && all.size.toLong() != want) throw IOException("Connection dropped")
                    if (length < 0) return all
                    // A server that ignores Range sends everything.
                    val part = if (c.responseCode == 206) all else all.copyOfRange(offset.toInt(), (offset + length).toInt().coerceAtMost(all.size))
                    if (part.size.toLong() != length) throw IOException("Incomplete stream piece")
                    return part
                } finally {
                    c.disconnect()
                }
            } catch (e: IOException) {
                if (++tries >= 4 || (e is HttpStatusException && e.code in 400..499 && e.code != 429)) throw e
                Thread.sleep(1000L * tries)
            }
        }
    }

    /** Saves an open response, resuming from where it stopped if the connection drops. */
    fun save(first: HttpURLConnection, out: File, referer: String?) {
        var c = first
        val url = c.url.toString()
        val total = c.contentLengthLong
        val tag = c.getHeaderField("ETag")
        var done = 0L
        var shown = -1L
        var tries = 0
        RandomAccessFile(out, "rw").use { file ->
            file.setLength(0)
            while (true) {
                try {
                    val input = c.inputStream
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        file.write(buf, 0, n)
                        done += n
                        val step = if (total > 0) done * 100 / total else done shr 20
                        if (step != shown) {
                            shown = step
                            listener.check()
                            if (total > 0) listener.status("Downloading $step%", done.toFloat() / total)
                            else listener.status("Downloading $step MB", null)
                        }
                    }
                    if (total <= 0 || done >= total) return
                    throw IOException("The connection dropped before the file finished")
                } catch (e: IOException) {
                    if (total <= 0 || ++tries >= 6) throw e
                    listener.check()
                    listener.status("Reconnecting", done.toFloat() / total)
                    Thread.sleep(1000L * tries)
                    c.disconnect()
                    val again = try { open(url, referer, "bytes=$done-") } catch (io: IOException) {
                        if (io is HttpStatusException) throw io
                        continue
                    }
                    c = again
                    val sameFile = tag == null || again.getHeaderField("ETag") == tag
                    val resumed = again.responseCode == 206 && sameFile &&
                        again.getHeaderField("Content-Range").orEmpty().startsWith("bytes $done-")
                    if (!resumed) {
                        if (again.responseCode == 206) throw e
                        done = 0
                        file.setLength(0)
                    }
                    file.seek(done)
                } finally {
                    if (total <= 0 || done >= total) c.disconnect()
                }
            }
        }
    }

    companion object {
        /** For public data services, which turn away apps posing as browsers. */
        const val API_AGENT = "Grabber/1.0"
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"
    }
}
