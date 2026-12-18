package com.lucasdss.ftpmusic.app.playback.loudness

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * Bounded on-device LUFS estimate for a local audio file (MIT libebur128).
 * Samples up to three windows (~10s) near 25%/50%/75% when duration is known.
 * Does not send codec EOS between windows (flush + seek only).
 */
object OfflineLufsAnalyzer {
    data class Result(val integratedLufs: Float, val truePeakLinear: Float, val gainDb: Float)

    private const val WINDOW_US = 10_000_000L
    private const val MAX_FRAMES_PER_WINDOW = 480_000
    /** Wall-clock budget per file so a stuck MediaCodec cannot pin unique work. */
    private const val ANALYZE_DEADLINE_MS = 45_000L

    fun analyzeFile(context: Context, path: String): Result? {
        if (!LibEbur128.ensureLoaded()) return null
        val file = File(path)
        if (!file.isFile || file.length() < 1024L) return null
        return analyzeUri(context, Uri.fromFile(file))
    }

    fun analyzeUri(context: Context, uri: Uri): Result? {
        if (!LibEbur128.ensureLoaded()) return null
        val extractor = MediaExtractor()
        val deadlineMs = android.os.SystemClock.elapsedRealtime() + ANALYZE_DEADLINE_MS
        return try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }
            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            try {
                var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
                val pcm = ArrayList<Float>(max(16_384, 48_000 * 3))
                val info = MediaCodec.BufferInfo()
                val starts = windowStartsUs(durationUs)
                for ((windowIndex, startUs) in starts.withIndex()) {
                    if (android.os.SystemClock.elapsedRealtime() > deadlineMs) {
                        android.util.Log.w("ftpmusic-lufs", "analyze deadline exceeded")
                        return null
                    }
                    if (startUs > 0L) {
                        extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        codec.flush()
                    }
                    val endUs = if (durationUs > 0L) {
                        minOf(startUs + WINDOW_US, durationUs)
                    } else {
                        startUs + WINDOW_US
                    }
                    val lastWindow = windowIndex == starts.lastIndex
                    pcmEncoding = decodeWindow(
                        extractor = extractor,
                        codec = codec,
                        info = info,
                        endUs = endUs,
                        channels = channels,
                        pcmEncoding = pcmEncoding,
                        out = pcm,
                        allowFileEos = lastWindow,
                        deadlineMs = deadlineMs,
                    )
                }
                if (pcm.isEmpty()) return null
                val measured = LibEbur128.analyzeFloatPcm(
                    pcm.toFloatArray(),
                    channels,
                    sampleRate,
                ) ?: return null
                val lufs = measured[0]
                if (!lufs.isFinite()) return null
                val peak = measured.getOrElse(1) { 1f }.coerceAtLeast(0.001f)
                // Always store vs ReplayGain 2.0 (−18). Apply-path remapGainDb
                // handles −23 EBU; baking the live target here double-offsets.
                val gain = LibEbur128.gainDbFromLufs(lufs, LibEbur128.TARGET_LUFS)
                Result(integratedLufs = lufs, truePeakLinear = peak, gainDb = gain)
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
        } catch (t: Throwable) {
            android.util.Log.w("ftpmusic-lufs", "analyze failed: ${t.message}")
            null
        } finally {
            extractor.release()
        }
    }

    private fun decodeWindow(
        extractor: MediaExtractor,
        codec: MediaCodec,
        info: MediaCodec.BufferInfo,
        endUs: Long,
        channels: Int,
        pcmEncoding: Int,
        out: MutableList<Float>,
        allowFileEos: Boolean,
        deadlineMs: Long = Long.MAX_VALUE,
    ): Int {
        var encoding = pcmEncoding
        var frames = 0
        var done = false
        while (!done && frames < MAX_FRAMES_PER_WINDOW) {
            if (android.os.SystemClock.elapsedRealtime() > deadlineMs) {
                done = true
                break
            }
            val inIndex = codec.dequeueInputBuffer(10_000)
            if (inIndex >= 0) {
                val input = codec.getInputBuffer(inIndex)
                if (input == null) break
                val sampleSize = extractor.readSampleData(input, 0)
                val pts = extractor.sampleTime
                when {
                    sampleSize < 0 -> {
                        if (allowFileEos) {
                            codec.queueInputBuffer(
                                inIndex,
                                0,
                                0,
                                0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                        } else {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, 0)
                        }
                        done = true
                    }
                    pts >= 0 && pts > endUs -> {
                        // End of this window — do not EOS the codec (more windows may follow).
                        codec.queueInputBuffer(inIndex, 0, 0, 0, 0)
                        done = true
                    }
                    else -> {
                        codec.queueInputBuffer(inIndex, 0, sampleSize, pts.coerceAtLeast(0L), 0)
                        extractor.advance()
                    }
                }
            }
            var outIndex = codec.dequeueOutputBuffer(info, 10_000)
            while (
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ||
                outIndex >= 0
            ) {
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = codec.outputFormat
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        encoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                } else {
                    if (info.size > 0) {
                        val buf = codec.getOutputBuffer(outIndex)
                        if (buf != null) {
                            frames += appendPcm(
                                buf,
                                info.offset,
                                info.size,
                                channels,
                                encoding,
                                out,
                            )
                        }
                    }
                    val isEos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(outIndex, false)
                    if (isEos) {
                        done = true
                        break
                    }
                }
                outIndex = codec.dequeueOutputBuffer(info, 0)
            }
        }
        // Hardware decoders often hold 1–3 buffered frames after input stops;
        // pull them with short blocking dequeues so the last window is complete.
        return drainRemaining(
            codec = codec,
            info = info,
            channels = channels,
            pcmEncoding = encoding,
            out = out,
            framesSoFar = frames,
        )
    }

    private fun drainRemaining(
        codec: MediaCodec,
        info: MediaCodec.BufferInfo,
        channels: Int,
        pcmEncoding: Int,
        out: MutableList<Float>,
        framesSoFar: Int,
    ): Int {
        var encoding = pcmEncoding
        var frames = framesSoFar
        var idle = 0
        while (frames < MAX_FRAMES_PER_WINDOW && idle < 4) {
            val outIndex = codec.dequeueOutputBuffer(info, 5_000)
            when {
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val of = codec.outputFormat
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        encoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                    idle = 0
                }
                outIndex >= 0 -> {
                    idle = 0
                    if (info.size > 0) {
                        val buf = codec.getOutputBuffer(outIndex)
                        if (buf != null) {
                            frames += appendPcm(
                                buf,
                                info.offset,
                                info.size,
                                channels,
                                encoding,
                                out,
                            )
                        }
                    }
                    val isEos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(outIndex, false)
                    if (isEos) break
                }
                else -> idle++
            }
        }
        return encoding
    }

    @androidx.annotation.VisibleForTesting
    internal fun windowStartsUsForTest(durationUs: Long): LongArray = windowStartsUs(durationUs)

    private fun windowStartsUs(durationUs: Long): LongArray {
        if (durationUs <= WINDOW_US) return longArrayOf(0L)
        fun at(p: Double): Long {
            val raw = (durationUs * p).toLong() - WINDOW_US / 2
            return raw.coerceIn(0L, max(0L, durationUs - WINDOW_US))
        }
        return longArrayOf(at(0.25), at(0.5), at(0.75)).distinct().toLongArray()
    }

    private fun appendPcm(
        buf: ByteBuffer,
        offset: Int,
        size: Int,
        channels: Int,
        encoding: Int,
        out: MutableList<Float>,
    ): Int {
        buf.order(ByteOrder.nativeOrder())
        buf.position(offset)
        return when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floats = size / 4
                var frames = 0
                var i = 0
                while (i + channels <= floats) {
                    for (c in 0 until channels) {
                        out.add(buf.float)
                    }
                    i += channels
                    frames++
                }
                frames
            }
            else -> {
                // ENCODING_PCM_16BIT and unknown → interpret as little-endian PCM16.
                val shorts = size / 2
                var frames = 0
                var i = 0
                while (i + channels <= shorts) {
                    for (c in 0 until channels) {
                        out.add(buf.short / 32768f)
                    }
                    i += channels
                    frames++
                }
                frames
            }
        }
    }
}
