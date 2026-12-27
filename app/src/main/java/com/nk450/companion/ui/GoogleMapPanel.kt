// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.MapView
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapColorScheme
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.Polyline
import com.google.android.gms.maps.model.PolylineOptions
import com.nk450.companion.AppLog
import com.nk450.companion.map.LatLon
import com.nk450.companion.map.Place
import com.nk450.companion.map.Pose
import com.nk450.companion.nav.Route

/**
 * Google's map with live traffic, on the phone screen only. It is never drawn for the dash: Google's
 * terms (3.2.3) do not allow its maps in vehicle systems or next to another company's map.
 * It shows the position the ride already has and never asks for GPS itself.
 */
@SuppressLint("ViewConstructor")
class GoogleMapPanel(private val a: Activity) : FrameLayout(a) {
    private val view = MapView(a)
    private var map: GoogleMap? = null
    private var follow = true
    private var me: Marker? = null
    private var goal: Marker? = null
    private var line: Polyline? = null
    private var shownRoute: Route? = null
    private var shownGoal: LatLon? = null
    private var dark: Boolean? = null
    private val center = a.bigButton("Follow me", false) { follow = true }.apply { visibility = View.GONE }

    init {
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(center, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))
        view.onCreate(null)
        view.getMapAsync { m ->
            map = m
            m.isTrafficEnabled = true
            m.uiSettings.isZoomControlsEnabled = true
            // This button would open the Google Maps app.
            m.uiSettings.isMapToolbarEnabled = false
            m.setOnCameraMoveStartedListener { why -> if (why == GoogleMap.OnCameraMoveStartedListener.REASON_GESTURE) follow = false }
            m.setOnMapLoadedCallback { AppLog.log("[GOOGLE] map shown") }
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(14.6, 121.0), 7f))
            AppLog.log("[GOOGLE] map created")
        }
    }

    /** The page scrolls, so the map has to claim finger movements that start on it. */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        return super.dispatchTouchEvent(e)
    }

    fun show(pose: Pose?, headingUp: Boolean, route: Route?, destination: Place?, night: Boolean) {
        val m = map ?: return
        center.visibility = if (follow || pose == null) View.GONE else View.VISIBLE
        if (dark != night) { dark = night; m.mapColorScheme = if (night) MapColorScheme.DARK else MapColorScheme.LIGHT }
        if (route !== shownRoute) {
            shownRoute = route; line?.remove()
            line = route?.let { r -> m.addPolyline(PolylineOptions().addAll(r.points.map { LatLng(it.lat, it.lon) }).width(14f).color(Color.rgb(40, 130, 255))) }
        }
        if (destination?.at != shownGoal) {
            shownGoal = destination?.at; goal?.remove()
            goal = destination?.let { m.addMarker(MarkerOptions().position(LatLng(it.at.lat, it.at.lon)).title(it.name)) }
        }
        if (pose == null) return
        val at = LatLng(pose.at.lat, pose.at.lon)
        val mark = me ?: m.addMarker(MarkerOptions().position(at).flat(true).anchor(0.5f, 0.5f).icon(BitmapDescriptorFactory.fromBitmap(arrow())))?.also { me = it }
        mark?.position = at; mark?.rotation = pose.bearing.toFloat()
        if (follow) {
            val zoom = m.cameraPosition.zoom.let { if (it < 12f) 16f else it }
            m.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition(at, zoom, 0f, if (headingUp) pose.bearing.toFloat() else 0f)), 600, null)
        }
    }

    private fun arrow(): Bitmap {
        val s = a.dp(34); val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun shape(k: Float) = Path().apply { val h = s / 2f; moveTo(h, h - h * k); lineTo(h + h * 0.72f * k, h + h * 0.85f * k); lineTo(h, h + h * 0.45f * k); lineTo(h - h * 0.72f * k, h + h * 0.85f * k); close() }
        p.color = Color.WHITE; c.drawPath(shape(1f), p); p.color = Color.rgb(0, 122, 255); c.drawPath(shape(0.76f), p)
        return b
    }

    fun resume() { view.onStart(); view.onResume() }
    fun pause() { view.onPause(); view.onStop() }
    fun destroy() { map = null; view.onDestroy(); (parent as? ViewGroup)?.removeView(this) }

    companion object {
        /** The key is put in while building and is never part of the source code. */
        fun hasKey(c: Context): Boolean {
            val key = c.packageManager.getApplicationInfo(c.packageName, PackageManager.GET_META_DATA).metaData?.getString("com.google.android.geo.API_KEY")
            return !key.isNullOrBlank() && key != "NO_KEY"
        }
    }
}
