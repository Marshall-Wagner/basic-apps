package dev.montb.basiccamera.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.min

/**
 * Post-recording passes over a new video.
 *
 * [declick] (always, when Boost is off): a lossless re-mux that drops the final ~150 ms of audio,
 * where the stop-click sits (most often the volume-rocker press the mic picks up). Video and all
 * earlier audio are copied bit-for-bit.
 *
 * [process] (the opt-in "Boost"): PEAK-normalizes the audio, one constant gain so the loudest
 * sample lands near full scale, which lifts a quiet recording WITHOUT compressing dynamics, and
 * drops the same click tail. The video track is copied through untouched.
 *
 * Both are guarded and write back through [SafeRewrite]: on ANY failure, or if the app is killed
 * mid-way, the original recording is kept. Every codec, extractor and muxer is released however a
 * pass ends; leaking them on a failure used to use up the phone's hardware codecs until the app
 * was restarted, breaking later recordings and HEIC photos. Runs off the main thread.
 */
object AudioBoost {

    // The gain/fade arithmetic lives in AudioGain, which has no Android dependencies and is
    // unit-tested; this object is the MediaCodec plumbing around it.
    private const val TIMEOUT_US = 10_000L

    /** How much audio to drop off the end: where the stop-click is. */
    private const val TAIL_TRIM_US = 150_000L

    fun process(context: Context, videoUri: Uri) = rewrite(context, videoUri) { input, output ->
        val pcm = File.createTempFile("boost_pcm_", ".raw", context.cacheDir)
        try {
            transcode(input, pcm, output)
        } finally {
            pcm.delete()
        }
    }

    fun declick(context: Context, videoUri: Uri) = rewrite(context, videoUri) { input, output ->
        remuxTrimmingTail(input, output)
    }

    /** Copy the recording out, run [work] from the copy into a new file, and swap that in safely.
     *  [work] returns false to leave the recording as it is. */
    private fun rewrite(context: Context, videoUri: Uri, work: (File, File) -> Boolean) {
        val input = SafeRewrite.newBackup(context)
        val output = File.createTempFile("rewrite_out_", ".mp4", context.cacheDir)
        try {
            val copied = context.contentResolver.openInputStream(videoUri)?.use { ins ->
                input.outputStream().use { ins.copyTo(it) }
                true
            } ?: false
            if (!copied || !work(input, output)) return
            SafeRewrite.replace(context, videoUri, output, input)
        } catch (_: Throwable) {
            // The original recording is left as it was.
        } finally {
            output.delete()
            SafeRewrite.discard(input)
        }
    }

    private class Tracks(val audio: Int, val video: Int, val aFmt: MediaFormat, val vFmt: MediaFormat)

    private fun tracks(ex: MediaExtractor): Tracks? {
        var aIdx = -1; var vIdx = -1
        var aFmt: MediaFormat? = null; var vFmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            when {
                mime.startsWith("audio/") && aIdx < 0 -> { aIdx = i; aFmt = f }
                mime.startsWith("video/") && vIdx < 0 -> { vIdx = i; vFmt = f }
            }
        }
        return if (aFmt != null && vFmt != null) Tracks(aIdx, vIdx, aFmt, vFmt) else null
    }

    /** The first and last audio timestamps, or null if the track is empty. */
    private fun audioSpan(ex: MediaExtractor, aIdx: Int): LongArray? {
        ex.selectTrack(aIdx)
        ex.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        var first = Long.MAX_VALUE
        var last = -1L
        while (true) {
            val t = ex.sampleTime
            if (t < 0) break
            if (t < first) first = t
            if (t > last) last = t
            ex.advance()
        }
        ex.unselectTrack(aIdx)
        return if (last < 0) null else longArrayOf(first, last)
    }

    /** Carry the video's rotation over. The muxer doesn't reliably take it from the track format,
     *  and a portrait clip that lost it played sideways everywhere. */
    private fun orient(muxer: MediaMuxer, vFmt: MediaFormat) {
        if (!vFmt.containsKey(MediaFormat.KEY_ROTATION)) return
        val degrees = vFmt.getInteger(MediaFormat.KEY_ROTATION)
        if (degrees in setOf(0, 90, 180, 270)) muxer.setOrientationHint(degrees)
    }

    private fun remuxTrimmingTail(input: File, output: File): Boolean {
        val ex = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            ex.setDataSource(input.absolutePath)
            val t = tracks(ex) ?: return false
            val span = audioSpan(ex, t.audio) ?: return false
            val cutoff = span[1] - TAIL_TRIM_US

            val m = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = m
            orient(m, t.vFmt)
            val muxV = m.addTrack(t.vFmt)
            val muxA = m.addTrack(t.aFmt)
            m.start()
            val buf = ByteBuffer.allocate(maxOf(bufCap(t.vFmt), bufCap(t.aFmt)))
            val info = MediaCodec.BufferInfo()
            copyTrack(ex, t.video, muxV, m, buf, info, Long.MAX_VALUE)   // all video
            copyTrack(ex, t.audio, muxA, m, buf, info, cutoff)           // audio minus the click tail
            m.stop()
            return true
        } finally {
            runCatching { muxer?.release() }
            ex.release()
        }
    }

    private fun copyTrack(
        ex: MediaExtractor, trackIdx: Int, muxTrack: Int, muxer: MediaMuxer,
        buf: ByteBuffer, info: MediaCodec.BufferInfo, maxPtsInclusive: Long
    ) {
        ex.selectTrack(trackIdx)
        ex.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        while (true) {
            val sz = ex.readSampleData(buf, 0)
            if (sz < 0) break
            val pts = ex.sampleTime
            if (pts > maxPtsInclusive) break
            info.offset = 0
            info.size = sz
            info.presentationTimeUs = pts
            info.flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            muxer.writeSampleData(muxTrack, buf, info)
            ex.advance()
        }
        ex.unselectTrack(trackIdx)
    }

    /** Large enough for the biggest sample in the track: the file's own maximum when it states
     *  one, else 4 MB. A fixed 1 MB was too small for a 4K keyframe and failed the pass. */
    private fun bufCap(fmt: MediaFormat): Int =
        if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
            fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(1 shl 20) else 1 shl 22

    private fun transcode(input: File, pcm: File, output: File): Boolean {
        val ex = MediaExtractor()
        var dec: MediaCodec? = null
        var enc: MediaCodec? = null
        var muxer: MediaMuxer? = null
        try {
            ex.setDataSource(input.absolutePath)
            val t = tracks(ex) ?: return false
            val span = audioSpan(ex, t.audio) ?: return false
            val firstPts = span[0]
            // The stop-click sits in the last ~150 ms. Leave it out of the peak, where it capped
            // the gain (the click was often the loudest thing in the clip), and out of the result,
            // where it was amplified along with everything else.
            val cutoff = span[1] - TAIL_TRIM_US

            // ---- Pass 1: decode the audio up to the cutoff to raw PCM; find the peak. ----
            var peak = 0
            var totalShorts = 0L
            ex.selectTrack(t.audio)
            ex.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val d = MediaCodec.createDecoderByType(t.aFmt.getString(MediaFormat.KEY_MIME)!!)
            dec = d
            d.configure(t.aFmt, null, null, 0)
            d.start()
            var decodedFormat: MediaFormat? = null
            val dInfo = MediaCodec.BufferInfo()
            var dInEos = false; var dOutEos = false
            pcm.outputStream().buffered().use { pcmOut ->
                while (!dOutEos) {
                    if (!dInEos) {
                        val inIdx = d.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val buf = d.getInputBuffer(inIdx)!!
                            val sz = ex.readSampleData(buf, 0)
                            if (sz < 0 || ex.sampleTime > cutoff) {
                                d.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                dInEos = true
                            } else {
                                d.queueInputBuffer(inIdx, 0, sz, ex.sampleTime, 0)
                                ex.advance()
                            }
                        }
                    }
                    val outIdx = d.dequeueOutputBuffer(dInfo, TIMEOUT_US)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        decodedFormat = d.outputFormat
                    } else if (outIdx >= 0) {
                        if (dInfo.size > 0) {
                            val ob = d.getOutputBuffer(outIdx)!!
                            ob.position(dInfo.offset); ob.limit(dInfo.offset + dInfo.size)
                            val bytes = ByteArray(dInfo.size)
                            ob.get(bytes)
                            val p = AudioGain.peak(bytes)
                            if (p > peak) peak = p
                            pcmOut.write(bytes)
                            totalShorts += bytes.size / 2
                        }
                        d.releaseOutputBuffer(outIdx, false)
                        if (dInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) dOutEos = true
                    }
                }
            }
            // What the decoder actually produced, which can differ from what the track declares
            // (mono upmixed to stereo, HE-AAC's doubled rate). Encoding with the declared one made
            // the boosted audio play at the wrong speed or pitch.
            val pcmFormat = decodedFormat ?: d.outputFormat
            d.stop(); d.release(); dec = null
            ex.unselectTrack(t.audio)
            if (peak == 0 || totalShorts == 0L) return false
            val sampleRate = pcmFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = pcmFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            val gain = AudioGain.gainFor(peak)
            val fadeShorts = AudioGain.fadeShorts(sampleRate, channels)
            val fadeStart = AudioGain.fadeStart(totalShorts, fadeShorts)

            // ---- Pass 2: read the PCM back with gain + tail fade, encode to AAC, mux with the video. ----
            val e = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            enc = e
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
                e.configure(this, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            e.start()
            val m = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = m
            orient(m, t.vFmt)
            var muxA = -1; var muxV = -1; var started = false
            val eInfo = MediaCodec.BufferInfo()

            // Timestamps continue from where the original audio began rather than from zero: the
            // audio usually starts a little after the first video frame, and restarting it at zero
            // put the boosted clip's sound ahead of the picture.
            fun ptsOf(frames: Long) = firstPts + frames * 1_000_000L / sampleRate

            RandomAccessFile(pcm, "r").use { pcmIn ->
                val chunk = ByteArray(2048 * channels)
                var shortsRead = 0L
                var frames = 0L
                var eInEos = false; var eOutEos = false
                while (!eOutEos) {
                    if (!eInEos) {
                        val inIdx = e.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val ib = e.getInputBuffer(inIdx)!!
                            ib.clear()
                            val want = min(ib.remaining(), chunk.size)
                            val n = pcmIn.read(chunk, 0, want)
                            if (n <= 0) {
                                e.queueInputBuffer(inIdx, 0, 0, ptsOf(frames), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                eInEos = true
                            } else {
                                AudioGain.apply(chunk, n, gain, shortsRead, fadeStart, fadeShorts)
                                ib.put(chunk, 0, n)
                                e.queueInputBuffer(inIdx, 0, n, ptsOf(frames), 0)
                                shortsRead += n / 2
                                frames += (n / 2) / channels
                            }
                        }
                    }
                    val outIdx = e.dequeueOutputBuffer(eInfo, TIMEOUT_US)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        muxA = m.addTrack(e.outputFormat)
                        muxV = m.addTrack(t.vFmt)
                        m.start(); started = true
                    } else if (outIdx >= 0) {
                        if (eInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) eInfo.size = 0
                        if (eInfo.size > 0 && started) {
                            val ob = e.getOutputBuffer(outIdx)!!
                            ob.position(eInfo.offset); ob.limit(eInfo.offset + eInfo.size)
                            m.writeSampleData(muxA, ob, eInfo)
                        }
                        e.releaseOutputBuffer(outIdx, false)
                        if (eInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) eOutEos = true
                    }
                }
            }
            e.stop(); e.release(); enc = null
            if (!started) return false

            // Copy the compressed video samples straight through.
            copyTrack(ex, t.video, muxV, m, ByteBuffer.allocate(bufCap(t.vFmt)), MediaCodec.BufferInfo(), Long.MAX_VALUE)
            m.stop()
            return true
        } finally {
            runCatching { dec?.release() }
            runCatching { enc?.release() }
            runCatching { muxer?.release() }
            ex.release()
        }
    }
}
