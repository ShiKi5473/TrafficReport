package tw.taichung.trafficreport.engine.portal

import java.text.Normalizer

/** One dropdown option of the portal form. [value] keeps its JSON type: the portal compares with `===`. */
data class PortalOption(val text: String, val value: Any)

/** Finds the portal's dropdown options that correspond to what the app knows. Pure functions. */
object PortalFormMatcher {

    private val LAW_CODE_REGEX = Regex("""^(?:\[[^\]]*])?\s*(\d+(?:之\d+)?(?:-\d+)*)""")
    private val ARABIC_SECTION_REGEX = Regex("""(\d{1,2})段""")
    private val ROAD_SUFFIX_REGEX = Regex("""[一二三四五六七八九十]+段|快速公路""")
    private val EXPRESSWAY_NUMBER_REGEX = Regex("""臺(?:61|62|64|65|66|68|72|74|76|78|82|84|86|88)線""")
    private const val DIGITS = "零一二三四五六七八九"

    fun isExpresswayRoad(road: String): Boolean {
        val normalized = Normalizer.normalize(road, Normalizer.Form.NFKC)
            .replace(Regex("""\s+"""), "")
            .replace('台', '臺')
        return "快速公路" in normalized || "國道" in normalized || EXPRESSWAY_NUMBER_REGEX.containsMatchIn(normalized)
    }

    fun matchDistrict(options: List<PortalOption>, district: String): PortalOption? =
        options.firstOrNull { it.value != "" && it.text == district.trim() }

    /**
     * Portal roads read "西屯區河南路四段". Accepts 台/臺 and "河南路4段"; a road given without its section
     * (or "台74線" for "臺74線快速公路") matches only when exactly one option fits, never by guessing.
     */
    fun matchRoad(options: List<PortalOption>, district: String, road: String): PortalOption? {
        val target = normalizeRoad(road, district)
        if (target.isEmpty()) return null
        val named = options.filter { it.value != "" }.map { it to normalizeRoad(it.text, district) }
        return (
            named.firstOrNull { (_, name) -> name == target }
                ?: named.filter { (_, name) ->
                    name.startsWith(target) && ROAD_SUFFIX_REGEX.matches(name.removePrefix(target))
                }.singleOrNull()
            )?.first
    }

    /** Options whose article number (e.g. "48-1-4") is one of [codes], in the order of [codes]. */
    fun matchLaws(options: List<PortalOption>, codes: List<String>): List<PortalOption> =
        codes.flatMap { code -> options.filter { lawCode(it.text) == code } }

    internal fun lawCode(text: String): String? = LAW_CODE_REGEX.find(text)?.groupValues?.get(1)

    internal fun normalizeRoad(road: String, district: String): String =
        Normalizer.normalize(road, Normalizer.Form.NFKC)
            .replace(Regex("""\s+"""), "")
            .replace('台', '臺')
            .removePrefix("臺中市")
            .removePrefix(district)
            .replace(ARABIC_SECTION_REGEX) { "${toChineseNumber(it.groupValues[1].toInt())}段" }

    private fun toChineseNumber(n: Int): String = when {
        n < 10 -> DIGITS[n].toString()
        else -> buildString {
            if (n >= 20) append(DIGITS[n / 10])
            append('十')
            if (n % 10 != 0) append(DIGITS[n % 10])
        }
    }
}
