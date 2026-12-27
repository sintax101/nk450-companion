// SPDX-License-Identifier: AGPL-3.0-or-later
// The way the 450NK sends its buttons was learned from OpenCfMoto (MediaButtonBridge).
// Copyright (C) 2026 Alexandru and the OpenCfMoto contributors.
package com.nk450.companion.ride

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.nk450.companion.AppLog

/**
 * Reads the handlebar buttons. The bike sends up and down as Bluetooth volume changes and enter as
 * play or pause, so while this is on, media volume from any source counts as a button press.
 */
class Handlebar(private val context: Context, private val handler: Handler, private val press: (Button) -> Unit) {
    enum class Button { UP, DOWN, ENTER }
    private val audio = context.getSystemService(AudioManager::class.java)
    private var session: MediaSession? = null
    private var silence: AudioTrack? = null
    private var level = 0
    private var original = 0
    private var quietUntil = 0L
    private var lastEnter = 0L

    private val volume = object : ContentObserver(handler) { override fun onChange(self: Boolean) = volumeChanged() }
    /** Arrives sooner than the settings change. Whichever comes first is used. */
    private val changed = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = volumeChanged() }
    /** Connecting an intercom changes the volume by itself. That is not a button press. */
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(d: Array<out AudioDeviceInfo>) = settle()
        override fun onAudioDevicesRemoved(d: Array<out AudioDeviceInfo>) = settle()
    }

    fun start() {
        if (session != null) return
        original = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        settle()
        session = MediaSession(context, "NK450").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(i: Intent): Boolean {
                    val e = IntentCompat.getParcelableExtra(i, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return false
                    AppLog.log("[KEYS] media key ${e.keyCode} action ${e.action}")
                    if (e.keyCode !in ENTER_KEYS) return false
                    if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) enter()
                    return true
                }
            }, handler)
            setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "NK450 Companion").build())
            setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)
                .setState(PlaybackState.STATE_PLAYING, 0, 1f).build())
            isActive = true
        }
        // Android sends media keys to the app that last played something, so a silent sound is played.
        try {
            val samples = ShortArray(8_000)
            silence = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(8_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(samples.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build().apply {
                    write(samples, 0, samples.size); setLoopPoints(0, samples.size, -1); play()
                }
        } catch (e: RuntimeException) { AppLog.log("[KEYS] silent sound not possible: ${e.message}") }
        context.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, volume)
        ContextCompat.registerReceiver(context, changed, IntentFilter("android.media.VOLUME_CHANGED_ACTION"), null, handler, ContextCompat.RECEIVER_EXPORTED)
        audio.registerAudioDeviceCallback(devices, handler)
        AppLog.log("[KEYS] listening, volume $level of ${audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}")
    }

    /** Takes the current volume as the new middle, away from both ends so both buttons can be seen. */
    private fun settle() {
        quietUntil = SystemClock.elapsedRealtime() + 1_500
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        level = audio.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(1, max - 1)
        restore()
    }
    private fun restore() {
        try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0) } catch (e: SecurityException) { AppLog.log("[KEYS] volume is locked: ${e.message}") }
    }

    private fun volumeChanged() {
        val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (now == level) return
        if (SystemClock.elapsedRealtime() < quietUntil) return settle()
        val up = now > level
        AppLog.log("[KEYS] volume $level to $now, ${if (up) "up" else "down"}")
        restore()
        press(if (up) Button.UP else Button.DOWN)
    }

    private fun enter() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastEnter < 250) return
        lastEnter = now
        press(Button.ENTER)
    }

    fun stop() {
        val s = session ?: return
        context.contentResolver.unregisterContentObserver(volume)
        context.unregisterReceiver(changed)
        audio.unregisterAudioDeviceCallback(devices)
        s.isActive = false; s.release(); session = null
        silence?.release(); silence = null
        level = original; restore()
        AppLog.log("[KEYS] stopped listening")
    }

    private companion object {
        val ENTER_KEYS = setOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)
    }
}
