package tw.taichung.trafficreport.engine.portal

import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.ReporterProfile
import tw.taichung.trafficreport.data.model.ViolationCatalog
import java.text.Normalizer
import java.time.LocalDate

sealed interface PortalFillResult {
    /** [notes]: what the user still has to fill or check. [lawChoices]: articles the user must pick from. */
    data class Filled(
        val count: Int,
        val notes: List<String>,
        val lawChoices: List<PortalOption>
    ) : PortalFillResult

    data class Failed(val message: String) : PortalFillResult
}

/**
 * Fills the portal's report form from a case. [eval] runs a script in the page and returns its JSON result
 * (null if there was none). Values the app doesn't have are left as they are on the page.
 */
class PortalAutofiller(private val eval: suspend (String) -> JSONObject?) {

    private class FillException(message: String) : Exception(message)

    suspend fun fill(
        case: ReportCase,
        profile: ReporterProfile,
        today: LocalDate = LocalDate.now(ReportCase.TAIPEI_ZONE)
    ): PortalFillResult = try {
        fillForm(case, profile, today)
    } catch (e: FillException) {
        PortalFillResult.Failed(e.message.orEmpty())
    } catch (_: JSONException) {
        PortalFillResult.Failed(PORTAL_CHANGED_MESSAGE)
    }

    /** Selects the article the user picked from [PortalFillResult.Filled.lawChoices]. */
    suspend fun selectLaw(option: PortalOption): Boolean =
        eval(PortalAutofillScript.applyJs(mapOf("lawPublic" to option.value)))?.optString("state") == "ok"

    private suspend fun fillForm(case: ReportCase, profile: ReporterProfile, today: LocalDate): PortalFillResult {
        val notes = mutableListOf<String>()
        val form = awaitInitialForm()

        val values = textValues(case, profile).toMutableMap()
        REQUIRED_TEXT_FIELDS.forEach { (key, label) -> if (key !in values) notes += "$label：App 內尚未填寫" }
        (values["reporterPhone"] as? String)?.let { phone ->
            if (phone.length > 10) notes += "聯絡電話：號碼超過 10 碼，請確認是否正確"
        }
        if (isGeneratedLocationNote(case.locationNote.trim())) {
            notes += "地點備註：App 自動產生的 GPS 提示文字未帶入，請自行確認門牌、路口或地點備註"
        }
        case.parseViolationLocalDate()?.let {
            if (it.isAfter(today) || it.isBefore(today.minusDays(PORTAL_MAX_DAYS_BACK))) {
                notes += "違規日期：官網只接受今天起往前 $PORTAL_MAX_DAYS_BACK 天內的日期"
            }
        }

        val item = ViolationCatalog.findById(case.violationItemId)
        val codes = if (item != null && PortalFormMatcher.isExpresswayRoad(case.road) && item.expresswayPortalCodes.isNotEmpty()) {
            (item.expresswayPortalCodes + item.portalCodes).distinct()
        } else {
            item?.portalCodes.orEmpty()
        }
        val laws = PortalFormMatcher.matchLaws(form.options("laws"), codes)
        when {
            item == null -> notes += "違規事實：App 內尚未選擇違規項目"
            laws.isEmpty() -> notes += "違規事實：官網沒有直接對應「${item.title}」的選項，請自行選擇"
            laws.size == 1 -> values["lawPublic"] = laws.single().value
        }

        val zip = PortalFormMatcher.matchDistrict(form.options("zips"), case.district)
        if (zip == null) {
            notes += if (case.district.isBlank()) "行政區、路段：App 內尚未填寫" else "行政區：官網找不到「${case.district}」"
        } else {
            values["zip"] = zip.value
        }
        apply(values)
        var count = values.size

        // Choosing a district makes the portal load that district's roads (and clear the previous road)
        val location = mutableMapOf<String, Any>()
        var crossRoadSelected = false
        if (zip != null) {
            val roads = awaitSnapshot("官網路段清單載入失敗，請稍後再按一次「一鍵帶入」") {
                opt("zip") == zip.value && !optBoolean("loading") && options("roads").size > 1
            }.options("roads")
            val road = PortalFormMatcher.matchRoad(roads, case.district, case.road)
            when {
                road != null -> location["add1Road"] = road.value
                case.road.isBlank() -> notes += "路段：App 內尚未填寫"
                else -> notes += "路段：官網清單找不到「${case.road}」，請自行選擇"
            }
            PortalFormMatcher.matchRoad(roads, case.district, case.crossRoad)?.let {
                location["add2Road"] = it.value
                crossRoadSelected = true
            }
        }
        remark(case, crossRoadSelected)?.let { location["addRemark"] = it }
        if (location.isNotEmpty()) apply(location)
        count += location.size

        return PortalFillResult.Filled(count, notes, laws.takeIf { it.size > 1 }.orEmpty())
    }

    /** The case's plain values under the portal's own field names; blank ones are left out. */
    private fun textValues(case: ReportCase, profile: ReporterProfile): Map<String, Any> {
        val (phone, ext) = parsePortalPhone(profile.phone)
        val time = asciiDigits(case.violationTimeHHmm)
        return mapOf(
            "reporterId" to normalizeNfkc(profile.nationalId).uppercase(),
            "reporterName" to profile.fullName.trim(),
            "reporterPhone" to phone,
            "reporterPhoneExt" to ext,
            "reporterAddress" to profile.address.trim(),
            "reporterMail" to profile.email.trim(),
            "vildate" to case.parseViolationLocalDate()?.toString().orEmpty(),
            "viltime" to if (time.length == 4) "${time.take(2)}:${time.drop(2)}" else "",
            "plate1" to normalizeNfkc(case.platePart1).uppercase(),
            "plate2" to normalizeNfkc(case.platePart2).uppercase(),
            "addKM" to normalizeNfkc(case.kilometer),
            "add1Lane" to normalizeNfkc(case.lane),
            "add1Alley" to normalizeNfkc(case.alley),
            "add1Number" to normalizeNfkc(case.number).filter { it in '0'..'9' || it == '-' || it == '之' },
            "add1SubNumber" to normalizeNfkc(case.subNumber),
            "lawPublicRemark" to case.violationDescription.trim().take(MAX_DESCRIPTION)
        ).filterValues { it.isNotEmpty() }
    }

    /** 地點備註; also carries the crossroad when it isn't in the portal's list for this district. */
    private fun remark(case: ReportCase, crossRoadSelected: Boolean): String? {
        val rawNote = case.locationNote.trim()
        val note = if (isGeneratedLocationNote(rawNote)) "" else rawNote
        val cross = case.crossRoad.trim()
        val crossNote = if (cross.isEmpty() || crossRoadSelected || cross in note) "" else "與${cross.removeSuffix("路口")}路口"
        return listOf(crossNote, note).filter { it.isNotEmpty() }.joinToString("，").take(MAX_REMARK).ifEmpty { null }
    }

    private suspend fun apply(values: Map<String, Any>) {
        execute(PortalAutofillScript.applyJs(values))
    }

    private suspend fun awaitInitialForm(): JSONObject {
        var lastState: String? = null
        repeat(MAX_POLLS) { attempt ->
            val result = eval(PortalAutofillScript.SNAPSHOT_JS)
            val state = result?.optString("state")
            when (state) {
                "ok" -> {
                    lastState = state
                    if (result.options("zips").size > 1 && result.options("laws").size > 1) return result
                }
                "no_form", "untrusted" -> {
                    lastState = state
                    if (attempt + 1 >= MAX_MOUNT_POLLS) throw FillException(errorMessageForState(state))
                }
                else -> throw FillException(errorMessageForState(state))
            }
            delay(POLL_INTERVAL_MS)
        }
        val msg = if (lastState == "no_form" || lastState == "untrusted") {
            errorMessageForState(lastState)
        } else {
            "官網表單載入逾時，請重新整理頁面後再試一次"
        }
        throw FillException(msg)
    }

    private suspend fun awaitSnapshot(timeoutMessage: String, ready: JSONObject.() -> Boolean): JSONObject {
        repeat(MAX_POLLS) {
            val snapshot = execute(PortalAutofillScript.SNAPSHOT_JS)
            if (snapshot.ready()) return snapshot
            delay(POLL_INTERVAL_MS)
        }
        throw FillException(timeoutMessage)
    }

    private suspend fun execute(js: String): JSONObject {
        val result = eval(js)
        val state = result?.optString("state")
        if (state == "ok") return result
        throw FillException(errorMessageForState(state))
    }

    private fun errorMessageForState(state: String?): String = when (state) {
        "untrusted" -> "目前頁面非臺中警局檢舉官網，基於隱私安全已停止自動帶入。"
        "no_form" -> "此頁面沒有檢舉表單，請先進入「交通違規檢舉」填表頁再點一次"
        else -> PORTAL_CHANGED_MESSAGE
    }

    private fun JSONObject.options(key: String): List<PortalOption> {
        val array = optJSONArray(key) ?: JSONArray()
        return (0 until array.length()).mapNotNull { i ->
            val obj = array.optJSONObject(i) ?: return@mapNotNull null
            if (!obj.has("text") || obj.isNull("text") || !obj.has("value") || obj.isNull("value")) {
                return@mapNotNull null
            }
            PortalOption(obj.getString("text"), obj.get("value"))
        }
    }

    internal companion object {
        const val POLL_INTERVAL_MS = 250L
        const val MAX_POLLS = 48
        const val MAX_MOUNT_POLLS = 24
        const val MAX_REMARK = 50
        const val MAX_DESCRIPTION = 200
        const val PORTAL_CHANGED_MESSAGE = "官網頁面可能已改版，無法自動帶入，請改用「複製助手」"

        /** The portal's own date rule (`min: -6`). */
        const val PORTAL_MAX_DAYS_BACK = 6L

        private val EXT_SEPARATOR_REGEX = Regex("""(?:#|,|;|轉|分機|ext\.?)""", RegexOption.IGNORE_CASE)

        val REQUIRED_TEXT_FIELDS = listOf(
            "reporterId" to "身分證／居留證",
            "reporterName" to "姓名",
            "reporterPhone" to "聯絡電話",
            "reporterAddress" to "地址",
            "reporterMail" to "電子信箱",
            "vildate" to "違規日期",
            "viltime" to "違規時間",
            "plate1" to "車號前段",
            "plate2" to "車號後段"
        )

        private fun normalizeNfkc(s: String): String =
            Normalizer.normalize(s, Normalizer.Form.NFKC).trim()

        private fun asciiDigits(s: String): String =
            normalizeNfkc(s).filter { it in '0'..'9' }

        internal fun parsePortalPhone(raw: String): Pair<String, String> {
            val normalized = normalizeNfkc(raw)
            val parts = normalized.split(EXT_SEPARATOR_REGEX, limit = 2)
            val mainRaw = parts[0]
            var digits = mainRaw.filter { it in '0'..'9' }
            if (mainRaw.trimStart().startsWith("+886") || (digits.startsWith("886") && digits.length >= 11)) {
                val rest = digits.removePrefix("886")
                digits = if (rest.startsWith('0')) rest else "0$rest"
            }
            val ext = parts.getOrElse(1) { "" }.filter { it in '0'..'9' }
            return digits to ext
        }

        internal fun isGeneratedLocationNote(note: String): Boolean =
            note.startsWith("GPS ") && ("請手動確認路段" in note || "請確認門牌或路口" in note)
    }
}
