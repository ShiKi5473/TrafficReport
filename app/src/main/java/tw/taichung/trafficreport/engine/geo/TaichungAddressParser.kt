package tw.taichung.trafficreport.engine.geo

import tw.taichung.trafficreport.data.model.StructuredTaichungAddress
import tw.taichung.trafficreport.data.model.TaichungDistricts

/**
 * Parses raw Taiwan / Taichung address strings (from Android Geocoder, OSM Nominatim, or Google Maps)
 * into the exact structured fields required by the Taichung Police traffic reporting portal:
 * 行政區, 路段, 公里, 巷, 弄, 號, 之, 交叉路口, 地點備註.
 */
object TaichungAddressParser {

    // Match leading country prefix without stripping "臺灣" from "臺灣大道"
    private val LEADING_COUNTRY_POSTAL_REGEX = Regex("""^(?:(?:台灣|臺灣)(?!大道)\s*)?(\d{3,6})?\s*""")
    private val KILOMETER_REGEX = Regex("""(\d+(?:\.\d+)?)\s*(?:公里|K|KM)""", RegexOption.IGNORE_CASE)
    private val HIGHWAY_ROAD_REGEX = Regex("""((?:台|臺)\d{1,2}[甲乙丙丁]?線|國道[一二三四五六七八九十\d]+號)""")
    // Non-greedy road match that never swallows house numbers/lanes/alleys
    private val ROAD_REGEX = Regex(
        """([^\s\d號巷弄樓之,，、]{1,10}?(?:大道|路|街|線)(?:[一二三四五六七八九十\d]+段)?)"""
    )
    private val LANE_REGEX = Regex("""(\d+)\s*巷""")
    private val ALLEY_REGEX = Regex("""(\d+)\s*弄""")
    // Supports both "256之1號" / "256-1號" and "256號之1"
    private val NUMBER_REGEX = Regex("""(\d+)(?:\s*[-之]\s*(\d+))?\s*號(?:\s*之\s*(\d+))?""")
    private val CROSS_ROAD_REGEX = Regex(
        """(?:與|及|\/|＆|&)\s*([^\s\d號巷弄]{2,10}?(?:大道|路|街)(?:[一二三四五六七八九十\d]+段)?)\s*(?:路口|交[叉岔]口|口)?"""
    )
    private val OTHER_CITY_REGEX = Regex(
        """([台臺]北市|新北市|桃園市|[台臺]南市|高雄市|基隆市|新竹市|嘉義市|新竹縣|苗栗縣|彰化縣|南投縣|雲林縣|嘉義縣|屏東縣|宜蘭縣|花蓮縣|[台臺]東縣|澎湖縣|金門縣|連江縣)"""
    )

    // Sort districts longest-first so "西屯區" matches before "西區" and avoids POI false hits
    private val DISTRICTS_BY_LENGTH = TaichungDistricts.ALL.sortedByDescending { it.length }

    fun parse(
        rawAddress: String,
        lat: Double? = null,
        lon: Double? = null,
        fallbackDistrict: String? = null,
        fallbackCrossRoad: String? = null
    ): StructuredTaichungAddress {
        val normalized = rawAddress
            .trim()
            .replace("台灣大道", "臺灣大道")
            .replace("台中市", "臺中市")
            .replace("台中縣", "臺中市")

        val otherCityMatch = OTHER_CITY_REGEX.find(normalized)
        val inTaichungByText = normalized.contains("臺中市") || otherCityMatch == null
        val inTaichungByCoord = if (lat != null && lon != null) {
            TaichungDistricts.isRoughlyInTaichung(lat, lon)
        } else {
            true
        }

        // Only match postal code at the very start of the address (never inside "401號")
        val leadingMatch = LEADING_COUNTRY_POSTAL_REGEX.find(normalized)
        val leadingPostal = leadingMatch?.groupValues?.getOrNull(1)?.take(3).orEmpty()
        val districtFromPostal = TaichungDistricts.POSTAL_TO_DISTRICT[leadingPostal]

        // Prefer matching district after "臺中市" if present so POIs like "臺中區監理所" don't collide
        val searchAreaForDistrict = if (normalized.contains("臺中市")) {
            normalized.substringAfter("臺中市")
        } else {
            normalized
        }
        val district = DISTRICTS_BY_LENGTH.firstOrNull { searchAreaForDistrict.startsWith(it) }
            ?: DISTRICTS_BY_LENGTH.firstOrNull { searchAreaForDistrict.contains(it) && !searchAreaForDistrict.contains("臺中區監理") }
            ?: TaichungDistricts.normalizeDistrict(fallbackDistrict)
            ?: districtFromPostal
            ?: ""

        var remainder = normalized
            .replace(LEADING_COUNTRY_POSTAL_REGEX, "")
            .replace(Regex("""^\d{3,6}\s*"""), "")
            .replace(Regex("""^(?:台灣|臺灣)(?!大道)\s*"""), "")
            .replace(Regex("""^臺中市\s*"""), "")
            .trim()

        if (district.isNotBlank() && remainder.startsWith(district)) {
            remainder = remainder.removePrefix(district).trim()
        } else if (district.isNotBlank() && remainder.contains(district)) {
            remainder = remainder.substringAfter(district).trim()
        }
        // Strip neighborhood / village (e.g., 惠來里, 逢甲里)
        remainder = remainder.replace(Regex("""^[\u4e00-\u9fa5]{1,4}[里村](?:\d+鄰)?"""), "").trim()

        // Extract crossroad if present
        var crossRoad = fallbackCrossRoad?.trim().orEmpty()
        CROSS_ROAD_REGEX.find(remainder)?.let { m ->
            if (crossRoad.isBlank()) crossRoad = m.groupValues[1]
            remainder = remainder.removeRange(m.range).trim()
        }

        val kilometer = KILOMETER_REGEX.find(remainder)?.groupValues?.getOrNull(1).orEmpty()

        val road = HIGHWAY_ROAD_REGEX.find(remainder)?.groupValues?.getOrNull(1)
            ?: ROAD_REGEX.find(remainder)?.groupValues?.getOrNull(1)
            ?: ""

        val afterRoad = if (road.isNotBlank() && remainder.contains(road)) {
            remainder.substringAfter(road)
        } else {
            remainder
        }

        val lane = LANE_REGEX.find(afterRoad)?.groupValues?.getOrNull(1).orEmpty()
        val alley = ALLEY_REGEX.find(afterRoad)?.groupValues?.getOrNull(1).orEmpty()
        val numMatch = NUMBER_REGEX.find(afterRoad)
        val number = numMatch?.groupValues?.getOrNull(1).orEmpty()
        val subNumber = numMatch?.groupValues?.getOrNull(2).orEmpty()
            .ifBlank { numMatch?.groupValues?.getOrNull(3).orEmpty() }

        val hasSpecificDetail = lane.isNotBlank() || alley.isNotBlank() ||
            number.isNotBlank() || kilometer.isNotBlank() || crossRoad.isNotBlank()

        val locationNote = if (!hasSpecificDetail && lat != null && lon != null) {
            "GPS 約 %.5f, %.5f 附近（請確認門牌或路口）".format(lat, lon)
        } else {
            ""
        }

        val isInTaichung = inTaichungByText && inTaichungByCoord &&
            (district.isNotBlank() || otherCityMatch == null)

        return StructuredTaichungAddress(
            district = district,
            road = road,
            lane = lane,
            alley = alley,
            number = number,
            subNumber = subNumber,
            kilometer = kilometer,
            crossRoad = crossRoad,
            locationNote = locationNote,
            rawFormattedAddress = rawAddress.trim(),
            isInTaichung = isInTaichung
        )
    }
}
