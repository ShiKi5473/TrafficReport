package tw.taichung.trafficreport.data.model

enum class ViolationCategory(val displayName: String) {
    SIGNALS_AND_LANES("燈光與車道"),
    RED_LIGHT_AND_TURNS("號誌與轉彎"),
    PEDESTRIAN_AND_SAFETY("行人與安全"),
    DANGEROUS_DRIVING("危險駕駛"),
    SERIOUS_PARKING("嚴重違停 (開放檢舉)"),
    HIGHWAY_EXPRESSWAY("國道與快速公路")
}

data class ViolationItem(
    val id: String,
    val category: ViolationCategory,
    val title: String,
    val lawArticle: String,
    val shortSummary: String,
    val evidenceTip: String,
    val defaultDescriptionTemplate: String,
    /** 臺中檢舉官網「違規事實」選單的條款編號；多個時由使用者選一個，空的表示官網沒有對應選項。 */
    val portalCodes: List<String>,
    /** 快速公路（如台74線）上可優先讓使用者選用的第33條對應條款編號。 */
    val expresswayPortalCodes: List<String> = emptyList()
)

object ViolationCatalog {
    /**
     * 依據 2024/06/30 施行之《道路交通管理處罰條例》第7條之1 現行開放民眾檢舉之主要項目
     */
    val REPORTABLE_ITEMS: List<ViolationItem> = listOf(
        // 燈光與車道
        ViolationItem(
            id = "art42_turn_signal_lane_change",
            category = ViolationCategory.SIGNALS_AND_LANES,
            title = "變換車道未依規定使用方向燈",
            lawArticle = "道交條例第42條",
            shortSummary = "變換車道前未全程打方向燈",
            evidenceTip = "須清楚拍到違規車輛跨越車道線前後未亮起方向燈，建議保留前後 5~10 秒連續影像。",
            defaultDescriptionTemplate = "該車變換車道時未依規定使用方向燈，全程如檢附影片所示。",
            portalCodes = listOf("42"),
            expresswayPortalCodes = listOf("33-1-6", "33-1-4")
        ),
        ViolationItem(
            id = "art42_turn_signal_turning",
            category = ViolationCategory.SIGNALS_AND_LANES,
            title = "轉彎未依規定使用方向燈",
            lawArticle = "道交條例第42條",
            shortSummary = "左右轉彎未依規定顯示方向燈",
            evidenceTip = "須包含轉彎前至完成轉彎之連續畫面，且清楚呈現車尾/車側燈號。",
            defaultDescriptionTemplate = "該車於路口轉彎時未依規定使用方向燈，全程如檢附影片所示。",
            portalCodes = listOf("42"),
            expresswayPortalCodes = listOf("33-1-6")
        ),
        ViolationItem(
            id = "art42_headlight_night",
            category = ViolationCategory.SIGNALS_AND_LANES,
            title = "夜間/隧道未依規定開啟頭燈或濫用遠光燈",
            lawArticle = "道交條例第42條",
            shortSummary = "未開頭燈或對向會車使用遠光燈",
            evidenceTip = "須清楚辨識天色昏暗或隧道環境及車牌號碼。",
            defaultDescriptionTemplate = "該車於夜間行駛未依規定使用燈光，影響用路安全。",
            portalCodes = listOf("42"),
            expresswayPortalCodes = listOf("33-1-6")
        ),
        ViolationItem(
            id = "art45_wrong_way",
            category = ViolationCategory.SIGNALS_AND_LANES,
            title = "逆向行駛 / 不按遵行方向行駛",
            lawArticle = "道交條例第45條第1項第1/3款",
            shortSummary = "逆向行駛或駛入來車道",
            evidenceTip = "須清楚拍到道路標線（如雙黃線、單行道標誌）及違規逆向過程。",
            defaultDescriptionTemplate = "該車不按遵行之方向逆向行駛，危害往來人車安全。",
            portalCodes = listOf("45-1-1", "45-1-3")
        ),
        ViolationItem(
            id = "art45_cross_double_yellow",
            category = ViolationCategory.SIGNALS_AND_LANES,
            title = "跨越雙黃線駛入來車道 / 違規超車",
            lawArticle = "道交條例第45條第1項第3款 / 第47條",
            shortSummary = "跨越分向限制線駛入對向車道",
            evidenceTip = "須清楚拍到車輪跨越雙黃實線進入對向車道之連續畫面。",
            defaultDescriptionTemplate = "該車跨越雙黃分向限制線駛入來車道行駛。",
            portalCodes = listOf("45-1-3", "47-1-2", "47-1-3")
        ),
        ViolationItem(
            id = "art45_sidewalk_driving",
            category = ViolationCategory.SIGNALS_AND_LANES,
            title = "駕車行駛人行道",
            lawArticle = "道交條例第45條第1項第6款",
            shortSummary = "汽機車騎上或行駛於人行道",
            evidenceTip = "須清楚拍到車輛於人行道行進動態（非僅靜止畫面）。",
            defaultDescriptionTemplate = "該車違規行駛於人行道上，危及行人安全。",
            portalCodes = listOf("45-1-6")
        ),
        ViolationItem(
            id = "art45_moto_prohibited_lane",
            category = ViolationCategory.SIGNALS_AND_LANES,
            title = "機車行駛禁行機車道 / 機車佔用專用道",
            lawArticle = "道交條例第45條第1項第13款",
            shortSummary = "機車行駛禁行機車標字車道或專用道",
            evidenceTip = "畫面須拍到地面「禁行機車」字樣或專用道標誌與車輛行駛其上。",
            defaultDescriptionTemplate = "該車違規行駛禁行機車車道，現場標線清晰可見。",
            portalCodes = listOf("45-1-13")
        ),
        ViolationItem(
            id = "art48_cross_double_white",
            category = ViolationCategory.SIGNALS_AND_LANES,
            title = "跨越雙白實線變換車道",
            lawArticle = "道交條例第48條第1項第2款",
            shortSummary = "不依標線指示跨越雙白線",
            evidenceTip = "須拍到車輛於路口前或車道間跨越雙白實線之完整動態。",
            defaultDescriptionTemplate = "該車不依標線指示，違規跨越雙白實線變換車道。",
            portalCodes = listOf("48-1-2"),
            expresswayPortalCodes = listOf("33-1-12", "33-1-4")
        ),

        // 號誌與轉彎
        ViolationItem(
            id = "art53_red_light",
            category = ViolationCategory.RED_LIGHT_AND_TURNS,
            title = "闖紅燈（直行或左轉）",
            lawArticle = "道交條例第53條第1項",
            shortSummary = "紅燈亮起後仍越過停止線進入路口",
            evidenceTip = "須同時拍到號誌已轉紅燈、車輛越過停止線並通過路口之連續影像。",
            defaultDescriptionTemplate = "該車於路口號誌為紅燈時仍越過停止線闖紅燈通行。",
            portalCodes = listOf("53-1")
        ),
        ViolationItem(
            id = "art53_red_light_right_turn",
            category = ViolationCategory.RED_LIGHT_AND_TURNS,
            title = "紅燈違規右轉",
            lawArticle = "道交條例第53條第2項",
            shortSummary = "紅燈亮起時違規右轉",
            evidenceTip = "須同時拍到紅燈號誌、停止線及違規右轉完成之畫面。",
            defaultDescriptionTemplate = "該車於紅燈狀態下未依規定停等，違規紅燈右轉。",
            portalCodes = listOf("53-2")
        ),
        ViolationItem(
            id = "art48_turn_from_wrong_lane",
            category = ViolationCategory.RED_LIGHT_AND_TURNS,
            title = "未依規定車道轉彎 / 直行車佔用轉彎專用道",
            lawArticle = "道交條例第48條第1項第4/7款",
            shortSummary = "外側車道違規左轉、內側車道違規右轉或佔用轉彎專用車道",
            evidenceTip = "須拍到地上指向箭頭標線及車輛未依指示行駛之連續畫面。",
            defaultDescriptionTemplate = "該車未依車道標線指示行駛（未依規定車道轉彎/佔用專用道）。",
            portalCodes = listOf("48-1-4", "48-1-7")
        ),
        ViolationItem(
            id = "art48_moto_two_stage_left",
            category = ViolationCategory.RED_LIGHT_AND_TURNS,
            title = "機車未依規定兩段式左轉",
            lawArticle = "道交條例第48條第1項第2款",
            shortSummary = "設有兩段式左轉標誌路口直接左轉",
            evidenceTip = "須拍到該路口之兩段式左轉標誌牌面與機車直接左轉之動態。",
            defaultDescriptionTemplate = "該機車於設有兩段式左轉標誌之路口未依規定待轉，逕行左轉。",
            portalCodes = listOf("48-1-2")
        ),
        ViolationItem(
            id = "art49_illegal_uturn",
            category = ViolationCategory.RED_LIGHT_AND_TURNS,
            title = "違規迴車（雙黃線/禁止迴車標誌處）",
            lawArticle = "道交條例第49條",
            shortSummary = "於禁止迴車路段或跨越雙黃線迴車",
            evidenceTip = "須拍到禁止迴車標誌或雙黃實線及車輛迴轉完成過程。",
            defaultDescriptionTemplate = "該車於設有禁止迴車標誌或分向限制線處違規迴車。",
            portalCodes = listOf("49-1-2")
        ),

        // 行人與安全
        ViolationItem(
            id = "art44_fail_yield_pedestrian",
            category = ViolationCategory.PEDESTRIAN_AND_SAFETY,
            title = "行經行人穿越道未暫停禮讓行人",
            lawArticle = "道交條例第44條第2項",
            shortSummary = "距離行人行進方向不足 3 公尺強行通過斑馬線",
            evidenceTip = "須清楚呈現行人已踏上斑馬線、車輛與行人距離過近且未暫停禮讓。",
            defaultDescriptionTemplate = "該車行經行人穿越道時，未暫停禮讓已進入斑馬線之行人優先通行。",
            portalCodes = listOf("44-2")
        ),
        ViolationItem(
            id = "art31_no_helmet",
            category = ViolationCategory.PEDESTRIAN_AND_SAFETY,
            title = "騎乘機車未依規定戴安全帽",
            lawArticle = "道交條例第31條第6項",
            shortSummary = "機車駕駛人或附載座人未戴安全帽",
            evidenceTip = "須清楚拍到行駛中未戴安全帽之駕駛或乘客及清晰車牌。",
            defaultDescriptionTemplate = "該機車行駛道路時，駕駛人或乘客未依規定配戴安全帽。",
            portalCodes = listOf("31-6")
        ),
        ViolationItem(
            id = "art30_cargo_falling",
            category = ViolationCategory.PEDESTRIAN_AND_SAFETY,
            title = "所載貨物滲漏、飛散、脫落或掉落",
            lawArticle = "道交條例第30條第1項第2款",
            shortSummary = "車輛載物未綑紮穩妥致飛散或掉落",
            evidenceTip = "須拍到物品自該車飛散/掉落及清楚車牌。",
            defaultDescriptionTemplate = "該車行駛中裝載貨物未穩妥致有飛散或掉落情事，影響交通安全。",
            portalCodes = listOf("30-1-2"),
            expresswayPortalCodes = listOf("33-1-11")
        ),

        // 危險駕駛
        ViolationItem(
            id = "art43_reckless_tailgating",
            category = ViolationCategory.DANGEROUS_DRIVING,
            title = "任意迫近、驟然變換車道逼車或無故驟然減速煞車",
            lawArticle = "道交條例第43條第1項第1/3/4款",
            shortSummary = "惡意逼車、蛇行或無突發狀況於車道中驟停",
            evidenceTip = "建議保留事件前後 20~30 秒完整連貫影片以證明非屬緊急閃避。",
            defaultDescriptionTemplate = "該車行駛中任意迫近並驟然變換車道（或無故驟然減速煞車），嚴重危害行車安全。",
            portalCodes = listOf("43-1-1", "43-1-3", "43-1-4")
        ),

        // 嚴重違停 (2024/06/30 修法後仍開放檢舉項目)
        ViolationItem(
            id = "art56_double_parking",
            category = ViolationCategory.SERIOUS_PARKING,
            title = "併排停車（非臨時停車）",
            lawArticle = "道交條例第56條第2項",
            shortSummary = "併排停車（駕駛人離開座位或停止逾 3 分鐘）",
            evidenceTip = "注意：2024新制僅開放「併排停車」（不含臨停），須呈現駕駛人不在車內或靜止超過 3 分鐘之連續證據。",
            defaultDescriptionTemplate = "該車違規併排停車且駕駛人未在場保持立即行駛狀態，嚴重阻礙車道通行。",
            portalCodes = listOf("56-2")
        ),
        ViolationItem(
            id = "art56_disabled_spot",
            category = ViolationCategory.SERIOUS_PARKING,
            title = "違規佔用身心障礙專用停車位",
            lawArticle = "道交條例第56條第1項第10款",
            shortSummary = "未具身障識別證佔用專用車格",
            evidenceTip = "須拍到身障車格標誌/標線、車輛前擋風玻璃無識別證及清晰車牌。",
            defaultDescriptionTemplate = "該車未懸掛身心障礙專用停車位識別證，違規佔用身心障礙專用停車位。",
            portalCodes = listOf("56-1-10")
        ),
        ViolationItem(
            id = "art56_intersection_bus_hydrant_parking",
            category = ViolationCategory.SERIOUS_PARKING,
            title = "路口/公車站10公尺內或消防栓5公尺內「停車」",
            lawArticle = "道交條例第56條第1項第1款",
            shortSummary = "嚴重影響視野或救災處違規停車（非臨停）",
            evidenceTip = "須清楚顯示路口轉角/公車站牌/消防栓標線，並證明屬「停車」（駕駛離座或逾3分鐘）而非臨時停車。",
            defaultDescriptionTemplate = "該車於交岔路口/公車招呼站十公尺內（或消防車出入口五公尺內）違規停車。",
            portalCodes = emptyList()
        ),
        ViolationItem(
            id = "art56_sidewalk_crosswalk_parking",
            category = ViolationCategory.SERIOUS_PARKING,
            title = "人行道或行人穿越道「停車」（非臨停）",
            lawArticle = "道交條例第56條第1項第1款",
            shortSummary = "車輛長時間停放於人行道或斑馬線上",
            evidenceTip = "須證明為「停車」（無人駕駛或逾3分鐘）；若為短暫臨停請撥打 110。",
            defaultDescriptionTemplate = "該車違規停放於人行道/行人穿越道上，妨礙行人通行。",
            portalCodes = listOf("56-1-1")
        ),

        // 國道與快速公路 (台74線快速道路在臺中極常見！)
        ViolationItem(
            id = "art33_expressway_shoulder",
            category = ViolationCategory.HIGHWAY_EXPRESSWAY,
            title = "台74線/快速公路違規行駛路肩或未依規定變換車道",
            lawArticle = "道交條例第33條第1項",
            shortSummary = "快速公路（如台74線）違規行駛路肩、跨越槽化線或插隊",
            evidenceTip = "台74線屬臺中轄區常見路段，須清楚拍到槽化線/路肩實線及閘道標誌/里程牌。",
            defaultDescriptionTemplate = "該車行駛快速公路（台74線）時違規行駛路肩/跨越槽化線，危害行車安全。",
            portalCodes = listOf("33-1-9", "33-1-4", "33-1-12")
        )
    )

    val NON_REPORTABLE_REMINDERS: List<String> = listOf(
        "一般紅、黃線違規停車或臨時停車（請撥打 110 請員警到場）",
        "交岔路口、公車站 10 公尺內、人行道之「臨時停車」（駕駛在車上且未滿 3 分鐘）",
        "併排「臨時停車」（僅併排「停車」開放檢舉）",
        "騎車手持手機、行駛中抽菸、倒車未亮倒車燈（2024/06/30 修法排除）"
    )

    fun findById(id: String): ViolationItem? = REPORTABLE_ITEMS.firstOrNull { it.id == id }
}
