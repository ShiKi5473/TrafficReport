package tw.taichung.trafficreport.engine.plate

import tw.taichung.trafficreport.data.model.PlateCandidate
import tw.taichung.trafficreport.data.model.VehicleType

/**
 * Recognizes, corrects OCR confusions, validates, and classifies Taiwan license plates.
 * Supports:
 * - New 7-char passenger cars, electric vehicles & white/red/yellow heavy motorcycles: ABC-1234
 * - Legacy 6-char passenger cars: AB-1234, 1234-AB, 2A-1234, 1234-K8
 * - Ordinary / light motorcycles: ABC-123, 123-ABC, AB1-234, A1B-234
 * - Large heavy motorcycles (yellow/red): LA-123, LAA-1234
 * - Commercial / Bus 5-char: 123-FA
 * - Micro electric two-wheelers: AA-12345 / AA12345
 */
object TaiwanPlateParser {

    // Brand names & unambiguous non-plate strings (never real Taiwan plate prefixes)
    private val BRAND_BLACKLIST = setOf(
        "MIO", "DOD", "VIOFO", "GARMIN", "NEXTBASE", "POLAROID", "MASIGO", "70MAI",
        "SPEED", "DATE", "TIME", "FRONT", "REAR", "STOP", "SLOW", "EXIT"
    )

    // Overlay telemetry tokens rejected when appearing without valid plate digit structure
    // or as unit suffixes (e.g. "60KMH", "30FPS", "GPS")
    private val TELEMETRY_UNIT_REGEX = Regex(
        """^(?:\d{1,3}(?:KMH|MPH|FPS|KPH)|(?:720|1080|1440|2160)P\d{0,2}|[NS]\d{4,7}|[EW]\d{5,8}|(?:KMH|GPS|MPH|FPS|HDR|WDR|UTC|GMT)\d{0,3})$"""
    )

    private val LETTER_CORRECTIONS_ALLOW_IO = mapOf(
        '0' to 'O',
        '1' to 'I',
        '2' to 'Z',
        '4' to 'A',
        '5' to 'S',
        '6' to 'G',
        '7' to 'T',
        '8' to 'B'
    )

    private val LETTER_CORRECTIONS_NO_IO = mapOf(
        '0' to 'D',
        '1' to 'L',
        '2' to 'Z',
        '4' to 'A',
        '5' to 'S',
        '6' to 'G',
        '7' to 'T',
        '8' to 'B'
    )

    private val DIGIT_CORRECTIONS = mapOf(
        'O' to '0', 'Q' to '0', 'D' to '0',
        'I' to '1', 'L' to '1', '|' to '1',
        'Z' to '2',
        'A' to '4',
        'S' to '5',
        'G' to '6',
        'T' to '7',
        'B' to '8'
    )

    private data class PatternSpec(
        val name: String,
        val mask1: String, // 'L' = letter, 'D' = digit
        val mask2: String,
        val baseConfidence: Float,
        val disallowIO: Boolean = false
    )

    private val PATTERNS = listOf(
        // Most common modern Taiwan car & white-plate moto (ABC-1234)
        PatternSpec("NEW_3L_4D", "LLL", "DDDD", 0.95f, disallowIO = true),
        // Modern motorcycle / legacy moto (ABC-123, 123-ABC)
        PatternSpec("MOTO_3L_3D", "LLL", "DDD", 0.88f),
        PatternSpec("MOTO_3D_3L", "DDD", "LLL", 0.86f),
        // Legacy passenger car (AB-1234, 1234-AB)
        PatternSpec("LEGACY_2L_4D", "LL", "DDDD", 0.87f),
        PatternSpec("LEGACY_4D_2L", "DDDD", "LL", 0.85f),
        // Legacy mixed alphanumeric passenger cars (2A-1234, A2-1234, 1234-K8, 1234-8K)
        PatternSpec("LEGACY_DL_4D", "DL", "DDDD", 0.81f),
        PatternSpec("LEGACY_LD_4D", "LD", "DDDD", 0.81f),
        PatternSpec("LEGACY_4D_LD", "DDDD", "LD", 0.80f),
        PatternSpec("LEGACY_4D_DL", "DDDD", "DL", 0.80f),
        // Large heavy motorcycle (LA-123) & commercial bus (123-FA)
        PatternSpec("HEAVY_MOTO_2L_3D", "LL", "DDD", 0.80f),
        PatternSpec("COMMERCIAL_3D_2L", "DDD", "LL", 0.79f),
        // Mixed motorcycle (AB1-234, A1B-234)
        PatternSpec("MOTO_2L1D_3D", "LLD", "DDD", 0.78f),
        PatternSpec("MOTO_LDL_3D", "LDL", "DDD", 0.78f),
        // Micro electric two-wheeler (AA-12345 / AA12345)
        PatternSpec("MICRO_EV_2L_5D", "LL", "DDDDD", 0.82f)
    )

    /**
     * Extracts all plausible Taiwan license plate candidates from raw OCR text.
     */
    fun extractCandidates(
        ocrText: String,
        frameTimeMs: Long = 0L,
        cropPreviewPath: String? = null
    ): List<PlateCandidate> {
        if (ocrText.isBlank()) return emptyList()
        val candidates = mutableListOf<PlateCandidate>()

        val lines = ocrText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val rawChunks = LinkedHashSet<String>()
        for (line in lines) {
            if (looksLikeTimestampOrGpsLine(line)) continue
            rawChunks += line
            val tokens = Regex("""[A-Za-z0-9\-·•.]{2,10}""").findAll(line).map { it.value }.toList()
            for (i in tokens.indices) {
                rawChunks += tokens[i]
                if (i + 1 < tokens.size) {
                    rawChunks += "${tokens[i]}-${tokens[i + 1]}"
                }
            }
        }

        for (chunk in rawChunks) {
            parseSingleCandidate(chunk, frameTimeMs, cropPreviewPath)?.let { candidates += it }
        }

        return candidates
            .groupBy { it.fullPlate }
            .values
            .map { group -> group.maxBy { it.confidence } }
            .sortedByDescending { it.confidence }
    }

    fun parseSingleCandidate(
        raw: String,
        frameTimeMs: Long = 0L,
        cropPreviewPath: String? = null
    ): PlateCandidate? {
        val upper = raw.uppercase()
            .replace('—', '-')
            .replace('–', '-')
            .replace('·', '-')
            .replace('•', '-')
            .replace('.', '-')
            .replace(' ', '-')
            .replace(Regex("""[^A-Z0-9\-]"""), "")
            .replace(Regex("""-+"""), "-")
            .trim('-')

        if (upper.length < 5 || upper.length > 9) return null
        val compact = upper.replace("-", "")
        if (compact.length < 5 || compact.length > 7) return null

        // Reject pure numbers (timestamps, speeds, years) or pure letters (brand names)
        if (compact.all { it.isDigit() } || compact.all { it.isLetter() }) return null
        if (TELEMETRY_UNIT_REGEX.matches(compact)) return null
        if (BRAND_BLACKLIST.any { word -> compact == word || compact.startsWith(word) }) return null

        val hasExplicitHyphen = upper.contains('-')
        val hyphenParts = if (hasExplicitHyphen) upper.split('-').filter { it.isNotEmpty() } else emptyList()
        if (hyphenParts.any { it in BRAND_BLACKLIST }) return null

        // Reject obvious dashcam overlay labels like "KMH-123" (3-digit speed telemetry)
        if (hyphenParts.size == 2 && hyphenParts[0] in setOf("KMH", "MPH", "FPS", "GPS", "HDR", "WDR", "UTC", "GMT") && hyphenParts[1].length <= 3) {
            return null
        }

        var best: PlateCandidate? = null

        for (spec in PATTERNS) {
            val expectedLen = spec.mask1.length + spec.mask2.length
            if (compact.length != expectedLen) continue

            val splitMatchesHyphen = hyphenParts.size == 2 &&
                hyphenParts[0].length == spec.mask1.length &&
                hyphenParts[1].length == spec.mask2.length
            if (hyphenParts.size == 2 && !splitMatchesHyphen) continue

            val rawP1 = if (splitMatchesHyphen) hyphenParts[0] else compact.substring(0, spec.mask1.length)
            val rawP2 = if (splitMatchesHyphen) hyphenParts[1] else compact.substring(spec.mask1.length)

            val (fixedP1, edits1) = fitMask(rawP1, spec.mask1, spec.disallowIO) ?: continue
            val (fixedP2, edits2) = fitMask(rawP2, spec.mask2, spec.disallowIO) ?: continue

            val totalEdits = edits1 + edits2
            if (totalEdits > 2) continue
            if (fixedP1 in BRAND_BLACKLIST || fixedP2 in BRAND_BLACKLIST) continue

            var score = spec.baseConfidence - (totalEdits * 0.12f)
            if (splitMatchesHyphen) score += 0.04f
            if (!hasExplicitHyphen) score -= 0.03f
            score = score.coerceIn(0.20f, 0.99f)

            val full = "$fixedP1-$fixedP2"
            val candidate = PlateCandidate(
                fullPlate = full,
                part1 = fixedP1,
                part2 = fixedP2,
                inferredVehicleType = inferVehicleType(fixedP1, fixedP2),
                confidence = score,
                frameTimeMs = frameTimeMs,
                rawOcrText = raw.trim(),
                cropPreviewPath = cropPreviewPath
            )

            if (best == null || candidate.confidence > best.confidence) {
                best = candidate
            }
        }

        return best
    }

    private fun fitMask(
        input: String,
        mask: String,
        disallowIO: Boolean
    ): Pair<String, Int>? {
        if (input.length != mask.length) return null
        val letterMap = if (disallowIO) LETTER_CORRECTIONS_NO_IO else LETTER_CORRECTIONS_ALLOW_IO
        val sb = StringBuilder(mask.length)
        var edits = 0
        for (i in mask.indices) {
            val ch = input[i]
            when (mask[i]) {
                'L' -> {
                    val resolved = when {
                        ch in 'A'..'Z' -> ch
                        else -> {
                            edits++
                            letterMap[ch] ?: return null
                        }
                    }
                    if (disallowIO && (resolved == 'I' || resolved == 'O')) {
                        return null
                    }
                    sb.append(resolved)
                }
                'D' -> {
                    val resolved = when {
                        ch in '0'..'9' -> ch
                        else -> {
                            edits++
                            DIGIT_CORRECTIONS[ch] ?: return null
                        }
                    }
                    sb.append(resolved)
                }
            }
        }
        return sb.toString() to edits
    }

    private fun looksLikeTimestampOrGpsLine(line: String): Boolean {
        if (Regex("""20[1-3]\d[/.\-]\d{1,2}[/.\-]\d{1,2}""").containsMatchIn(line)) return true
        if (Regex("""\d{2}:\d{2}:\d{2}""").containsMatchIn(line)) return true
        if (Regex("""[NS]\s*2[1-6]\.\d+""").containsMatchIn(line)) return true
        if (Regex("""[EW]\s*12[0-2]\.\d+""").containsMatchIn(line)) return true
        return false
    }

    /**
     * Infers likely Taiwan VehicleType from plate pattern & prefix rules.
     */
    fun inferVehicleType(part1: String, part2: String): VehicleType {
        val p1 = part1.uppercase()
        val p2 = part2.uppercase()
        return when {
            p1.length == 2 && p2.length == 5 -> VehicleType.MICRO_ELECTRIC_TWO_WHEELER
            p1.length == 2 && p2.length == 3 && p1.startsWith("L") -> VehicleType.LARGE_HEAVY_MOTORCYCLE
            p1.length == 3 && p2.length == 2 -> VehicleType.TRUCK_OR_BUS
            p1.length == 3 && p2.length == 4 -> when {
                p1.startsWith("L") -> VehicleType.LARGE_HEAVY_MOTORCYCLE
                p1.startsWith("TD") || p1.startsWith("T") -> VehicleType.COMMERCIAL_CAR
                p1.startsWith("K") || p1.startsWith("FA") -> VehicleType.TRUCK_OR_BUS
                p1.startsWith("EM") || p1.startsWith("EP") || p1.startsWith("EW") -> VehicleType.ORDINARY_HEAVY_MOTORCYCLE
                p1.startsWith("EQ") || p1.startsWith("Q") -> VehicleType.LIGHT_MOTORCYCLE
                p1.startsWith("M") || p1.startsWith("N") || p1.startsWith("P") -> VehicleType.ORDINARY_HEAVY_MOTORCYCLE
                else -> VehicleType.PASSENGER_CAR
            }
            (p1.length == 3 && p2.length == 3) -> VehicleType.ORDINARY_HEAVY_MOTORCYCLE
            (p1.length == 2 && p2.length == 4) || (p1.length == 4 && p2.length == 2) -> VehicleType.PASSENGER_CAR
            else -> VehicleType.PASSENGER_CAR
        }
    }

    fun splitPlate(rawPlate: String): Pair<String, String> {
        val candidate = parseSingleCandidate(rawPlate)
        if (candidate != null) return candidate.part1 to candidate.part2
        val cleaned = rawPlate.trim().uppercase().replace(" ", "")
        if (cleaned.contains('-')) {
            val parts = cleaned.split('-', limit = 2)
            return parts[0] to parts[1]
        }
        return cleaned to ""
    }
}
