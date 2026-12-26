package com.linksaver.grabber

import java.io.File
import java.io.IOException
import java.net.URI
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Site support written as data, so it can be updated without a new app.
 *
 * The rules file is one line of signature followed by JSON. Only files signed with the project's
 * private key are used, and only if newer than the current ones. See README for the JSON fields.
 */
class Rules(
    private val cache: File,
    private val url: String = URL,
    private val publicKey: String = PUBLIC_KEY,
    private val bundled: String? = Rules::class.java.getResource("/com/linksaver/grabber/rules.signed")?.readText(),
) {
    class Set(val version: Int, val sites: List<Site>)

    @Volatile private var current: Set? = null

    /** The newest rules available without going online. */
    @Synchronized
    fun load(): Set = current ?: listOfNotNull(runCatching { cache.readText() }.getOrNull(), bundled)
        .mapNotNull { runCatching { parse(it) }.getOrNull() }
        .maxByOrNull { it.version }.let { it ?: Set(0, emptyList()) }.also { current = it }

    /** Fetches newer rules. Returns true if they changed; throws if the check failed. */
    @Synchronized
    fun update(http: Http): Boolean {
        val c = http.open(url, timeoutMs = 8_000)
        val text = try { http.readText(c.inputStream, 1_000_000) } finally { c.disconnect() }
        val fresh = try { parse(text) } catch (e: Exception) { throw IOException("Rejected the downloaded rules: ${e.message}", e) }
        if (fresh.version <= load().version) return false
        val temp = File(cache.path + ".new")
        temp.writeText(text)
        if (!temp.renameTo(cache)) throw IOException("Couldn't save the new rules")
        current = fresh
        return true
    }

    private fun parse(signed: String): Set {
        val body = signed.substringAfter('\n', "")
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKey)))
        val good = Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(body.toByteArray())
            verify(Base64.getDecoder().decode(signed.substringBefore('\n').trim()))
        }
        require(good) { "bad signature" }
        val root = requireNotNull(Json.parse(body).obj())
        require(root["format"] == 1.0) { "these rules need a newer app" }
        return Set((root["version"] as Double).toInt(), root["sites"].list().orEmpty().map { RuleSite(requireNotNull(it.obj())) })
    }

    companion object {
        const val URL = "https://raw.githubusercontent.com/dipenladva01-tech/Grabber/main/rules/rules.signed"
        const val PUBLIC_KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE9sfbUpXDN8BqMmpWgcxfX/8ugE7hlGPC1y6a0OuSnImmmCHH7793cLBeITN1A33RYjPIOr4tP7SlfY9xaFaJKw=="
    }
}

/** One site described by a rule. */
internal class RuleSite(rule: Map<String, Any?>) : Site {
    private class Find(val json: List<String>?, val regex: Regex?, val kind: Kind?)

    private val hosts = rule["hosts"].list().orEmpty().map { (it as String).lowercase() }
    private val path = Regex(rule["path"] as String)
    private val request = (rule["request"] as String).also { require(it.startsWith("https://")) }
    private val finds = rule["find"].list().orEmpty().map { f ->
        val o = requireNotNull(f.obj())
        Find((o["json"] as? String)?.split('.'), (o["regex"] as? String)?.let(::Regex), (o["kind"] as? String)?.let { Kind.valueOf(it.uppercase()) })
    }

    override fun matches(url: URI) = url.host?.lowercase()?.removePrefix("www.") in hosts && path.containsMatchIn(url.rawPath.orEmpty())

    override fun extract(url: URI, want: Want, http: Http): List<Media> {
        val groups = path.find(url.rawPath)!!.groupValues
        // Text from the link must not be able to add its own query parameters.
        val address = Regex("""\{(\d)\}""").replace(request) { m ->
            groups.getOrElse(m.groupValues[1].toInt()) { "" }.replace("&", "%26").replace("=", "%3D").replace("+", "%2B")
        }
        val text = http.text(address, agent = Http.API_AGENT)
        val json by lazy { Json.parse(text) }
        val all = finds.flatMap { f ->
            val links = if (f.json != null) follow(json, f.json) else f.regex!!.findAll(text).map { it.groupValues.last() }.toList()
            links.mapNotNull { WebPage.resolve(it.replace("\\/", "/"), address) }.map { Media(it, f.kind ?: Types.kindOf(null, it.substringBefore('?'))) }
        }.distinctBy { it.url }
        return when (want) {
            Want.AUTO -> all
            Want.VIDEO -> all.filter { it.kind == Kind.VIDEO }
            Want.IMAGE -> all.filter { it.kind == Kind.IMAGE }
            Want.AUDIO -> all.filter { it.kind == Kind.AUDIO }.ifEmpty { all.filter { it.kind == Kind.VIDEO } }
        }.take(20)
    }

    private fun follow(v: Any?, path: List<String>): List<String> {
        if (path.isEmpty()) return listOfNotNull(v as? String)
        val rest = path.drop(1)
        val next = if (path[0] == "*") v.list() ?: v.obj()?.values.orEmpty()
            else listOf(v.obj()?.get(path[0]) ?: path[0].toIntOrNull()?.let { v.list()?.getOrNull(it) })
        return next.flatMap { follow(it, rest) }
    }
}
