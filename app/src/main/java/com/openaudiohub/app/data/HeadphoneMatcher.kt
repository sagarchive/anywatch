package com.openaudiohub.app.data

/**
 * Pre-indexed, digit-aware fuzzy matcher for real-world noisy Bluetooth & USB device names.
 *
 * Pure JVM (no Android Context required) for deterministic unit testing and < 0.5 ms/lookup.
 * Handles:
 *  - `LE_`, `LE-`, `BLE_`, `BT_` prefixes
 *  - MAC / random hex suffixes like `(A1B2)`, `[3F:4C]`, `-9A2B`
 *  - Possessive prefixes (`Alex's WH-1000XM5`)
 *  - `QC` <-> `QuietComfort`, `WH1000XM5` <-> `WH-1000XM5`
 *  - Strict generation-number disambiguation (`MOMENTUM 4` vs `MOMENTUM 5`, `XM4` vs `XM5`)
 *  - All expanded grouped-row aliases (`DT 770 PRO`, `DT 880 PRO`, `DT 990 PRO`, etc.)
 */
class HeadphoneMatcher(models: List<HeadphoneModel>) {

    private data class IndexedEntry(
        val model: HeadphoneModel,
        val canonicalBrand: String,
        val normForms: List<String>,
        val compactForms: List<String>,
        val tokenSets: List<Set<String>>,
        val digitSets: List<Set<String>>
    )

    private val exactLookup: MutableMap<String, HeadphoneModel> = HashMap(models.size * 4)
    private val compactLookup: MutableMap<String, HeadphoneModel> = HashMap(models.size * 4)
    private val tokenIndex: MutableMap<String, MutableList<Int>> = HashMap(models.size * 6)
    private val entries: List<IndexedEntry>

    init {
        val list = ArrayList<IndexedEntry>(models.size)
        models.forEachIndexed { idx, m ->
            val brandNorm = normalizeBase(m.brand)
            val brandPrimary = brandNorm.substringBefore(" incl ").trim()
            val rawForms = LinkedHashSet<String>()
            rawForms.add(m.modelName)
            rawForms.add("$brandPrimary ${m.modelName}")
            for (alias in m.aliases) {
                rawForms.add(alias)
                if (!alias.lowercase().startsWith(brandPrimary.take(4))) {
                    rawForms.add("$brandPrimary $alias")
                }
            }

            val normForms = ArrayList<String>(rawForms.size)
            val compactForms = ArrayList<String>(rawForms.size)
            val tokenSets = ArrayList<Set<String>>(rawForms.size)
            val digitSets = ArrayList<Set<String>>(rawForms.size)

            for (raw in rawForms) {
                val n = normalizeBase(raw)
                if (n.length < 2) continue
                normForms.add(n)
                val compact = n.replace(" ", "")
                compactForms.add(compact)

                // Exact maps prefer shorter/more specific canonical models if duplicate alias appears
                exactLookup.putIfAbsent(n, m)
                if (compact.length >= 4) {
                    compactLookup.putIfAbsent(compact, m)
                }

                val toks = tokenize(n)
                tokenSets.add(toks)
                digitSets.add(extractDigitSignatures(toks))

                for (t in toks) {
                    if (t.length >= 2) {
                        tokenIndex.getOrPut(t) { ArrayList() }.add(idx)
                    }
                }
            }

            list.add(
                IndexedEntry(
                    model = m,
                    canonicalBrand = brandPrimary,
                    normForms = normForms,
                    compactForms = compactForms,
                    tokenSets = tokenSets,
                    digitSets = digitSets
                )
            )
        }
        // Deduplicate posting lists once
        for ((k, v) in tokenIndex) {
            if (v.size > 1) {
                tokenIndex[k] = v.distinct().toMutableList()
            }
        }
        entries = list
    }

    fun match(rawBtName: String): HeadphoneModel? {
        val cleaned = cleanBluetoothNoise(rawBtName)
        if (cleaned.isBlank()) return null

        // Fast path 1: Exact normalized or compact match (O(1))
        exactLookup[cleaned]?.let { return it }
        val compactQuery = cleaned.replace(" ", "")
        if (compactQuery.length >= 4) {
            compactLookup[compactQuery]?.let { return it }
        }

        val queryTokens = tokenize(cleaned)
        if (queryTokens.isEmpty()) return null
        val queryDigits = extractDigitSignatures(queryTokens)

        // Collect candidate indices via inverted token index (fast O(k) instead of O(501))
        val candidateCounts = HashMap<Int, Int>(32)
        for (tok in queryTokens) {
            val posting = tokenIndex[tok] ?: continue
            for (idx in posting) {
                candidateCounts[idx] = (candidateCounts[idx] ?: 0) + 1
            }
        }

        // Fallback for compact glued tokens (e.g. "WH1000XM5" or "GalaxyBuds3Pro")
        val candidateIndices: Collection<Int> = if (candidateCounts.isNotEmpty()) {
            candidateCounts.keys
        } else {
            entries.indices.toList()
        }

        var bestModel: HeadphoneModel? = null
        var bestScore = 0

        for (idx in candidateIndices) {
            val entry = entries[idx]
            val score = scoreEntry(cleaned, compactQuery, queryTokens, queryDigits, entry)
            if (score > bestScore) {
                bestScore = score
                bestModel = entry.model
            }
        }

        return if (bestScore >= 220) bestModel else null
    }

    private fun scoreEntry(
        queryNorm: String,
        queryCompact: String,
        queryTokens: Set<String>,
        queryDigits: Set<String>,
        entry: IndexedEntry
    ): Int {
        var best = 0
        for (i in entry.normForms.indices) {
            val form = entry.normForms[i]
            val compact = entry.compactForms[i]
            val mTokens = entry.tokenSets[i]
            val mDigits = entry.digitSets[i]

            var score = when {
                queryNorm == form || (queryCompact.length >= 4 && queryCompact == compact) ->
                    1200 + form.length
                form.length >= 4 && queryNorm.contains(form) ->
                    850 + form.length * 2 - (queryNorm.length - form.length)
                compact.length >= 5 && queryCompact.contains(compact) ->
                    820 + compact.length * 2 - (queryCompact.length - compact.length)
                queryNorm.length >= 5 && form.contains(queryNorm) ->
                    600 + queryNorm.length
                else -> tokenScore(queryTokens, mTokens)
            }

            if (score <= 0) continue

            // Digit-aware generation enforcement:
            // If both query and candidate form carry generation/numeric signatures,
            // reward exact numeric overlap and heavily penalize conflicting generation digits.
            if (queryDigits.isNotEmpty() && mDigits.isNotEmpty()) {
                val matchedDigits = queryDigits.intersect(mDigits).size
                val mismatchedQueryDigits = (queryDigits - mDigits).size
                val mismatchedModelDigits = (mDigits - queryDigits).size
                if (matchedDigits > 0 && mismatchedQueryDigits == 0 && mismatchedModelDigits == 0) {
                    score += 180
                } else if (mismatchedQueryDigits > 0) {
                    // Crucial: prevents "MOMENTUM 4" matching "MOMENTUM 5", "XM4" matching "XM5"
                    score -= 450 * mismatchedQueryDigits
                } else if (mismatchedModelDigits > 0 && matchedDigits == 0) {
                    score -= 220 * mismatchedModelDigits
                }
            } else if (queryDigits.isNotEmpty() && mDigits.isEmpty()) {
                // Query specifies a generation (e.g. "Buds 3") while candidate has none
                score -= 120
            }

            // Slight bonus for brand token presence
            if (entry.canonicalBrand.isNotEmpty() && queryNorm.contains(entry.canonicalBrand)) {
                score += 45
            }

            if (score > best) best = score
        }
        return best
    }

    private fun tokenScore(qTokens: Set<String>, mTokens: Set<String>): Int {
        if (qTokens.isEmpty() || mTokens.isEmpty()) return 0
        val overlap = qTokens.intersect(mTokens).size
        if (overlap == 0) return 0
        // Single-token match allowed only if the token is a strong model code (length >= 5 with digits)
        if (overlap == 1) {
            val shared = qTokens.intersect(mTokens).first()
            val hasDigit = shared.any { it.isDigit() }
            return if (shared.length >= 5 && hasDigit) 280 + shared.length * 4 else 0
        }
        val precision = (overlap * 100) / qTokens.size
        val recall = (overlap * 100) / mTokens.size
        return overlap * 120 + precision + recall
    }

    companion object {
        private val LE_PREFIX_REGEX = Regex("""^(?:le|ble|bt)[\s_\-]+""", RegexOption.IGNORE_CASE)
        private val POSSESSIVE_REGEX = Regex("""^[a-z0-9]+'s\s+""", RegexOption.IGNORE_CASE)
        private val MAC_PAREN_SUFFIX = Regex("""\s*[\(\[][0-9a-f]{2}(?:[:\-]?[0-9a-f]{2}){1,5}[\)\]]\s*$""", RegexOption.IGNORE_CASE)
        private val MAC_DASH_SUFFIX = Regex("""[\s\-_][0-9a-f]{4,6}$""", RegexOption.IGNORE_CASE)
        private val NON_ALNUM = Regex("""[^a-z0-9 ]""")
        private val MULTI_SPACE = Regex("""\s+""")
        private val ALPHA_NUM_SPLIT = Regex("""([a-z]+)(\d+)""")
        private val QC_TOKEN = Regex("""\bqc\b""")
        private val QC_ATTACHED = Regex("""\bqc(\d+)""")

        fun cleanBluetoothNoise(raw: String): String {
            var s = raw.trim()
            if (s.isEmpty()) return ""
            s = LE_PREFIX_REGEX.replace(s, "")
            s = POSSESSIVE_REGEX.replace(s, "")
            s = MAC_PAREN_SUFFIX.replace(s, "")
            // Only strip trailing hex suffix if preceded by dash/underscore and contains hex letters or >=4 chars
            if (s.length > 8 && Regex("""[\-_][0-9A-Fa-f]{4}$""").containsMatchIn(s)) {
                val tail = s.takeLast(4)
                val isYearOrModel = tail in setOf("1000", "2023", "2024", "2025", "2026")
                if (!isYearOrModel && tail.any { it in 'A'..'F' || it in 'a'..'f' }) {
                    s = MAC_DASH_SUFFIX.replace(s, "")
                }
            }
            var norm = normalizeBase(s)
            // Expand real-world Bose QC -> QuietComfort shorthand
            norm = QC_ATTACHED.replace(norm, "quietcomfort $1")
            norm = QC_TOKEN.replace(norm, "quietcomfort")
            return norm.trim()
        }

        fun normalizeBase(input: String): String =
            input
                .lowercase()
                .replace("æ", "ae")
                .replace("é", "e")
                .replace(NON_ALNUM, " ")
                .replace(MULTI_SPACE, " ")
                .trim()

        private fun tokenize(norm: String): Set<String> {
            val out = LinkedHashSet<String>()
            for (rawTok in norm.split(" ")) {
                if (rawTok.isEmpty()) continue
                out.add(rawTok)
                // Also split glued word+digit tokens like "buds3" -> "buds", "3" or "xm5" -> "xm", "5"
                val m = ALPHA_NUM_SPLIT.matchEntire(rawTok)
                if (m != null) {
                    out.add(m.groupValues[1])
                    out.add(m.groupValues[2])
                }
            }
            return out
        }

        private fun extractDigitSignatures(tokens: Set<String>): Set<String> {
            val digits = LinkedHashSet<String>()
            for (t in tokens) {
                if (t.any { it.isDigit() }) {
                    // Exclude launch years (2020-2029) from generation signatures
                    if (t.length == 4 && (t.startsWith("202") || t.startsWith("201"))) continue
                    digits.add(t)
                }
            }
            return digits
        }
    }
}
