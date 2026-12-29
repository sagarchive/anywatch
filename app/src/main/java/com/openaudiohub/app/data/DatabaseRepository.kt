package com.openaudiohub.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

class DatabaseRepository(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var cachedDb: HeadphoneDatabase? = null

    @Volatile
    private var cachedAutoEq: AutoEqDatabase? = null

    @Volatile
    private var matcher: HeadphoneMatcher? = null

    suspend fun loadDatabase(): HeadphoneDatabase = withContext(Dispatchers.IO) {
        cachedDb?.let { return@withContext it }
        val raw = context.assets.open("headphones_db.json").bufferedReader().use { it.readText() }
        val parsed = json.decodeFromString<HeadphoneDatabase>(raw)
        matcher = HeadphoneMatcher(parsed.models)
        cachedDb = parsed
        parsed
    }

    suspend fun loadAutoEq(): AutoEqDatabase = withContext(Dispatchers.IO) {
        cachedAutoEq?.let { return@withContext it }
        val raw = context.assets.open("autoeq_profiles.json").bufferedReader().use { it.readText() }
        val parsed = json.decodeFromString<AutoEqDatabase>(raw)
        cachedAutoEq = parsed
        parsed
    }

    fun matchBluetoothName(btName: String, db: HeadphoneDatabase): HeadphoneModel? {
        val m = matcher ?: HeadphoneMatcher(db.models).also { matcher = it }
        return m.match(btName)
    }

    fun findModelById(modelId: String, db: HeadphoneDatabase): HeadphoneModel? =
        db.models.firstOrNull { it.id == modelId }

    /**
     * Resolves an AutoEQ 10-band parametric EQ curve (Harman 2019 or IEF Neutral) for any of the 501 models:
     * 1. Exact measured override from `autoeq_profiles.json`
     * 2. Acoustic form-factor baseline target (TWS, Over-Ear Closed, Over-Ear Open, Wired IEM, Gaming)
     */
    fun resolveAutoEqCurve(model: HeadphoneModel, target: String = "HARMAN"): Pair<List<Float>, Float> {
        val aeq = cachedAutoEq ?: return Pair(List(10) { 0f }, 0f)
        aeq.modelProfiles[model.id]?.let { prof ->
            val bands = if (target == "IEF") prof.iefNeutral else prof.harman2019
            return Pair(bands, prof.preampDb)
        }
        val ff = model.formFactor.lowercase()
        val key = when {
            model.hasUsbDongle || ff.contains("gaming") -> "GAMING"
            !model.isWireless && (ff.contains("iem") || ff.contains("in-ear")) -> "WIRED_IEM"
            ff.contains("open-back") || ff.contains("open back") -> "OVER_EAR_OPEN"
            ff.contains("tws") || ff.contains("true wireless") || ff.contains("earbud") -> "TWS"
            else -> "OVER_EAR_CLOSED"
        }
        val pair = aeq.defaultsByFormFactor[key] ?: return Pair(List(10) { 0f }, 0f)
        val bands = if (target == "IEF") pair.ief else pair.harman
        return Pair(bands, -2.5f)
    }
}
