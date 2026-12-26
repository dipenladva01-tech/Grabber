package com.linksaver.grabber

import java.net.URLDecoder

/** File types and file names. */
object Types {
    private val extensions = mapOf(
        "video/mp4" to "mp4", "video/webm" to "webm", "video/quicktime" to "mov", "video/x-matroska" to "mkv",
        "video/3gpp" to "3gp", "video/mp2t" to "ts", "audio/mpeg" to "mp3", "audio/mp3" to "mp3", "audio/mp4" to "m4a",
        "audio/x-m4a" to "m4a", "audio/aac" to "aac", "audio/ogg" to "ogg", "audio/opus" to "opus", "audio/wav" to "wav",
        "audio/x-wav" to "wav", "audio/flac" to "flac", "audio/x-flac" to "flac", "image/jpeg" to "jpg", "image/png" to "png",
        "image/gif" to "gif", "image/webp" to "webp", "image/avif" to "avif", "image/heic" to "heic", "image/svg+xml" to "svg",
        "image/bmp" to "bmp", "application/pdf" to "pdf", "application/zip" to "zip", "application/epub+zip" to "epub",
        "application/vnd.android.package-archive" to "apk",
    )
    private val kinds = mapOf(
        Kind.VIDEO to setOf("mp4", "m4v", "webm", "mov", "mkv", "3gp", "ts", "avi", "ogv"),
        Kind.AUDIO to setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac"),
        Kind.IMAGE to setOf("jpg", "jpeg", "png", "gif", "webp", "avif", "heic", "svg", "bmp"),
    )

    fun mime(contentType: String?) = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()

    fun extension(contentType: String?) = extensions[mime(contentType)]

    fun kindOf(contentType: String?, name: String): Kind {
        when (mime(contentType).substringBefore('/')) {
            "video" -> return Kind.VIDEO
            "audio" -> return Kind.AUDIO
            "image" -> return Kind.IMAGE
        }
        val ext = name.substringAfterLast('.', "").lowercase()
        return kinds.entries.firstOrNull { ext in it.value }?.key ?: Kind.OTHER
    }

    fun isHls(contentType: String?, url: String) =
        "mpegurl" in mime(contentType) || url.substringBefore('#').substringBefore('?').endsWith(".m3u8", ignoreCase = true)

    /** True when the response is a file to save as is, rather than a page or a stream playlist. */
    fun isFile(contentType: String?): Boolean {
        val t = mime(contentType)
        if (t.isEmpty() || listOf("mpegurl", "dash+xml", "vnd.ms-sstr").any { it in t }) return false
        return !t.startsWith("text/") && t !in setOf("application/xhtml+xml", "application/xml", "application/json")
    }

    fun fileName(disposition: String?, url: String, contentType: String?): String {
        val star = disposition?.let { Regex("""filename\*\s*=\s*[^']*'[^']*'([^;]+)""", RegexOption.IGNORE_CASE).find(it) }
            ?.groupValues?.get(1)?.let(::decode)
        val plain = disposition?.let { Regex("""filename\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE).find(it) }
            ?.groupValues?.get(1)
        val path = url.substringBefore('#').substringBefore('?').substringAfter("://").substringAfter('/', "")
        return withExtension(clean(star ?: plain ?: decode(path.substringAfterLast('/'))), extension(contentType))
    }

    fun withExtension(name: String, ext: String?): String {
        val n = name.ifEmpty { "download" }
        return if (ext == null || Regex("""\.[A-Za-z0-9]{1,5}$""").containsMatchIn(n)) n else "$n.$ext"
    }

    private fun decode(s: String) = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    /** Makes text safe to use as a file name; it can never point to another folder. */
    fun clean(s: String): String {
        val n = s.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").replace(Regex("""\s+"""), " ").trim().trimStart('.')
        if (n.length <= 100) return n
        val ext = n.substringAfterLast('.', "").takeIf { it.length in 1..5 && ' ' !in it }
        return if (ext == null) n.take(100).trim() else n.take(94).trim() + "." + ext
    }
}
