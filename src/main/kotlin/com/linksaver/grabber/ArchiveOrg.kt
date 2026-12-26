package com.linksaver.grabber

import java.net.URI
import java.net.URLEncoder

/** Internet Archive items, through its public metadata service. Also the example for adding a site. */
object ArchiveOrg : Site {
    private val path = Regex("""^/(?:details|embed)/([\w.-]+)""")

    override fun matches(url: URI) =
        url.host?.lowercase()?.removePrefix("www.") == "archive.org" && path.containsMatchIn(url.path.orEmpty())

    override fun extract(url: URI, want: Want, http: Http): List<Media> {
        val id = path.find(url.path)!!.groupValues[1]
        return choose(id, Json.parse(http.text("https://archive.org/metadata/$id", agent = Http.API_AGENT)), want)
    }

    fun choose(id: String, json: Any?, want: Want): List<Media> {
        data class F(val name: String, val group: String, val size: Double, val height: Int)
        val files = json.obj()?.get("files").list().orEmpty().mapNotNull { it.obj() }.filter { it["private"] != "true" }.mapNotNull { f ->
            val name = f["name"] as? String ?: return@mapNotNull null
            // Copies made from an upload name it as their "original".
            F(name, (f["original"] as? String ?: name).substringBeforeLast('.'), (f["size"] as? String)?.toDoubleOrNull() ?: 0.0, (f["height"] as? String)?.toIntOrNull() ?: 0)
        }
        fun pick(kind: Kind, vararg ext: String) = files
            .filter { f -> ext.any { f.name.endsWith(".$it", true) } && !f.name.startsWith("__ia") && "_thumb" !in f.name && ".thumbs/" !in f.name }
            .groupBy { it.group }.values.take(20)
            .map { same -> same.filter { it.height <= 1080 }.ifEmpty { same }.maxBy { it.size } }
            .map { f -> Media("https://archive.org/download/$id/" + f.name.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }, kind) }

        val video = pick(Kind.VIDEO, "mp4")
        val audio = pick(Kind.AUDIO, "mp3")
        val image = pick(Kind.IMAGE, "jpg", "jpeg", "png")
        return when (want) {
            Want.AUTO -> video.ifEmpty { audio }.ifEmpty { image }
            Want.VIDEO -> video
            Want.AUDIO -> audio.ifEmpty { video }
            Want.IMAGE -> image
        }
    }
}
