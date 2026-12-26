package pl.syncphone.desktop

import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec.*
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.ffmpeg.global.swscale.*
import org.bytedeco.ffmpeg.swscale.SwsContext
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.DoublePointer
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

/** Dekoder H.264: klatka z telefonu na obraz do wyświetlenia. */
internal class Video(private val got: (Image) -> Unit) {
    private val ctx: AVCodecContext = avcodec_alloc_context3(avcodec_find_decoder(AV_CODEC_ID_H264))
    private val packet: AVPacket = av_packet_alloc()
    private val frame: AVFrame = av_frame_alloc()
    private var sws: SwsContext? = null
    private var out: BytePointer? = null
    private var bytes = ByteArray(0)
    private var w = 0; private var h = 0
    init {
        ctx.flags(ctx.flags() or AV_CODEC_FLAG_LOW_DELAY)
        // Wątki klatkowe dokładałyby opóźnienia, więc dzielimy tylko w obrębie klatki.
        ctx.thread_type(AVCodecContext.FF_THREAD_SLICE); ctx.thread_count(minOf(4, Runtime.getRuntime().availableProcessors()))
        if (avcodec_open2(ctx, null as org.bytedeco.ffmpeg.avcodec.AVCodec?, null as org.bytedeco.ffmpeg.avutil.AVDictionary?) < 0) throw IllegalStateException("brak dekodera")
    }

    /** Fałsz oznacza, że potrzebna jest nowa pełna klatka. */
    fun decode(data: ByteArray, show: Boolean = true): Boolean {
        if (av_new_packet(packet, data.size) < 0) return true
        packet.data().put(data, 0, data.size)
        val sent = avcodec_send_packet(ctx, packet); av_packet_unref(packet)
        if (sent < 0) return false
        while (avcodec_receive_frame(ctx, frame) >= 0) { if (show) show(); av_frame_unref(frame) }
        return true
    }

    private fun show() {
        val fw = frame.width(); val fh = frame.height()
        if (fw != w || fh != h || sws == null) {
            sws?.let { sws_freeContext(it) }; out?.let { av_free(it) }
            w = fw; h = fh
            sws = sws_getContext(w, h, frame.format(), w, h, AV_PIX_FMT_BGRA, SWS_BILINEAR, null, null, null as DoublePointer?)
            // Telefony kodują w BT.709; bez tego kolory byłyby lekko przesunięte.
            val m = if (frame.colorspace() == AVCOL_SPC_SMPTE170M || frame.colorspace() == AVCOL_SPC_BT470BG) SWS_CS_ITU601 else SWS_CS_ITU709
            sws_setColorspaceDetails(sws, sws_getCoefficients(m), if (frame.color_range() == AVCOL_RANGE_JPEG) 1 else 0, sws_getCoefficients(SWS_CS_DEFAULT), 1, 0, 1 shl 16, 1 shl 16)
            out = BytePointer(av_malloc((w * h * 4 + 64).toLong())).capacity((w * h * 4 + 64).toLong()); bytes = ByteArray(w * h * 4)
        }
        val dst = org.bytedeco.javacpp.PointerPointer<BytePointer>(4).put(0, out); val stride = org.bytedeco.javacpp.IntPointer(w * 4, 0, 0, 0)
        sws_scale(sws, frame.data(), frame.linesize(), 0, h, dst, stride)
        dst.close(); stride.close()
        out!!.position(0).get(bytes, 0, bytes.size)
        val img = Image.makeRaster(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.OPAQUE, ColorSpace.sRGB), bytes, w * 4)
        got(img)
    }

    fun close() { avcodec_free_context(ctx); av_packet_free(packet); av_frame_free(frame); sws?.let { sws_freeContext(it) }; out?.let { av_free(it) } }
}
