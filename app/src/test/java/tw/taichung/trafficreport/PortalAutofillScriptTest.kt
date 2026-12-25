package tw.taichung.trafficreport

import org.junit.Assert.assertTrue
import org.junit.Test
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.ReporterProfile
import tw.taichung.trafficreport.engine.portal.PortalAutofillScript

class PortalAutofillScriptTest {

    @Test
    fun scriptEnforcesOriginGuardReadOnlyGuardAddressPrecedenceAndCaptchaSkip() {
        val reportCase = ReportCase(
            platePart1 = "BQA",
            platePart2 = "8899",
            violationDate = "2026-12-25",
            violationTimeHHmm = "1432",
            violationDescription = "測試\"引號\"與</script>安全跳脫"
        )
        val profile = ReporterProfile(
            fullName = "王小明",
            nationalId = "A123456789",
            phone = "0912345678",
            email = "test@example.com",
            address = "臺中市西屯區臺灣大道三段99號"
        )

        val js = PortalAutofillScript.buildAutofillJs(reportCase, profile)

        // 1. Origin check inside JS
        assertTrue(js.contains("location.hostname !== 'tvrweb.police.taichung.gov.tw'"))
        // 2. Vuetify readonly / combobox / v-select protection
        assertTrue(js.contains("el.readOnly"))
        assertTrue(js.contains(".v-select"))
        // 3. CAPTCHA exclusion preserved
        assertTrue(js.contains("驗證碼|captcha|verify|code"))
        // 4. Address rule strictly precedes phone rule so "聯絡地址" never gets phone number
        val addrIdx = js.indexOf("聯絡地址|通訊地址")
        val phoneIdx = js.indexOf("手機|電話|聯絡電話")
        assertTrue("Expected address check before phone check", addrIdx in 0 until phoneIdx)
        // 5. Payload safely JSON-quoted
        assertTrue(js.contains("JSON.parse("))
    }
}
