package com.linksaver.grabber

import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Reads and downloads HLS (.m3u8) streams. Encrypted and live streams are refused. */
class Hls(private val http: Http, private val listener: Listener) {
    data class Variant(val url: String, val bandwidth: Long, val size: Int, val codecs: String, val audioUrl: String?)
    data class Piece(val url: String, val offset: Long = 0, val length: Long = -1)

    /** Returns one file, or two when the sound is a separate stream. */
    fun download(url: String, referer: String?, dir: File, want: Want): List<File> {
        val text = http.text(url, referer)
        val variants = variants(text, url)
        val streams = if (variants.isEmpty()) listOf(url to text) else {
            val v = choose(variants, want)
            val urls = if (want == Want.AUDIO && v.audioUrl != null) listOf(v.audioUrl) else listOfNotNull(v.url, v.audioUrl)
            urls.distinct().map { it to http.text(it, referer) }
        }
        val lists = streams.map { (u, t) -> pieces(t, u) }
        val total = lists.sumOf { it.size }
        var done = 0
        return lists.mapIndexed { i, list ->
            File(dir, "stream-$i.bin").also { f ->
                save(list, f, referer) {
                    done++
                    listener.status("Downloading ${done * 100 / total}%", done.toFloat() / total)
                }
            }
        }
    }

    private fun save(list: List<Piece>, out: File, referer: String?, onPiece: () -> Unit) {
        val pool = Executors.newFixedThreadPool(THREADS)
        try {
            out.outputStream().use { o ->
                val waiting = ArrayDeque<Future<ByteArray>>()
                val todo = list.iterator()
                while (todo.hasNext() || waiting.isNotEmpty()) {
                    while (todo.hasNext() && waiting.size < THREADS) {
                        val p = todo.next()
                        waiting += pool.submit(Callable { http.bytes(p.url, referer, p.offset, p.length) })
                    }
                    listener.check()
                    o.write(try { waiting.removeFirst().get() } catch (e: ExecutionException) { throw e.cause ?: e })
                    onPiece()
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    companion object {
        private const val THREADS = 4
        private val attr = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""")
        private fun attrs(line: String) =
            attr.findAll(line.substringAfter(':')).associate { it.groupValues[1] to it.groupValues[2].trim('"') }

        private fun lines(text: String): List<String> {
            val l = text.removePrefix("\uFEFF").lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (l.firstOrNull()?.startsWith("#EXTM3U") != true) throw NoMediaException("Not a valid stream")
            return l
        }

        private fun link(raw: String, base: String) =
            WebPage.resolve(raw, base) ?: throw NoMediaException("Broken stream address")

        /** The qualities on offer; empty when this is already a single stream. */
        fun variants(text: String, url: String): List<Variant> {
            val l = lines(text)
            val sound = l.filter { it.startsWith("#EXT-X-MEDIA:") }.map(::attrs).filter { it["TYPE"] == "AUDIO" }
            return l.indices.filter { l[it].startsWith("#EXT-X-STREAM-INF:") }.mapNotNull { i ->
                val a = attrs(l[i])
                val uri = l.drop(i + 1).firstOrNull { !it.startsWith("#") } ?: return@mapNotNull null
                val group = sound.filter { it["GROUP-ID"] == a["AUDIO"] && a["AUDIO"] != null }
                val track = group.firstOrNull { it["DEFAULT"] == "YES" } ?: group.firstOrNull()
                // Shorter side, so upright phone videos count as 1080p too.
                val size = a["RESOLUTION"]?.split('x')?.mapNotNull { it.toIntOrNull() }?.minOrNull() ?: 0
                Variant(link(uri, url), a["BANDWIDTH"]?.toLongOrNull() ?: 0, size, a["CODECS"].orEmpty(), track?.get("URI")?.let { link(it, url) })
            }
        }

        /** Dolby sound doesn't play on many phones. */
        private fun commonSound(v: Variant) = "ac-3" !in v.codecs && "ec-3" !in v.codecs

        fun choose(all: List<Variant>, want: Want): Variant {
            if (want == Want.AUDIO) return all.filter(::commonSound).ifEmpty { all }.minBy { it.bandwidth }
            val video = all.filter { it.size > 0 || "avc" in it.codecs || "hvc" in it.codecs }.ifEmpty { all }
            val h264 = video.filter { it.codecs.isEmpty() || "avc" in it.codecs }.ifEmpty { video }
            val playable = h264.filter(::commonSound).ifEmpty { h264 }
            val fits = playable.filter { it.size <= 1080 }.ifEmpty { listOf(playable.minBy { it.size }) }
            return fits.maxWith(compareBy({ it.size }, { it.bandwidth }))
        }

        fun pieces(text: String, url: String): List<Piece> {
            val l = lines(text)
            if (l.any { it.startsWith("#EXT-X-KEY:") && attrs(it)["METHOD"] != "NONE" }) throw NoMediaException("This stream is encrypted")
            if (l.none { it == "#EXT-X-ENDLIST" }) throw NoMediaException("Live streams can't be saved")
            // Joined clips restart their clocks, which a plain repack can't fix.
            if (l.any { it == "#EXT-X-DISCONTINUITY" }) throw NoMediaException("This stream is made of joined clips")
            if (l.count { it.startsWith("#EXT-X-MAP:") } > 1) throw NoMediaException("This stream is made of joined clips")

            val out = ArrayList<Piece>()
            var range: String? = null
            var last = ""
            var end = 0L
            fun piece(uri: String, r: String?): Piece {
                val full = link(uri, url)
                if (r == null) return Piece(full)
                val length = r.substringBefore('@').toLongOrNull() ?: throw NoMediaException("Broken stream")
                val offset = r.substringAfter('@', "").toLongOrNull() ?: if (full == last) end else 0
                last = full
                end = offset + length
                return Piece(full, offset, length)
            }
            for (line in l) when {
                line.startsWith("#EXT-X-MAP:") -> attrs(line).let { a -> out += piece(a["URI"] ?: throw NoMediaException("Broken stream"), a["BYTERANGE"]) }
                line.startsWith("#EXT-X-BYTERANGE:") -> range = line.substringAfter(':')
                !line.startsWith("#") -> { out += piece(line, range); range = null }
            }
            if (out.isEmpty()) throw NoMediaException("This stream is empty")
            return out
        }
    }
}
