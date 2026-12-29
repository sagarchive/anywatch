package com.openaudiohub.app

import com.openaudiohub.app.data.HeadphoneDatabase
import com.openaudiohub.app.data.HeadphoneMatcher
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class HeadphoneMatcherStressTest {

    companion object {
        private lateinit var db: HeadphoneDatabase
        private lateinit var matcher: HeadphoneMatcher

        @BeforeClass
        @JvmStatic
        fun loadDb() {
            val candidates = listOf(
                File("src/main/assets/headphones_db.json"),
                File("app/src/main/assets/headphones_db.json")
            )
            val file = candidates.firstOrNull { it.exists() }
                ?: error("headphones_db.json not found in ${File(".").absolutePath}")
            val json = Json { ignoreUnknownKeys = true }
            db = json.decodeFromString(file.readText())
            matcher = HeadphoneMatcher(db.models)
        }
    }

    @Test
    fun testDatabaseInvariants() {
        assertEquals(2, db.schemaVersion)
        assertEquals(65, db.brandCount)
        assertTrue(db.modelCount >= 501)
        assertEquals(db.modelCount, db.models.size)
        assertEquals(db.models.size, db.models.map { it.id }.toSet().size)
        assertTrue(db.models.all { it.controlMapping.isNotBlank() })
        assertTrue(db.models.all { it.aliases.isNotEmpty() })
    }

    @Test
    fun testGoldenNoisyBluetoothNames100PercentAccuracy() {
        val goldenCases = listOf(
            // LE_ prefixes, MAC suffixes, possessives, QC <-> QuietComfort, generation digits, grouped aliases
            "LE_WH-1000XM5" to "WH-1000XM5",
            "Alex's WH-1000XM6" to "WH-1000XM6",
            "WH1000XM4" to "WH-1000XM4",
            "WF-1000XM5" to "WF-1000XM5",
            "WH-CH520" to "WH-CH720N / CH520",
            "WH-CH720N" to "WH-CH720N / CH520",
            "Galaxy Buds3 Pro (A1B2)" to "Galaxy Buds3 Pro",
            "Galaxy Buds2 Pro [3F:4C]" to "Galaxy Buds2 Pro",
            "LE-JBL Tour Pro 3" to "Tour Pro 3",
            "MOMENTUM 4" to "MOMENTUM 4 Wireless",
            "Bose QC Ultra Headphones" to "QuietComfort Ultra",
            "Bose QC45" to "QuietComfort 45",
            "DT 770 PRO" to "DT 770 / 880 / 990 PRO",
            "DT 880 PRO" to "DT 770 / 880 / 990 PRO",
            "DT 990 PRO" to "DT 770 / 880 / 990 PRO",
            "DT 900 PRO X" to "DT 700 / 900 PRO X",
            "ATH-M40x" to "ATH-M20x / M30x / M40x / M70x",
            "OnePlus Nord Buds 2r" to "OnePlus Nord Buds 2 / 2r",
            "HUAWEI FreeBuds 5i" to "FreeBuds 6i / 5i / 4i",
            "Arctis Nova Pro Wireless" to "Arctis Nova Pro Wireless",
            "Audeze Maxwell" to "Maxwell",
            "B&W Px8" to "Px8 / Px7 S2e / Px7 S2",
            "Soundcore Space Q45" to "Space Q45"
        )

        var passed = 0
        for ((noisyName, expectedSubstr) in goldenCases) {
            val matched = matcher.match(noisyName)
            assertNotNull("Expected match for '$noisyName'", matched)
            assertTrue(
                "For '$noisyName': expected modelName containing '$expectedSubstr', got '${matched?.brand} ${matched?.modelName}'",
                matched!!.modelName.contains(expectedSubstr, ignoreCase = true)
            )
            passed++
        }
        assertEquals(goldenCases.size, passed)
    }

    @Test
    fun testLookupLatencyUnderHalfMillisecondAcross2000Lookups() {
        val queries = listOf(
            "LE_WH-1000XM5",
            "Galaxy Buds3 Pro (A1B2)",
            "Bose QC Ultra Headphones",
            "MOMENTUM 4",
            "DT 770 PRO",
            "JBL Tour Pro 3",
            "OnePlus Nord Buds 2r",
            "Arctis Nova Pro Wireless",
            "Audeze Maxwell",
            "FreeBuds 5i"
        )
        // Warmup JVM JIT
        repeat(200) { i -> matcher.match(queries[i % queries.size]) }

        val iterations = 2000
        val startNs = System.nanoTime()
        repeat(iterations) { i ->
            val m = matcher.match(queries[i % queries.size])
            assertNotNull(m)
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val avgMs = elapsedMs / iterations
        println("HeadphoneMatcher benchmark: $iterations lookups in %.2f ms (avg %.4f ms/lookup)".format(elapsedMs, avgMs))
        assertTrue("Expected avg lookup < 0.5 ms, got $avgMs ms", avgMs < 0.5)
    }
}
