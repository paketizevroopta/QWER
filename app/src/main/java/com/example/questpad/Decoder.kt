package com.example.questpad

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteOrder
import java.nio.ByteBuffer
import kotlin.math.min

object Decoder {
    /** Любой аудиофайл -> PCM16 mono 48 kHz */
    fun decode(f: File): ShortArray {
        val ex = MediaExtractor()
        ex.setDataSource(f.absolutePath)
        try {
            var idx = -1
            for (i in 0 until ex.trackCount)
                if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { idx = i; break }
            require(idx >= 0) { "нет аудиодорожки" }
            ex.selectTrack(idx)
            val fmt = ex.getTrackFormat(idx)
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0); codec.start()
            val info = MediaCodec.BufferInfo()
            val bos = ByteArrayOutputStream()
            var inDone = false; var outDone = false
            while (!outDone) {
                if (!inDone) {
                    val i = codec.dequeueInputBuffer(10000)
                    if (i >= 0) {
                        val b = codec.getInputBuffer(i)!!
                        val n = ex.readSampleData(b, 0)
                        if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10000)
                if (o >= 0) {
                    val b = codec.getOutputBuffer(o)!!
                    val arr = ByteArray(info.size)
                    b.position(info.offset); b.get(arr); bos.write(arr)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = codec.outputFormat
                    rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
            }
            codec.stop(); codec.release()
            val sb = ByteBuffer.wrap(bos.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val all = ShortArray(sb.remaining()); sb.get(all)
            val frames = all.size / ch
            val mono = ShortArray(frames) { i -> var s = 0; for (c in 0 until ch) s += all[i * ch + c]; (s / ch).toShort() }
            if (rate == Engine.RATE || frames == 0) return mono
            val n = (frames.toLong() * Engine.RATE / rate).toInt()
            return ShortArray(n) {
                val p = it.toDouble() * rate / Engine.RATE
                val i = p.toInt(); val fr = p - i
                val a = mono[min(i, frames - 1)]; val b = mono[min(i + 1, frames - 1)]
                (a + (b - a) * fr).toInt().toShort()
            }
        } finally { ex.release() }
    }
}
