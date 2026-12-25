package tw.taichung.trafficreport.data.model

object TaichungDistricts {
    val ALL: List<String> = listOf(
        "中區", "東區", "南區", "西區", "北區",
        "北屯區", "西屯區", "南屯區",
        "太平區", "大里區", "霧峰區", "烏日區",
        "豐原區", "后里區", "石岡區", "東勢區", "和平區", "新社區",
        "潭子區", "大雅區", "神岡區",
        "大肚區", "沙鹿區", "龍井區", "梧棲區", "清水區", "大甲區", "外埔區", "大安區"
    )

    val POSTAL_TO_DISTRICT: Map<String, String> = mapOf(
        "400" to "中區", "401" to "東區", "402" to "南區", "403" to "西區", "404" to "北區",
        "406" to "北屯區", "407" to "西屯區", "408" to "南屯區",
        "411" to "太平區", "412" to "大里區", "413" to "霧峰區", "414" to "烏日區",
        "420" to "豐原區", "421" to "后里區", "422" to "石岡區", "423" to "東勢區",
        "424" to "和平區", "426" to "新社區", "427" to "潭子區", "428" to "大雅區",
        "429" to "神岡區", "432" to "大肚區", "433" to "沙鹿區", "434" to "龍井區",
        "435" to "梧棲區", "436" to "清水區", "437" to "大甲區", "438" to "外埔區",
        "439" to "大安區"
    )

    // Bounding box roughly covering Taichung City (including Heping mountain area)
    const val MIN_LAT = 23.99
    const val MAX_LAT = 24.46
    const val MIN_LON = 120.45
    const val MAX_LON = 121.46

    fun isRoughlyInTaichung(lat: Double, lon: Double): Boolean {
        return lat in MIN_LAT..MAX_LAT && lon in MIN_LON..MAX_LON
    }

    fun normalizeDistrict(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().replace("台", "臺")
        ALL.firstOrNull { cleaned == it }?.let { return it }
        ALL.firstOrNull { cleaned.contains(it) }?.let { return it }
        val withoutCity = cleaned.removePrefix("臺中市").trim()
        ALL.firstOrNull { withoutCity == it || withoutCity.startsWith(it) }?.let { return it }
        // Match without 區 suffix if unambiguously a Taichung district
        ALL.firstOrNull { withoutCity == it.removeSuffix("區") }?.let { return it }
        return null
    }
}
