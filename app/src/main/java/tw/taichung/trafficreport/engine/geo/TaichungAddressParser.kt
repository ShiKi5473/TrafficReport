package tw.taichung.trafficreport.engine.geo

import tw.taichung.trafficreport.data.model.StructuredTaichungAddress
import tw.taichung.trafficreport.data.model.TaichungDistricts

/**
 * Parses raw Taiwan / Taichung address strings (from Android Geocoder, OSM Nominatim, or Google Maps)
 * into the exact structured fields required by the Taichung Police traffic reporting portal:
 * 行政區, 路段, 公里, 巷, 弄, 號, 之, 交叉路口, 地點備註.
 */
object TaichungAddressParser {

    private val POSTAL_PREFIX_REGEX = Regex("""^(?:台灣|臺灣)?\s*(\d{3,6})?\s*""")
    private val KILOMETER_REGEX = Regex("""(\d+(?:\.\d+)?)\s*(?:公里|K|KM)""", RegexOption.IGNORE_CASE)
    private val HIGHWAY_ROAD_REGEX = Regex("""((?:台|臺)\d{1,2}[甲乙丙丁]?線|國道[一二三四五六七八九十\d]+號)""")
    private val ROAD_REGEX = Regex(
        """([\u4e00-\u9fa5A-Za-z0-9]{1,12}(?:大道|路|街|段|線)(?:[一二三四五六七八九十\d]+段)?)"""
    )
    private val LANE_REGEX = Regex("""(\d+)\s*巷""")
    private val ALLEY_REGEX = Regex("""(\d+)\s*弄""")
    private val NUMBER_REGEX = Regex("""(\d+)(?:\s*[-之]\s*(\d+))?\s*號""")
    private val CROSS_ROAD_REGEX = Regex("""(?:與|及|\/|＆|&)\s*([\u4e00-\u9fa5A-Za-z0-9]{2,12}(?:大道|路|街)(?:[一二三四五六七八九十\d]+段)?)\s*(?:路口|交[叉岔]口|口)?""")

    fun parse(
        rawAddress: String,
        lat: Double? = null,
        lon: Double? = null,
        fallbackDistrict: String? = null,
        fallbackCrossRoad: String? = null
    ): StructuredTaichungAddress {
        val normalized = rawAddress
            .trim()
            .replace("台灣", "臺灣")
            .replace("台中市", "臺中市")
            .replace("台中縣", "臺中市")
            .replace("台灣大道", "臺灣大道")

        // Check whether explicitly another city/county
        val otherCityMatch = Regex("""(臺北市|新北市|桃園市|臺南市|高雄市|基隆市|新竹市|嘉義市|新竹縣|苗栗縣|彰化縣|南投縣|雲林縣|嘉義縣|屏東縣|宜蘭縣|花蓮縣|臺東縣|澎湖縣|金門縣|連江縣)""")
            .find(normalized)
        val inTaichungByText = normalized.contains("臺中市") || otherCityMatch == null
        val inTaichungByCoord = if (lat != null && lon != null) {
            TaichungDistricts.isRoughlyInTaichung(lat, lon)
        } else {
            true
        }

        // Extract postal code if present
        val postalMatch = Regex("""(?<!\d)(4\d{2})\d{0,3}(?!\d)""").find(normalized)
        val districtFromPostal = postalMatch?.groupValues?.getOrNull(1)?.let {
            TaichungDistricts.POSTAL_TO_DISTRICT[it]
        }

        // Extract Taichung district
        var district = TaichungDistricts.ALL.firstOrNull { normalized.contains(it) }
            ?: TaichungDistricts.normalizeDistrict(fallbackDistrict)
            ?: districtFromPostal
            ?: ""

        // Strip leading country/postal/city prefix ONLY (never strip "臺灣" inside "臺灣大道"!)
        var remainder = normalized
            .replace(POSTAL_PREFIX_REGEX, "")
            .replace(Regex("""^\d{3,6}\s*"""), "")
            .replace(Regex("""^臺灣\s*(?!大道)"""), "")
            .replace(Regex("""^臺中市\s*"""), "")
            .trim()

        if (district.isNotBlank() && remainder.contains(district)) {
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

        // Extract kilometer marker (e.g., 台74線 14.5K)
        val kilometer = KILOMETER_REGEX.find(remainder)?.groupValues?.getOrNull(1).orEmpty()

        // Extract road name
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

        // If no house number / lane / km / crossroad was extracted, put a helpful note for Taichung validation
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
