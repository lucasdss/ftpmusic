package com.lucasdss.ftpmusic.app.playback.loudness

/**
 * JNI façade for MIT [libebur128](https://github.com/jiixyj/libebur128).
 * Returns integrated LUFS + true-peak (linear), or null on failure.
 */
object LibEbur128 {
    @Volatile
    private var loaded: Boolean = false

    fun ensureLoaded(): Boolean {
        if (loaded) return true
        return try {
            System.loadLibrary("ftpmusic_lufs")
            loaded = true
            true
        } catch (t: Throwable) {
            android.util.Log.w("ftpmusic-lufs", "native lib missing: ${t.message}")
            false
        }
    }

    /**
     * @param samples interleaved float PCM in [-1, 1]
     * @return floatArrayOf(integratedLufs, truePeakLinear) or null
     */
    external fun analyzeFloatPcm(samples: FloatArray, channels: Int, sampleRate: Int): FloatArray?

    /** ReplayGain 2.0 reference (−18 LUFS). */
    const val TARGET_LUFS = -18f

    fun gainDbFromLufs(integratedLufs: Float, targetLufs: Float = TARGET_LUFS): Float =
        targetLufs - integratedLufs
}
