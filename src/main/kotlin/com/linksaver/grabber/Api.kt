package com.linksaver.grabber

import java.io.File
import java.net.URI

enum class Want { AUTO, VIDEO, AUDIO, IMAGE }
enum class Kind { VIDEO, AUDIO, IMAGE, OTHER }

/** Something downloadable that an extractor found. */
data class Media(val url: String, val kind: Kind, val title: String? = null)

/**
 * A finished download. With [needsMuxing] the [parts] are stream data (picture, and sometimes sound
 * separately) that the app must repack into a normal media file called [name].
 */
data class Grabbed(val name: String, val kind: Kind, val parts: List<File>, val needsMuxing: Boolean)

/** Receives progress; [check] should throw to stop the download. */
interface Listener {
    fun status(note: String, progress: Float?)
    fun check()
}

/** This library can't handle the link; another downloader might. */
open class NoMediaException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A web page that has been fetched. [url] is the address after redirects. */
class Page(val url: String, val html: String)

/**
 * Support for one site. To add a site, implement this and list it in [Grabber.sites].
 */
interface Site {
    fun matches(url: URI): Boolean
    /** Finds media, best choice first; every returned entry is downloaded. */
    fun extract(url: URI, want: Want, http: Http): List<Media>
}
