package pl.syncphone.android

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Process
import pl.syncphone.core.Feed
import pl.syncphone.core.Live

/** Sprzętowy koder H.264 dla ekranu i kamery; obraz trafia do [surface], a gotowe klatki prosto do laptopa. */
class VideoCoder(private val live: Live, private val feed: Feed, w: Int, h: Int, fps: Int, private val best: Int, private val extra: () -> Int = { 0 }) {
    class TooBig(e: Exception) : Exception(e)
    private val codec = MediaCodec.createEncoderByType("video/avc")
    private var rate = best
    private var changedAt = 0L
    private var running = false
    @Volatile private var closed = false

    val surface = try {
        val f = MediaFormat.createVideoFormat("video/avc", w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, best); setInteger(MediaFormat.KEY_FRAME_RATE, fps); setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
            // Nieruchomy ekran też wysyła klatkę co chwilę, żeby poprawić jakość po szybkim ruchu.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000); setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
            setInteger(MediaFormat.KEY_PRIORITY, 0); setInteger(MediaFormat.KEY_LATENCY, 1); setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709); setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED); setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); codec.createInputSurface()
    } catch (e: Exception) { codec.release(); throw TooBig(e) }

    fun start() { codec.start(); running = true; Thread(::pump, "obraz").start() }

    private fun pump() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        val info = MediaCodec.BufferInfo(); var head = ByteArray(0)
        try {
            while (!closed) {
                val i = codec.dequeueOutputBuffer(info, 200_000)
                if (i < 0) continue
                val b = codec.getOutputBuffer(i)
                if (b != null && info.size > 0) {
                    b.position(info.offset); b.limit(info.offset + info.size)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) { head = ByteArray(info.size); b.get(head) }
                    else {
                        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        // Każda pełna klatka niesie opis obrazu, więc odbiorca może zacząć od dowolnej.
                        val o = if (key) head.size else 0; val d = ByteArray(o + info.size); if (key) head.copyInto(d); b.get(d, o, info.size)
                        if (!closed) live.send(feed, (if (key) Live.KEY else 0) or extra(), info.presentationTimeUs, d)
                    }
                }
                codec.releaseOutputBuffer(i, false)
                faster()
            }
        } catch (e: IllegalStateException) { if (!closed) android.util.Log.w("SyncPhone", "koder: $e") }
        finally {
            closed = true
            try { codec.stop() } catch (_: IllegalStateException) {}
            codec.release(); surface.release()
        }
    }

    fun refresh() = param { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
    /** Sieć nie nadąża: mniej szczegółów zamiast opóźnienia, a potem powoli z powrotem. */
    fun slower() { rate = maxOf(best / 8, rate * 6 / 10); changedAt = System.currentTimeMillis(); param { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, rate) } }
    private fun faster() { val n = System.currentTimeMillis(); if (rate < best && n - changedAt > 5000) { changedAt = n; rate = minOf(best, rate * 13 / 10); param { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, rate) } } }
    private fun param(f: Bundle.() -> Unit) { if (!closed) try { codec.setParameters(Bundle().apply(f)) } catch (_: IllegalStateException) {} }
    fun close() { closed = true; if (!running) { codec.release(); surface.release() } }
}
