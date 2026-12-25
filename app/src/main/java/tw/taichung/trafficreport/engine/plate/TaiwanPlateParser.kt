package tw.taichung.trafficreport.engine.plate

import tw.taichung.trafficreport.data.model.PlateCandidate
import tw.taichung.trafficreport.data.model.VehicleType

/**
 * Recognizes, corrects OCR confusions, validates, and classifies Taiwan license plates.
 * Supports:
 * - New 7-char passenger cars & heavy motorcycles: ABC-1234 (3 letters + 4 digits)
 * - Legacy 6-char passenger cars: AB-1234, 1234-AB
 * - Ordinary / light motorcycles: ABC-123, 123-ABC, AB1-234
 * - Large heavy motorcycles (yellow/red): LA-123, LAA-1234
 * - Micro electric two-wheelers: AA12345 (2 letters + 5 digits)
 */
object TaiwanPlateParser {

    private val OVERLAY_BLACKLIST = setOf(
        "KMH", "MPH", "GPS", "FPS", "HDR", "WDR", "MIO", "DOD", "REC",
        "MP4", "MOV", "AVI", "UTC", "GMT", "FHD", "UHD", "CAM", "CAR",
        "VIOFO", "GARMIN", "NEXTBASE", "POLAROID", "MASIGO", "70MAI",
        "SPEED", "DATE", "TIME", "FRONT", "REAR"
    )

    private val LETTER_CORRECTIONS = mapOf(
        '0' to 'O',
        '1' to 'I',
        '2' to 'Z',
        '5' to 'S',
        '6' to 'G',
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
        val mask1: String, // 'L' = letter, 'D' = digit, 'X' = alnum
        val mask2: String,
        val baseConfidence: Float,
        val allowNewPlateNoIO: Boolean = true
    )

    private val PATTERNS = listOf(
        // Most common modern Taiwan car & white-plate moto (ABC-1234)
        PatternSpec("NEW_3L_4D", "LLL", "DDDD", 0.95f, allowNewPlateNoIO = true),
        // Modern motorcycle / legacy moto (ABC-123, 123-ABC)
        PatternSpec("MOTO_3L_3D", "LLL", "DDD", 0.88f, allowNewPlateNoIO = false),
        PatternSpec("MOTO_3D_3L", "DDD", "LLL", 0.86f, allowNewPlateNoIO = false),
        // Legacy passenger car (AB-1234, 1234-AB)
        PatternSpec("LEGACY_2L_4D", "LL", "DDDD", 0.87f, allowNewPlateNoIO = false),
        PatternSpec("LEGACY_4D_2L", "DDDD", "LL", 0.85f, allowNewPlateNoIO = false),
        // Large heavy motorcycle (LA-123)
        PatternSpec("HEAVY_MOTO_2L_3D", "LL", "DDD", 0.80f, allowNewPlateNoIO = false),
        // Mixed motorcycle (AB1-234 or A1B-234)
        PatternSpec("MOTO_2L1D_3D", "LLD", "DDD", 0.78f, allowNewPlateNoIO = false),
        // Micro electric two-wheeler (AA-12345 / AA12345)
        PatternSpec("MICRO_EV_2L_5D", "LL", "DDDDD", 0.82f, allowNewPlateNoIO = false)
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

        // Split into lines and also test sliding token pairs (in case OCR split "ABC" and "1234")
        val lines = ocrText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val rawChunks = LinkedHashSet<String>()
        for (line in lines) {
            // Skip lines that obviously look like timestamps or GPS overlays
            if (looksLikeTimestampOrGpsLine(line)) continue
            rawChunks += line
            // Extract alphanumeric/hyphen tokens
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

        // Deduplicate by fullPlate keeping highest confidence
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
        if (OVERLAY_BLACKLIST.any { word ->
                compact == word ||
                    compact.startsWith(word) ||
                    compact.endsWith(word)
            }
        ) {
            return null
        }

        // Reject obvious GPS/speed strings like N241623, E120640, 1080P60
        if (Regex("""^[NS]\d{4,6}$""").matches(compact)) return null
        if (Regex("""^[EW]\d{5,7}$""").matches(compact)) return null
        if (Regex("""^(?:720|1080|1440|2160)P\d{0,2}$""").matches(compact)) return null

        val hasExplicitHyphen = upper.contains('-')
        val hyphenParts = if (hasExplicitHyphen) upper.split('-').filter { it.isNotEmpty() } else emptyList()
        if (hyphenParts.any { it in OVERLAY_BLACKLIST }) return null

        var best: PlateCandidate? = null

        for (spec in PATTERNS) {
            val expectedLen = spec.mask1.length + spec.mask2.length
            if (compact.length != expectedLen) continue

            // If explicit hyphen cleanly splits into 2 parts, honor its split lengths
            val splitMatchesHyphen = hyphenParts.size == 2 &&
                hyphenParts[0].length == spec.mask1.length &&
                hyphenParts[1].length == spec.mask2.length
            if (hyphenParts.size == 2 && !splitMatchesHyphen) continue

            val rawP1 = if (splitMatchesHyphen) hyphenParts[0] else compact.substring(0, spec.mask1.length)
            val rawP2 = if (splitMatchesHyphen) hyphenParts[1] else compact.substring(spec.mask1.length)

            val (fixedP1, edits1) = fitMask(rawP1, spec.mask1, spec.allowNewPlateNoIO) ?: continue
            val (fixedP2, edits2) = fitMask(rawP2, spec.mask2, spec.allowNewPlateNoIO) ?: continue

            val totalEdits = edits1 + edits2
            // Limit how many OCR substitutions we accept to avoid hallucinating plates from garbage text
            if (totalEdits > 2) continue
            // Reject blacklisted 3-letter words in part1/part2 (e.g., KMH-123, GPS-1234)
            if (fixedP1 in OVERLAY_BLACKLIST || fixedP2 in OVERLAY_BLACKLIST) continue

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
                            LETTER_CORRECTIONS[ch] ?: return null
                        }
                    }
                    if (disallowIO && (resolved == 'I' || resolved == 'O')) {
                        // On new 7-char plates, I & O are disallowed by Taiwan MOTC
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
     * Note: Taiwan uses ABC-1234 for both cars (A/B/C/E/R...) and motorcycles (M/N/P...),
     * so this is a smart default that the user can override with one tap.
     */
    fun inferVehicleType(part1: String, part2: String): VehicleType {
        val p1 = part1.uppercase()
        val p2 = part2.uppercase()
        return when {
            p1.length == 2 && p2.length == 5 -> VehicleType.MICRO_ELECTRIC_TWO_WHEELER
            p1.length == 2 && p2.length == 3 && p1.startsWith("L") -> VehicleType.LARGE_HEAVY_MOTORCYCLE
            p1.length == 3 && p2.length == 4 -> when {
                p1.startsWith("L") -> VehicleType.LARGE_HEAVY_MOTORCYCLE
                p1.startsWith("TD") || p1.startsWith("T") -> VehicleType.COMMERCIAL_CAR
                p1.startsWith("K") || p1.startsWith("FA") -> VehicleType.TRUCK_OR_BUS
                p1.startsWith("M") || p1.startsWith("N") || p1.startsWith("P") -> VehicleType.ORDINARY_HEAVY_MOTORCYCLE
                p1.startsWith("Q") -> VehicleType.LIGHT_MOTORCYCLE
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
