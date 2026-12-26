package tw.taichung.trafficreport

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.taichung.trafficreport.engine.portal.PortalAutofillScript

class PortalAutofillScriptTest {

    @Test
    fun everyScriptChecksOriginBeforeTouchingThePage() {
        listOf(
            PortalAutofillScript.SNAPSHOT_JS,
            PortalAutofillScript.applyJs(mapOf("zip" to "407")),
            PortalAutofillScript.TRIGGER_FILE_PICKER_JS,
            PortalAutofillScript.SCROLL_TO_UPLOAD_JS,
            PortalAutofillScript.PHOTOS_COUNT_JS
        ).forEach { js ->
            val guard = js.indexOf("location.hostname !== 'tvrweb.police.taichung.gov.tw'")
            assertTrue(guard >= 0 && js.contains("location.protocol !== 'https:'"))
            assertTrue(guard < js.indexOf("document.querySelectorAll"))
        }
    }

    @Test
    fun valuesAreEmbeddedAsAnEscapedStringLiteral() {
        val nasty = "引號\"、反斜線\\、</script>、\u2028換行\n');alert(1)//"
        val js = PortalAutofillScript.applyJs(mapOf("lawPublicRemark" to nasty, "lawPublic" to 44))
        assertFalse(js.contains("</script>"))
        assertFalse(js.contains('\u2028'))

        val literal = js.substringAfter("JSON.parse(").substringBefore(");\n")
        val decoded = JSONObject(JSONObject("{\"v\":$literal}").getString("v"))
        assertTrue(decoded.getString("lawPublicRemark") == nasty)
        assertTrue("number stays a number", decoded.get("lawPublic") == 44)
    }
}
