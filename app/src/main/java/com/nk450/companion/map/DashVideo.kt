// SPDX-License-Identifier: AGPL-3.0-or-later
// Encoder settings derived from OpenCfMoto (VideoPipeline).
// Copyright (C) 2026 Alexandru and the OpenCfMoto contributors.
package com.nk450.companion.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Bundle
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Draws the map and encodes it to H.264 on its own threads. The picture goes from a plain bitmap to
 * the encoder through an EGL surface, so no Android display has to be on for it to keep moving.
 */
class DashVideo(
    val width: Int,
    val height: Int,
    private val draw: (Canvas, Int, Int, Long) -> Unit,
    private val onEncoded: () -> Unit,
    private val log: (String) -> Unit,
) {
    @Volatile private var running = false
    @Volatile private var readerAttached = false
    @Volatile private var waitForKey = true
    /** Set when drawing or encoding stopped by itself. The service then builds a new one. */
    @Volatile var failure: String? = null
        private set
    private val queue = LinkedBlockingDeque<ByteArray>(6)
    private val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private lateinit var codec: MediaCodec
    private lateinit var input: Surface
    private var renderThread: Thread? = null
    private var drainThread: Thread? = null

    fun start() {
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            codec.configure(format(baseline = true), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: RuntimeException) { // IllegalArgumentException or CodecException, depending on the phone
            log("[VIDEO] baseline profile refused (${e.message}), using the default")
            codec.reset()
            codec.configure(format(baseline = false), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        input = codec.createInputSurface()
        codec.start()
        running = true
        drainThread = thread(name = "video-drain") { guard("encoder") { drainLoop() } }
        renderThread = thread(name = "video-render") { guard("renderer") { renderLoop() } }
        log("[VIDEO] started ${width}x$height at $FPS fps")
    }

    private fun format(baseline: Boolean) = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, 2_500_000)
        setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
        setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        setInteger(MediaFormat.KEY_LATENCY, 1)
        if (baseline) {
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
        }
    }

    private fun guard(what: String, body: () -> Unit) {
        try { body() } catch (_: InterruptedException) { /* stopping */ } catch (e: Exception) {
            if (running) { failure = "$what: $e"; log("[VIDEO] $what failed: $e") }
        }
    }

    private fun renderLoop() {
        val gl = EglOutput(input, width, height)
        try {
            val canvas = Canvas(bitmap)
            while (running) {
                val start = SystemClock.elapsedRealtime()
                synchronized(bitmap) { draw(canvas, width, height, start) }
                gl.push(bitmap)
                Thread.sleep((1000L / FPS - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(1))
            }
        } finally { gl.release() }
    }

    private fun drainLoop() {
        val info = MediaCodec.BufferInfo()
        var config = ByteArray(0)
        while (running) {
            val i = codec.dequeueOutputBuffer(info, 100_000)
            if (i < 0) continue
            val bytes = ByteArray(info.size)
            codec.getOutputBuffer(i)?.apply { position(info.offset); limit(info.offset + info.size); get(bytes) }
            codec.releaseOutputBuffer(i, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) { config = bytes; continue }
            if (bytes.isEmpty()) continue
            onEncoded()
            if (!readerAttached) continue
            val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            synchronized(queue) {
                if (waitForKey && !key) return@synchronized
                waitForKey = false
                if (!queue.offer(if (key) config + bytes else bytes)) {
                    // The dash fell behind. A gap would smear the picture, so restart from a keyframe.
                    queue.clear(); waitForKey = true; requestKeyframe()
                }
            }
        }
    }

    fun onReaderAttached() {
        synchronized(queue) { queue.clear(); waitForKey = true; readerAttached = true }
        requestKeyframe()
    }

    private fun requestKeyframe() {
        try { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
        catch (e: IllegalStateException) { log("[VIDEO] keyframe request ignored: ${e.message}") }
    }

    fun nextFrame(timeoutMs: Long): ByteArray? = queue.poll(timeoutMs, TimeUnit.MILLISECONDS)

    /** Copy of the current picture for the phone preview. */
    fun copyPicture(): Bitmap = synchronized(bitmap) { bitmap.copy(Bitmap.Config.ARGB_8888, false) }

    fun stop() {
        if (!running) return
        running = false
        for (t in listOfNotNull(renderThread, drainThread)) { t.interrupt(); t.join(2_000) }
        try { codec.stop() } catch (e: IllegalStateException) { log("[VIDEO] stop: ${e.message}") }
        codec.release()
        input.release()
        log("[VIDEO] stopped")
    }

    companion object { const val FPS = 10 }
}

/** Uploads a bitmap as a texture and presents it on the encoder's surface. */
private class EglOutput(surface: Surface, private val w: Int, private val h: Int) {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val context: android.opengl.EGLContext
    private val target: android.opengl.EGLSurface
    private val texture: Int
    private val program: Int
    private var allocated = false
    private val quad = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        // x, y, u, v. The bitmap's first row is the top of the picture.
        put(floatArrayOf(-1f, -1f, 0f, 1f, 1f, -1f, 1f, 1f, -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f)); position(0)
    }

    init {
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        EGL14.eglChooseConfig(display, intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
        ), 0, configs, 0, 1, count, 0)
        val config = checkNotNull(configs[0]) { "no EGL config" }
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        target = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, target, target, context)) { "eglMakeCurrent 0x${EGL14.eglGetError().toString(16)}" }
        program = GLES20.glCreateProgram()
        attach(GLES20.GL_VERTEX_SHADER, "attribute vec4 p;varying vec2 t;void main(){gl_Position=vec4(p.xy,0.,1.);t=p.zw;}")
        attach(GLES20.GL_FRAGMENT_SHADER, "precision mediump float;varying vec2 t;uniform sampler2D s;void main(){gl_FragColor=texture2D(s,t);}")
        GLES20.glLinkProgram(program)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] == 1) { "shader: ${GLES20.glGetProgramInfoLog(program)}" }
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        texture = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        for ((k, v) in listOf(
            GLES20.GL_TEXTURE_MIN_FILTER to GLES20.GL_LINEAR, GLES20.GL_TEXTURE_MAG_FILTER to GLES20.GL_LINEAR,
            GLES20.GL_TEXTURE_WRAP_S to GLES20.GL_CLAMP_TO_EDGE, GLES20.GL_TEXTURE_WRAP_T to GLES20.GL_CLAMP_TO_EDGE,
        )) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, v)
    }

    private fun attach(type: Int, source: String) {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, source); GLES20.glCompileShader(s); GLES20.glAttachShader(program, s)
    }

    fun push(bmp: Bitmap) {
        if (allocated) GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bmp)
        else { GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0); allocated = true }
        GLES20.glViewport(0, 0, w, h)
        GLES20.glUseProgram(program)
        val p = GLES20.glGetAttribLocation(program, "p")
        GLES20.glEnableVertexAttribArray(p)
        GLES20.glVertexAttribPointer(p, 4, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        EGLExt.eglPresentationTimeANDROID(display, target, System.nanoTime())
        check(EGL14.eglSwapBuffers(display, target)) { "eglSwapBuffers 0x${EGL14.eglGetError().toString(16)}" }
    }

    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, target)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }
}
