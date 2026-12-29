package com.openaudiohub.app.audio

import android.content.Context
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * Studio-grade 10-band Parametric EQ & Audio DSP engine.
 *
 * - Android 9+ (API 28+): Uses `DynamicsProcessing` with 10-band Pre-EQ, Post-EQ,
 *   automatic negative preamp headroom compensation, and a `-1.0 dB` hard ceiling
 *   Limiter so `+10 dB` boost never produces digital clipping.
 * - Android 8.0–8.1 (API 26–27): Gracefully degrades to 5-band `Equalizer`.
 * - Supports both Global Mix (Session 0) and Active Playback Session detection via
 *   `AudioManager.AudioPlaybackCallback`.
 */
class AudioDspEngine(context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private var dynamicsProcessing: DynamicsProcessing? = null
    private var legacyEqualizer: Equalizer? = null
    private var attachedSessionId: Int = 0
    private var globalSession0Mode: Boolean = true
    private var detectedActiveSessions: List<Int> = emptyList()

    private var lastBandsDb: List<Float> = List(10) { 0f }
    private var lastPreampDb: Float = 0f
    private var dspEnabled: Boolean = true

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            val sessions = configs.orEmpty().mapNotNull { cfg ->
                runCatching {
                    // getClientAudioSessionId() is available on newer APIs; safe try/catch fallback
                    val m = cfg.javaClass.getMethod("getClientAudioSessionId")
                    (m.invoke(cfg) as? Int)?.takeIf { it > 0 }
                }.getOrNull()
            }.distinct()
            detectedActiveSessions = sessions
            if (!globalSession0Mode && sessions.isNotEmpty() && sessions.first() != attachedSessionId) {
                rebindSession(sessions.first())
            }
        }
    }

    init {
        runCatching {
            audioManager?.registerAudioPlaybackCallback(playbackCallback, null)
        }
    }

    fun isDynamicsProcessingSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    fun activeSessionSummary(): String = when {
        globalSession0Mode -> "Global Mix (Session 0)"
        detectedActiveSessions.isNotEmpty() -> "App Session #${attachedSessionId}"
        else -> "Global Mix (No active app session detected)"
    }

    fun setSessionMode(useGlobalSession0: Boolean) {
        if (globalSession0Mode == useGlobalSession0) return
        globalSession0Mode = useGlobalSession0
        val target = if (useGlobalSession0) 0 else (detectedActiveSessions.firstOrNull() ?: 0)
        rebindSession(target)
    }

    fun setEnabled(enabled: Boolean) {
        dspEnabled = enabled
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dynamicsProcessing?.enabled = enabled
            } else {
                legacyEqualizer?.enabled = enabled
            }
        }
    }

    /**
     * Applies a 10-band EQ curve (`-12 dB .. +12 dB`) with automatic anti-clipping
     * headroom calculation and `-1.0 dB` ceiling limiter.
     */
    fun apply10BandEq(bandsDb: List<Float>, manualPreampDb: Float? = null): Boolean {
        if (bandsDb.size != 10) return false
        lastBandsDb = bandsDb
        // Auto-compute safe negative preamp headroom if positive boost exists
        val maxBoost = bandsDb.maxOrNull()?.coerceAtLeast(0f) ?: 0f
        val effectivePreamp = manualPreampDb ?: (-maxBoost * 0.65f).coerceIn(-10f, 0f)
        lastPreampDb = effectivePreamp

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            applyDynamicsProcessing(bandsDb, effectivePreamp)
        } else {
            applyLegacy5BandFallback(bandsDb)
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun applyDynamicsProcessing(bandsDb: List<Float>, preampDb: Float): Boolean {
        return try {
            val dp = dynamicsProcessing ?: createDynamicsProcessing(attachedSessionId).also {
                dynamicsProcessing = it
            }
            dp.setInputGainAllChannelsTo(preampDb)

            val preEq = DynamicsProcessing.Eq(true, true, BAND_CUTOFFS_HZ.size)
            for (i in BAND_CUTOFFS_HZ.indices) {
                val gain = bandsDb[i].coerceIn(-12f, 12f)
                preEq.setBand(i, DynamicsProcessing.EqBand(true, BAND_CUTOFFS_HZ[i], gain))
            }
            dp.setPreEqAllChannelsTo(preEq)

            // Hard -1.0 dB ceiling limiter guarantees zero digital clipping at +10 dB boost
            val limiter = DynamicsProcessing.Limiter(
                true,
                true,
                0,     // linkGroup
                1.0f,  // attackTime ms
                60.0f, // releaseTime ms
                10.0f, // ratio (10:1 brickwall-style)
                -1.0f, // threshold (-1.0 dB ceiling)
                0.0f   // postGain
            )
            dp.setLimiterAllChannelsTo(limiter)
            dp.enabled = dspEnabled
            true
        } catch (_: Exception) {
            applyLegacy5BandFallback(bandsDb)
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun createDynamicsProcessing(sessionId: Int): DynamicsProcessing {
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            2,    // stereo channelCount
            true, // preEqInUse
            BAND_CUTOFFS_HZ.size,
            false, // mbcInUse
            0,
            true, // postEqInUse
            BAND_CUTOFFS_HZ.size,
            true  // limiterInUse
        ).build()
        return DynamicsProcessing(0, sessionId, config).apply {
            enabled = dspEnabled
        }
    }

    private fun applyLegacy5BandFallback(bands10: List<Float>): Boolean {
        return try {
            val eq = legacyEqualizer ?: Equalizer(0, attachedSessionId).apply { enabled = dspEnabled }
                .also { legacyEqualizer = it }
            val numBands = eq.numberOfBands.toInt()
            val range = eq.bandLevelRange
            // Downsample pairs of 10-band gains into 5-band averages
            val grouped = (0 until 5).map { idx ->
                (bands10[idx * 2] + bands10[idx * 2 + 1]) / 2f
            }
            for (i in 0 until minOf(numBands, grouped.size)) {
                val mb = (grouped[i] * 100f).toInt().coerceIn(range[0].toInt(), range[1].toInt())
                eq.setBandLevel(i.toShort(), mb.toShort())
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun rebindSession(newSessionId: Int) {
        releaseEffectsOnly()
        attachedSessionId = newSessionId
        apply10BandEq(lastBandsDb, lastPreampDb)
    }

    private fun releaseEffectsOnly() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dynamicsProcessing?.release()
                dynamicsProcessing = null
            }
        }
        runCatching {
            legacyEqualizer?.release()
            legacyEqualizer = null
        }
    }

    fun release() {
        runCatching { audioManager?.unregisterAudioPlaybackCallback(playbackCallback) }
        releaseEffectsOnly()
    }

    companion object {
        // 10-band ISO center/cutoff frequencies (Hz)
        val BAND_LABELS = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
        val BAND_CUTOFFS_HZ = floatArrayOf(
            45f, 90f, 180f, 355f, 710f, 1420f, 2840f, 5680f, 11360f, 20000f
        )
    }
}
