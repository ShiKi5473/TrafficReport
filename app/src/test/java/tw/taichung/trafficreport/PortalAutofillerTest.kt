package tw.taichung.trafficreport

import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.ReporterProfile
import tw.taichung.trafficreport.data.model.TaichungDistricts
import tw.taichung.trafficreport.data.model.ViolationCatalog
import tw.taichung.trafficreport.engine.portal.PortalAutofiller
import tw.taichung.trafficreport.engine.portal.PortalFillResult
import tw.taichung.trafficreport.engine.portal.PortalFormMatcher
import tw.taichung.trafficreport.engine.portal.PortalOption
import java.time.LocalDate

/** Uses the portal's real dropdown options, saved under test/resources/portal on 2026-12-26. */
class PortalAutofillerTest {

    private fun json(name: String): JSONArray =
        JSONArray(javaClass.getResource("/portal/$name.json")!!.readText())

    private fun options(name: String): List<PortalOption> = json(name).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { PortalOption(it.getString("text"), it.get("value")) }
    }

    /** Stands in for the page: loads the roads two polls after a district is chosen, like the portal does. */
    private inner class FakePortal(var state: String = "ok", val roadsLoad: Boolean = true) {
        val form = mutableMapOf<String, Any>("zip" to "", "lawPublic" to -1)
        private var pollsUntilRoads = 0

        fun eval(js: String): JSONObject {
            if (state != "ok") return JSONObject().put("state", state)
            if (!js.contains("JSON.parse(")) {
                val loading = form["zip"] != "" && (!roadsLoad || pollsUntilRoads-- > 0)
                return JSONObject().put("state", "ok").put("loading", loading).put("zip", form["zip"])
                    .put("zips", json("zips")).put("laws", json("laws"))
                    .put("roads", if (loading || form["zip"] == "") JSONArray() else json("roads_407"))
            }
            val literal = js.substringAfter("JSON.parse(").substringBefore(");\n")
            val data = JSONObject(JSONObject("{\"v\":$literal}").getString("v"))
            data.keys().forEach { form[it] = data.get(it) }
            if (data.has("zip")) {
                form -= setOf("add1Road", "add2Road")
                pollsUntilRoads = 2
            }
            return JSONObject().put("state", "ok")
        }
    }

    private val today = LocalDate.of(2026, 12, 26)
    private val profile = ReporterProfile(
        fullName = "王小明", nationalId = "a123456789", phone = "04-1234-5678#123",
        email = "test@example.com", address = "臺中市西屯區臺灣大道三段99號"
    )
    private val case = ReportCase(
        platePart1 = "abc", platePart2 = "1234", violationDate = "2026-12-23", violationTimeHHmm = "0845",
        district = "西屯區", road = "台灣大道3段", crossRoad = "河南路四段",
        violationItemId = "art53_red_light", violationDescription = "闖紅燈"
    )

    private suspend fun fill(portal: FakePortal, c: ReportCase = case, p: ReporterProfile = profile) =
        PortalAutofiller { portal.eval(it) }.fill(c, p, today)

    private fun road(text: String): Any = options("roads_407").single { it.text == text }.value

    @Test
    fun fillsEveryFieldIncludingDropdownsInThePortalsOwnFormats() = runTest {
        val portal = FakePortal()
        val result = fill(portal) as PortalFillResult.Filled

        assertEquals(emptyList<String>(), result.notes)
        assertEquals(emptyList<PortalOption>(), result.lawChoices)
        val expected = mapOf(
            "reporterId" to "A123456789", "reporterName" to "王小明", "reporterPhone" to "0412345678",
            "reporterPhoneExt" to "123", "reporterMail" to "test@example.com",
            "reporterAddress" to "臺中市西屯區臺灣大道三段99號",
            "vildate" to "2026-12-23", "viltime" to "08:45", "plate1" to "ABC", "plate2" to "1234",
            "zip" to "407", "add1Road" to road("西屯區臺灣大道三段"), "add2Road" to road("西屯區河南路四段"),
            "lawPublic" to 50, "lawPublicRemark" to "闖紅燈"
        )
        assertEquals(expected, portal.form.toMap())
        assertEquals(expected.size, result.count)
    }

    @Test
    fun reportsWhatIsMissingAndLeavesThoseFieldsAlone() = runTest {
        val portal = FakePortal().apply { form["reporterAddress"] = "使用者自己填的地址" }
        val result = fill(
            portal,
            case.copy(violationDate = "2026-12-19", road = "不存在路", crossRoad = "朝富路", violationItemId = ""),
            profile.copy(address = "", phone = "0912345678")
        ) as PortalFillResult.Filled

        assertEquals("使用者自己填的地址", portal.form["reporterAddress"])
        assertNull(portal.form["reporterPhoneExt"])
        assertNull(portal.form["add1Road"])
        assertEquals(-1, portal.form["lawPublic"])
        listOf("地址", "違規日期", "違規事實", "路段").forEach { label ->
            assertTrue("$label in ${result.notes}", result.notes.any { it.startsWith(label) })
        }
        assertEquals(4, result.notes.size)
    }

    @Test
    fun crossRoadOutsideTheDistrictGoesToTheRemark() = runTest {
        val portal = FakePortal()
        fill(portal, case.copy(crossRoad = "崇德路一段", locationNote = "往北方向"))
        assertNull(portal.form["add2Road"])
        assertEquals("與崇德路一段路口，往北方向", portal.form["addRemark"])
    }

    @Test
    fun ambiguousViolationIsLeftForTheUserToPick() = runTest {
        val portal = FakePortal()
        val autofiller = PortalAutofiller { portal.eval(it) }
        val result = autofiller.fill(case.copy(violationItemId = "art48_turn_from_wrong_lane"), profile, today)
            as PortalFillResult.Filled
        assertEquals(-1, portal.form["lawPublic"])
        assertEquals(listOf(42, 44), result.lawChoices.map { it.value })

        assertTrue(autofiller.selectLaw(result.lawChoices[1]))
        assertEquals(44, portal.form["lawPublic"])
    }

    @Test
    fun failsWithAMessageInsteadOfHanging() = runTest {
        assertTrue(fill(FakePortal(state = "untrusted")) is PortalFillResult.Failed)
        assertTrue(fill(FakePortal(state = "no_form")) is PortalFillResult.Failed)
        assertTrue(fill(FakePortal(roadsLoad = false)) is PortalFillResult.Failed)
        assertTrue(PortalAutofiller { null }.fill(case, profile, today) is PortalFillResult.Failed)
    }

    @Test
    fun matchesRoadsOnlyWhenUnambiguous() {
        fun match(road: String) = PortalFormMatcher.matchRoad(options("roads_407"), "西屯區", road)?.text
        assertEquals("西屯區河南路四段", match("河南路４段"))
        assertEquals("西屯區河南路", match("河南路"))
        assertEquals("西屯區臺74線快速公路", match("台74線"))
        assertEquals("西屯區太原路一段", match("太原路"))
        assertEquals("西屯區臺灣大道二段", match("臺中市西屯區台灣大道二段"))
        assertNull("二段 or 三段", match("黎明路"))
        assertNull(match(""))
        assertNull(match("河南"))
    }

    @Test
    fun catalogAndDistrictsMatchThePortalsOptions() {
        val laws = options("laws")
        ViolationCatalog.REPORTABLE_ITEMS.forEach { item ->
            assertEquals(item.id, item.portalCodes.size, PortalFormMatcher.matchLaws(laws, item.portalCodes).size)
            assertEquals(
                "${item.id} expressway",
                item.expresswayPortalCodes.size,
                PortalFormMatcher.matchLaws(laws, item.expresswayPortalCodes).size
            )
        }
        assertEquals("53-1 駕駛人行經有燈光號誌管制之交岔路口闖紅燈者。", PortalFormMatcher.matchLaws(laws, listOf("53-1")).single().text)
        TaichungDistricts.ALL.forEach { assertEquals(it, PortalFormMatcher.matchDistrict(options("zips"), it)?.text) }
    }

    @Test
    fun ambiguousCatalogArticlesOfferAllRelevantChoices() = runTest {
        val portal = FakePortal()
        val autofiller = PortalAutofiller { portal.eval(it) }

        val wrongWay = autofiller.fill(case.copy(violationItemId = "art45_wrong_way"), profile, today)
            as PortalFillResult.Filled
        assertEquals(listOf("45-1-1", "45-1-3"), wrongWay.lawChoices.map { PortalFormMatcher.lawCode(it.text) })

        val reckless = autofiller.fill(case.copy(violationItemId = "art43_reckless_tailgating"), profile, today)
            as PortalFillResult.Filled
        assertEquals(listOf("43-1-1", "43-1-3", "43-1-4"), reckless.lawChoices.map { PortalFormMatcher.lawCode(it.text) })

        val doubleYellow = autofiller.fill(case.copy(violationItemId = "art45_cross_double_yellow"), profile, today)
            as PortalFillResult.Filled
        assertEquals(listOf("45-1-3", "47-1-2", "47-1-3"), doubleYellow.lawChoices.map { PortalFormMatcher.lawCode(it.text) })
    }

    @Test
    fun expresswayRoadOffersArticle33ChoicesWhileGeneralRoadAutoSelects42() = runTest {
        val portal1 = FakePortal()
        val expResult = PortalAutofiller { portal1.eval(it) }.fill(
            case.copy(road = "台74線", violationItemId = "art42_turn_signal_lane_change"),
            profile,
            today
        ) as PortalFillResult.Filled
        assertEquals(-1, portal1.form["lawPublic"])
        assertEquals(listOf("33-1-6", "33-1-4", "42"), expResult.lawChoices.map { PortalFormMatcher.lawCode(it.text) })

        val portal2 = FakePortal()
        val expFull = PortalAutofiller { portal2.eval(it) }.fill(
            case.copy(road = "臺74線快速公路", violationItemId = "art42_turn_signal_lane_change"),
            profile,
            today
        ) as PortalFillResult.Filled
        assertEquals(listOf("33-1-6", "33-1-4", "42"), expFull.lawChoices.map { PortalFormMatcher.lawCode(it.text) })

        val portal3 = FakePortal()
        val normalHighway = PortalAutofiller { portal3.eval(it) }.fill(
            case.copy(road = "台10線", violationItemId = "art42_turn_signal_lane_change"),
            profile,
            today
        ) as PortalFillResult.Filled
        assertEquals(emptyList<PortalOption>(), normalHighway.lawChoices)
        assertEquals(18, portal3.form["lawPublic"])
    }

    @Test
    fun malformedOptionsAreSkippedAndJsonExceptionReturnsFailed() = runTest {
        val zipsWithBadEntries = json("zips").apply {
            put(JSONObject().put("divider", true))
            put(JSONObject().put("text", "missing value"))
            put("not-an-object")
        }
        val portal = FakePortal()
        val autofiller = PortalAutofiller { js ->
            val resp = portal.eval(js)
            if (resp.has("zips")) resp.put("zips", zipsWithBadEntries)
            resp
        }
        val result = autofiller.fill(case, profile, today)
        assertTrue(result is PortalFillResult.Filled)

        val throwing = PortalAutofiller { throw JSONException("bad json") }.fill(case, profile, today)
        assertTrue(throwing is PortalFillResult.Failed)
    }

    @Test
    fun pollsPastInitialNoFormAndUntrustedStatesBeforeMounting() = runTest {
        val portal = FakePortal()
        var calls = 0
        val result = PortalAutofiller { js ->
            when (calls++) {
                0 -> JSONObject().put("state", "untrusted")
                1, 2 -> JSONObject().put("state", "no_form")
                else -> portal.eval(js)
            }
        }.fill(case, profile, today)
        assertTrue(result is PortalFillResult.Filled)
    }

    @Test
    fun normalizesPhoneExtensionsFullWidthDigitsAndSkipsGeneratedGpsNote() = runTest {
        assertEquals("0912345678" to "", PortalAutofiller.parsePortalPhone("+886912345678"))
        assertEquals("0423289100" to "123", PortalAutofiller.parsePortalPhone("+886-4-23289100 轉 123"))
        assertEquals("0423289100" to "456", PortalAutofiller.parsePortalPhone("04-23289100,456"))
        assertEquals("0423289100" to "78", PortalAutofiller.parsePortalPhone("04-23289100 ext. 78"))
        assertEquals("0423289100" to "9", PortalAutofiller.parsePortalPhone("04-23289100 分機9"))

        val portal = FakePortal()
        val result = fill(
            portal,
            case.copy(
                violationTimeHHmm = "０８４５",
                number = "１２－３",
                locationNote = "GPS 約 24.16180, 120.64680 附近（請確認門牌或路口）"
            ),
            profile.copy(phone = "+886-4-23289100 轉 123")
        ) as PortalFillResult.Filled
        assertEquals("0423289100", portal.form["reporterPhone"])
        assertEquals("123", portal.form["reporterPhoneExt"])
        assertEquals("08:45", portal.form["viltime"])
        assertEquals("12-3", portal.form["add1Number"])
        assertNull(portal.form["addRemark"])
        assertTrue(result.notes.any { it.startsWith("地點備註") })

        val portal2 = FakePortal()
        val longPhoneResult = fill(
            portal2,
            case.copy(locationNote = "GPS 24.16180, 120.64680（離線或查詢失敗，請手動確認路段）"),
            profile.copy(phone = "041234567890")
        ) as PortalFillResult.Filled
        assertNull(portal2.form["addRemark"])
        assertTrue(longPhoneResult.notes.any { it.startsWith("聯絡電話") })
        assertTrue(longPhoneResult.notes.any { it.startsWith("地點備註") })
    }
}
