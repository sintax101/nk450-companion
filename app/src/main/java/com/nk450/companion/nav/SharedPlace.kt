// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.nav

import com.nk450.companion.map.LatLon
import com.nk450.companion.map.TileStore
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLDecoder

/**
 * A place another app shared as text or a link. Only the shared text and the link's own address are
 * read. Web pages behind a link are never opened or copied.
 */
data class SharedPlace(val name: String, val address: String, val at: LatLon?, val link: String?) {

    /** What to look up in OpenStreetMap when the link holds no position, best guess first. */
    fun searches(): List<String> {
        val parts = address.split(',').map { it.replace(CODES, "").trim() }.filter { it.isNotEmpty() && !it.equals("Philippines", true) && it != name }
        val town = parts.takeLast(2).joinToString(", ")
        return listOf(listOf(name, town).filter { it.isNotEmpty() }.joinToString(", "), name, parts.joinToString(", "))
            .map { it.trim() }.filter { it.length > 2 }.distinct()
    }

    companion object {
        private const val N = """([-+]?\d{1,3}\.\d+)"""
        private val PAIR = Regex("""^\s*$N\s*,\s*$N""")
        private val PIN = Regex("""!3d$N!4d$N""")
        private val LINK = Regex("""https?://\S+""")
        /** Postcodes and plus codes only confuse the search. */
        private val CODES = Regex("""\b[23456789CFGHJMPQRVWX]{4,8}\+[23456789CFGHJMPQRVWX]{2,3}\b|\b\d{4}\b""")

        fun parse(text: String): SharedPlace? {
            val t = text.trim()
            if (t.startsWith("geo:", true)) return geo(t)
            PAIR.find(t)?.let { m -> position(m)?.let { return SharedPlace("Shared location", "", it, null) } }
            val link = LINK.find(t)?.value
            val lines = t.replace(LINK, "").lines().map { it.trim() }.filter { it.isNotEmpty() }
            val fromLink = link?.let(::readLink)
            // A single line such as "Name, street, town" holds the address too.
            val first = lines.firstOrNull().orEmpty()
            val oneLine = lines.size == 1 && ',' in first
            val name = (if (oneLine) first.substringBefore(',').trim() else first).ifEmpty { fromLink?.name.orEmpty() }
            if (name.isEmpty() && fromLink?.at == null && link == null) return null
            val own = if (oneLine) first.substringAfter(',').trim() else lines.drop(1).joinToString(", ")
            val address = own.ifEmpty { fromLink?.address.orEmpty() }
            return SharedPlace(name, address, fromLink?.at, link)
        }

        /** Name, address and position written in a map link itself. */
        fun readLink(link: String): SharedPlace {
            val path = link.substringBefore('?').substringBefore('#')
            val query = link.substringAfter('?', "").substringBefore('#').split('&').filter { '=' in it }
                .associate { it.substringBefore('=') to decode(it.substringAfter('=')) }
            query["continue"]?.let { if (it.startsWith("http")) return readLink(it) }
            var at = PIN.findAll(link).lastOrNull()?.let(::position)
            var words = ""
            for (key in listOf("q", "query", "destination", "daddr", "ll")) {
                val v = query[key] ?: continue
                val p = PAIR.find(v.removePrefix("loc:"))?.let(::position)
                if (p != null) at = at ?: p else if (words.isEmpty()) words = v
            }
            if ("/maps/search/" in path) decode(path.substringAfter("/maps/search/").substringBefore('/')).let { v ->
                val p = PAIR.find(v)?.let(::position)
                if (p != null) at = at ?: p else if (words.isEmpty()) words = v
            }
            if ("/maps/place/" in path) decode(path.substringAfter("/maps/place/").substringBefore('/')).let { v ->
                val p = PAIR.find(v)?.let(::position)
                if (p != null) at = at ?: p else if (words.isEmpty()) words = v
            }
            return SharedPlace(words.substringBefore(',').trim(), words.substringAfter(',', "").trim(), at, link)
        }

        /** Follows a short link by its redirect addresses only, and only within Google Maps. */
        fun follow(place: SharedPlace, open: (URL) -> URLConnection): SharedPlace {
            var link = place.link ?: return place
            var found = place
            for (step in 1..5) {
                if (found.at != null || !allowed(link)) break
                val c = open(URL(link)) as HttpURLConnection
                val target = try {
                    c.instanceFollowRedirects = false; c.connectTimeout = 10_000; c.readTimeout = 10_000
                    c.setRequestProperty("User-Agent", TileStore.USER_AGENT)
                    if (c.responseCode in 300..399) c.getHeaderField("Location") else null
                } finally { c.disconnect() } ?: break
                link = URL(URL(link), target).toString()
                val read = readLink(link)
                found = SharedPlace(place.name.ifEmpty { read.name.ifEmpty { found.name } },
                    place.address.ifEmpty { read.address.ifEmpty { found.address } }, read.at, link)
                if (read.name.isNotEmpty() || read.at != null) break
            }
            return found
        }

        fun allowed(link: String): Boolean {
            val u = try { URL(link) } catch (_: java.net.MalformedURLException) { return false }
            val h = u.host.lowercase()
            return u.protocol == "https" && (h == "maps.app.goo.gl" || h == "goo.gl" || h == "g.co" ||
                Regex("""(www\.|maps\.|consent\.)?google\.(com|com\.ph|ph)""").matches(h))
        }

        private fun geo(t: String): SharedPlace? {
            val q = t.substringAfter("?q=", "").substringBefore('&').let(::decode)
            val at = PAIR.find(q)?.let(::position) ?: PAIR.find(t.substring(4))?.let(::position)?.takeIf { it.lat != 0.0 || it.lon != 0.0 }
            val label = if ('(' in q) q.substringAfter('(').substringBeforeLast(')') else q.takeIf { PAIR.find(it) == null }.orEmpty()
            if (at == null && label.isEmpty()) return null
            return SharedPlace(label.substringBefore(',').trim().ifEmpty { "Shared location" }, label.substringAfter(',', "").trim(), at, null)
        }

        private fun position(m: MatchResult): LatLon? {
            val lat = m.groupValues[1].toDouble(); val lon = m.groupValues[2].toDouble()
            return if (lat in -85.0..85.0 && lon in -180.0..180.0) LatLon(lat, lon) else null
        }
        private fun decode(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (_: IllegalArgumentException) { s }
    }
}
