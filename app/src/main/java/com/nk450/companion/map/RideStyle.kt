// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.map

import org.mapsforge.map.rendertheme.XmlRenderTheme
import org.mapsforge.map.rendertheme.XmlRenderThemeMenuCallback
import org.mapsforge.map.rendertheme.XmlThemeResourceProvider
import java.io.InputStream

/**
 * The riding map: strong roads, water, parks and faint buildings, nothing else. Names are drawn
 * later by [LabelLayer], so they stay upright when the map turns.
 */
class RideStyle(private val night: Boolean) : XmlRenderTheme {
    private class Road(val kinds: String, val width: Double, val day: Pair<String, String>, val dark: Pair<String, String>, val from: Int)

    fun xml(): String = buildString {
        val land = if (night) "#1B232C" else "#F3F1EC"
        fun pick(day: String, dark: String) = if (night) dark else day
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<rendertheme xmlns=\"http://mapsforge.org/renderTheme\" version=\"5\" map-background=\"$land\" map-background-outside=\"$land\">\n")
        fun area(k: String, v: String, color: String, from: Int = 0) = append("<rule e=\"way\" k=\"$k\" v=\"$v\" zoom-min=\"$from\"><area fill=\"$color\"/></rule>\n")
        val water = pick("#A9D3F0", "#10304A"); val green = pick("#CFE8C0", "#1D3128")
        area("natural", "issea|sea", water)
        append("<rule e=\"way\" k=\"natural\" v=\"nosea|land\"><area fill=\"$land\" stroke=\"$land\" stroke-width=\"1.0\"/></rule>\n")
        area("natural|landuse", "forest|wood", green); area("leisure|landuse", "park|garden|golf_course|cemetery|recreation_ground|pitch", green, 14)
        area("natural|landuse|waterway", "water|reservoir|basin|riverbank", water)
        append("<rule e=\"way\" k=\"waterway\" v=\"river|canal\"><line stroke=\"$water\" stroke-width=\"1.0\"/></rule>\n")
        append("<rule e=\"way\" k=\"waterway\" v=\"stream\" zoom-min=\"15\"><line stroke=\"$water\" stroke-width=\"0.4\"/></rule>\n")
        area("building", "*", pick("#E3DFD7", "#25303B"), 16)
        append("<rule e=\"way\" k=\"aeroway\" v=\"runway\"><line stroke=\"${pick("#D0CCD8", "#39424E")}\" stroke-width=\"4\"/></rule>\n")
        append("<rule e=\"way\" k=\"railway\" v=\"rail|light_rail\" zoom-min=\"13\"><line stroke=\"${pick("#9A9AA2", "#4C5662")}\" stroke-width=\"0.25\"/></rule>\n")
        // All edges first, then all fills, so crossings look joined.
        for (r in ROADS) append("<rule e=\"way\" k=\"highway\" v=\"${r.kinds}\" zoom-min=\"${r.from}\"><line stroke=\"${(if (night) r.dark else r.day).second}\" stroke-width=\"${r.width + 0.22}\" stroke-linecap=\"butt\"/></rule>\n")
        for (r in ROADS) append("<rule e=\"way\" k=\"highway\" v=\"${r.kinds}\" zoom-min=\"${r.from}\"><line stroke=\"${(if (night) r.dark else r.day).first}\" stroke-width=\"${r.width}\"/></rule>\n")
        append("</rendertheme>\n")
    }

    override fun getRenderThemeAsStream(): InputStream = xml().byteInputStream()
    override fun getRelativePathPrefix() = ""
    override fun getMenuCallback(): XmlRenderThemeMenuCallback? = null
    override fun setMenuCallback(menuCallback: XmlRenderThemeMenuCallback?) = Unit
    override fun getResourceProvider(): XmlThemeResourceProvider? = null
    override fun setResourceProvider(resourceProvider: XmlThemeResourceProvider?) = Unit
    override fun equals(other: Any?) = other is RideStyle && other.night == night
    override fun hashCode() = if (night) 1 else 0

    private companion object {
        val ROADS = listOf(
            Road("track", 0.25, "#E9E2D0" to "#CFC8B8", "#38424C" to "#12181E", 15),
            Road("service", 0.35, "#FFFFFF" to "#CBC7BE", "#3B4651" to "#12181E", 15),
            Road("unclassified|residential|road|living_street|pedestrian", 0.62, "#FFFFFF" to "#C4C0B6", "#4A5763" to "#12181E", 13),
            Road("tertiary|tertiary_link", 0.85, "#FFFFFF" to "#AFA99C", "#61707E" to "#12181E", 11),
            Road("motorway_link|trunk_link|primary_link|secondary_link", 0.75, "#FFE08A" to "#C2A049", "#7B6B3A" to "#12181E", 12),
            Road("secondary", 1.0, "#FFEDA8" to "#CDAE55", "#7A7146" to "#12181E", 9),
            Road("primary", 1.15, "#FFD76B" to "#BF9230", "#957C35" to "#12181E", 8),
            Road("trunk", 1.25, "#FFBC57" to "#B9781C", "#A8762D" to "#12181E", 7),
            Road("motorway", 1.35, "#FF9A40" to "#AD5C15", "#B96E27" to "#12181E", 7),
        )
    }
}
