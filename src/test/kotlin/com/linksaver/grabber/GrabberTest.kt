package com.linksaver.grabber

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

open class Quiet : Listener {
    override fun status(note: String, progress: Float?) {}
    override fun check() {}
}

class GrabberTest {
    private lateinit var server: HttpServer
    private lateinit var dir: File
    private val base get() = "http://127.0.0.1:${server.address.port}"
    private val video = ByteArray(300_000) { (it * 7).toByte() }

    @Before fun start() {
        dir = Files.createTempDirectory("grab").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.start()
    }
    @After fun stop() { server.stop(0); dir.deleteRecursively() }

    private fun on(path: String, h: (HttpExchange) -> Unit) = server.createContext(path) { it.use(h) }
    private fun HttpExchange.use(h: (HttpExchange) -> Unit) = try { h(this) } finally { close() }
    private fun HttpExchange.reply(type: String, body: ByteArray, code: Int = 200) {
        responseHeaders.add("Content-Type", type); sendResponseHeaders(code, body.size.toLong()); responseBody.write(body)
    }
    private fun page(path: String, html: String) = on(path) { it.reply("text/html; charset=utf-8", html.toByteArray()) }
    private fun file(path: String, type: String, body: ByteArray = video) = on(path) { it.reply(type, body) }
    private fun grab(path: String, want: Want = Want.AUTO) = Grabber(Quiet()).grab(base + path, want, dir)
    private fun fails(path: String, want: Want = Want.AUTO) = assertThrows(NoMediaException::class.java) { grab(path, want) }

    @Test fun savesDirectFileThroughRedirect() {
        file("/cat.mp4", "video/mp4")
        on("/go") { it.responseHeaders.add("Location", "/cat.mp4"); it.sendResponseHeaders(302, -1) }
        val g = grab("/go").single()
        assertEquals("cat.mp4", g.name); assertEquals(Kind.VIDEO, g.kind)
        assertArrayEquals(video, g.parts.single().readBytes())
    }

    @Test fun resumesAfterDroppedConnection() {
        val ranges = ArrayList<String?>()
        on("/drop.mp4") { x ->
            val r = x.requestHeaders.getFirst("Range"); ranges += r
            x.responseHeaders.add("Content-Type", "video/mp4")
            if (r == null) { x.sendResponseHeaders(200, video.size.toLong()); x.responseBody.write(video, 0, 200_000); x.responseBody.flush() }
            else {
                val from = r.removePrefix("bytes=").removeSuffix("-").toInt()
                x.responseHeaders.add("Content-Range", "bytes $from-${video.size - 1}/${video.size}")
                x.sendResponseHeaders(206, (video.size - from).toLong()); x.responseBody.write(video, from, video.size - from)
            }
        }
        assertArrayEquals(video, grab("/drop.mp4").single().parts.single().readBytes())
        assertEquals(2, ranges.size); assertNotNull(ranges[1])
    }

    @Test fun findsVideoInPageAndSkipsEmbeddedPlayer() {
        file("/v.mp4", "video/mp4"); page("/embed", "player")
        page("/post", """<title>A &amp; B</title><meta property="og:video" content="/embed"><video controls><source src=v.webm type=video/webm><source src="v.mp4" type="video/mp4"></video>""")
        assertEquals("A & B.mp4", grab("/post").single().name)
    }

    @Test fun findsVideoInStructuredData() {
        file("/ld.mp4", "video/mp4")
        page("/ld", """<script type="application/ld+json">{"@graph":[{"@type":["VideoObject"],"name":"x","contentUrl":"$base/ld.mp4"}]}</script>""")
        assertArrayEquals(video, grab("/ld").single().parts.single().readBytes())
    }

    @Test fun scriptLinksAreOnlyASecondTry() {
        file("/s.mp4", "video/mp4")
        page("/js", """<script>var a={"u":"${base.replace("/", "\\/")}\/s.mp4?a=1\u0026b=2"}</script>""")
        val g = Grabber(Quiet())
        assertThrows(NoMediaException::class.java) { g.grab("$base/js", Want.AUTO, dir) }
        assertNotNull(g.grabBuried(Want.AUTO, dir))
    }

    @Test fun savesPagePicture() {
        file("/p.jpg", "image/jpeg"); page("/photo", "<title>Pic</title><meta name='twitter:image' content='/p.jpg'>")
        assertEquals("Pic.jpg", grab("/photo", Want.IMAGE).single().name)
        fails("/photo")
    }

    @Test fun downloadsBestStreamInOrder() {
        file("/h/m.m3u8", "application/vnd.apple.mpegurl", """#EXTM3U
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",DEFAULT=YES,URI="snd.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=100,RESOLUTION=640x360,CODECS="avc1.4d,mp4a.40.2",AUDIO="a"
low.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=900,RESOLUTION=1920x1080,CODECS="avc1.4d,mp4a.40.2",AUDIO="a"
hi.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=9000,RESOLUTION=3840x2160,CODECS="avc1.4d,mp4a.40.2",AUDIO="a"
uhd.m3u8""".toByteArray())
        val n = 9
        file("/h/hi.m3u8", "application/x-mpegurl", ("#EXTM3U\n" + (0 until n).joinToString("") { "#EXTINF:4,\ns$it.ts\n" } + "#EXT-X-ENDLIST").toByteArray())
        for (i in 0 until n) on("/h/s$i.ts") { Thread.sleep(((n - i) * 10).toLong()); it.reply("video/mp2t", "[$i]".toByteArray()) }
        file("/h/snd.m3u8", "application/x-mpegurl", "#EXTM3U\n#EXT-X-MAP:URI=\"a.mp4\",BYTERANGE=\"3@0\"\n#EXTINF:4,\n#EXT-X-BYTERANGE:4@3\na.mp4\n#EXTINF:4,\n#EXT-X-BYTERANGE:3\na.mp4\n#EXT-X-ENDLIST".toByteArray())
        file("/h/a.mp4", "audio/mp4", "0123456789".toByteArray())
        val g = grab("/h/m.m3u8").single()
        assertTrue(g.needsMuxing)
        assertEquals(listOf("[0][1][2][3][4][5][6][7][8]", "0123456789"), g.parts.map { it.readText() })
        assertEquals("0123456789", grab("/h/m.m3u8", Want.AUDIO).single().parts.single().readText())
    }

    @Test fun refusesEncryptedLiveAndBrokenStreams() {
        file("/enc.m3u8", "application/x-mpegurl", "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST".toByteArray())
        file("/live.m3u8", "application/x-mpegurl", "#EXTM3U\n#EXTINF:4,\na.ts".toByteArray())
        file("/bad.m3u8", "application/x-mpegurl", "hello".toByteArray())
        assertTrue(fails("/enc.m3u8").message!!.contains("encrypted")); assertTrue(fails("/live.m3u8").message!!.contains("Live")); fails("/bad.m3u8")
    }

    @Test fun missingPagesAreReported() { fails("/nothing"); assertThrows(NoMediaException::class.java) { Grabber(Quiet()).grab("https://bad host/x", Want.AUTO, dir) } }

    @Test fun cancelStopsADownload() {
        file("/big.mp4", "video/mp4")
        val stop = object : Quiet() { override fun check() = throw InterruptedException("stop") }
        assertThrows(InterruptedException::class.java) { Grabber(stop).grab("$base/big.mp4", Want.AUTO, dir) }
    }

    @Test fun readsJson() {
        assertEquals(mapOf("a" to listOf(1.0, -2.5, true, null), "b" to "é\n\"/"), Json.parse("""{"a":[1,-2.5,true,null],"b":"\u00e9\n\"\/"}"""))
        for (bad in listOf("", "{", "[1,]", "{\"a\" 1}", "1 2")) assertThrows(bad, IllegalArgumentException::class.java) { Json.parse(bad) }
    }

    @Test fun namesFilesSafely() {
        assertEquals("my cat.jpg", Types.fileName(null, "https://a.com/p/my%20cat.jpg?w=1", "image/jpeg"))
        assertEquals("photo.webp", Types.fileName(null, "https://a.com/photo", "image/webp"))
        assertEquals("é.mp3", Types.fileName("attachment; filename=\"e.mp3\"; filename*=UTF-8''%C3%A9.mp3", "https://a.com/x", null))
        assertFalse(Types.fileName("filename*=UTF-8''..%2F..%2Fevil.sh", "https://a.com/x", null).contains('/'))
        assertEquals("download", Types.fileName("filename=\"..\"", "https://a.com/x", null))
    }

    @Test fun choosesArchiveFiles() {
        val j = Json.parse("""{"files":[{"name":"a.avi","size":"99"},{"name":"a.mp4","original":"a.avi","size":"50"},{"name":"a_512kb.mp4","original":"a.avi","size":"10"},{"name":"b c.mp3","size":"5"}]}""")
        assertEquals(listOf("https://archive.org/download/x/a.mp4"), ArchiveOrg.choose("x", j, Want.AUTO).map { it.url })
        assertEquals(listOf("https://archive.org/download/x/b%20c.mp3"), ArchiveOrg.choose("x", j, Want.AUDIO).map { it.url })
    }

    @Test fun prefersSoundThatPhonesPlay() {
        fun v(c: String, b: Long) = Hls.Variant("u$b", b, 1080, c, null)
        val all = listOf(v("avc1.4d,ac-3", 9), v("avc1.4d,mp4a.40.2", 5), v("hvc1,mp4a.40.2", 7), v("avc1.4d,ec-3", 1))
        assertEquals("u5", Hls.choose(all, Want.VIDEO).url); assertEquals("u5", Hls.choose(all, Want.AUDIO).url)
    }

    private val keys = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    private fun signed(version: Int, format: Int = 1): String {
        val body = """{"format":$format,"version":$version,"sites":[{"hosts":["x.com"],"path":"^/p/(.+)","request":"https://x.com/api?id={1}","find":[{"json":"a.*.u"}]}]}"""
        val sig = java.security.Signature.getInstance("SHA256withECDSA").run { initSign(keys.private); update(body.toByteArray()); sign() }
        return java.util.Base64.getEncoder().encodeToString(sig) + "\n" + body
    }

    @Test fun updatesRulesOnlyWhenSignedAndNewer() {
        var served = signed(2)
        on("/rules") { it.reply("text/plain", served.toByteArray()) }
        val cache = File(dir, "rules"); val http = Http(Quiet())
        fun open() = Rules(cache, "$base/rules", java.util.Base64.getEncoder().encodeToString(keys.public.encoded), signed(1))
        val r = open()
        assertEquals(1, r.load().version); assertTrue(r.update(http)); assertEquals(2, r.load().version)
        assertEquals(2, open().load().version)
        served = signed(1); assertFalse(r.update(http))
        served = signed(3).replace("x.com", "evil.com"); assertThrows(java.io.IOException::class.java) { r.update(http) }
        served = signed(4, format = 2); assertThrows(java.io.IOException::class.java) { r.update(http) }
        assertEquals(2, open().load().version)
        cache.writeText("junk"); assertEquals(1, open().load().version)
        assertTrue(r.load().sites.single().matches(java.net.URI("https://www.x.com/p/1")))
    }

    @Test fun shippedRulesAreValid() = assertTrue(Rules(File(dir, "none")).load().version >= 1)

    /** Real downloads. Run with GRABBER_LIVE="<folder>|<want> <url>|..." */
    @Test fun live() {
        val spec = System.getenv("GRABBER_LIVE")
        org.junit.Assume.assumeTrue(!spec.isNullOrEmpty())
        val parts = spec!!.split('|')
        parts.drop(1).forEachIndexed { i, s ->
            val out = File(parts[0], "$i").apply { deleteRecursively(); mkdirs() }
            val t = System.currentTimeMillis()
            val r = runCatching { Grabber(Quiet(), Rules(File(out, "rules"))).grab(s.substringAfter(' '), Want.valueOf(s.substringBefore(' ')), out) }
            println("LIVE $s\n  -> ${r.getOrNull()?.map { g -> "${g.name} ${g.kind} mux=${g.needsMuxing} ${g.parts.map { it.length() }}" } ?: r.exceptionOrNull()} ${System.currentTimeMillis() - t}ms")
        }
    }
}
