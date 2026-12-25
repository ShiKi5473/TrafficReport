package tw.taichung.trafficreport.engine.portal

import org.json.JSONObject
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.ReporterProfile
import tw.taichung.trafficreport.data.model.ViolationCatalog

object TaichungPortalConfig {
    const val PORTAL_HOME_URL = "https://tvrweb.police.taichung.gov.tw/"
    const val PORTAL_REPORT_URL = "https://tvrweb.police.taichung.gov.tw/#/wCase"
    const val PORTAL_SEARCH_URL = "https://tvrweb.police.taichung.gov.tw/#/wSearch"
    const val MAX_TOTAL_UPLOAD_MB = 100
    const val MAX_FILE_COUNT = 5
}

/**
 * Generates safe, user-triggered JavaScript for prefilling text fields in the
 * Taichung Police Vue/Vuetify reporting portal (https://tvrweb.police.taichung.gov.tw/#/wCase).
 *
 * Security & Compliance Guarantee:
 * - Only fills standard text/textarea/dropdown fields explicitly triggered by the user tapping "一鍵帶入"
 * - NEVER interacts with CAPTCHA, verification codes, declaration checkboxes, or Submit buttons
 * - Properly JSON-encodes all values to prevent script injection
 */
object PortalAutofillScript {

    fun buildAutofillJs(reportCase: ReportCase, profile: ReporterProfile): String {
        val violationItem = ViolationCatalog.findById(reportCase.violationItemId)
        val payload = JSONObject().apply {
            put("name", profile.fullName)
            put("idNumber", profile.nationalId.uppercase())
            put("phone", profile.phone)
            put("email", profile.email)
            put("reporterAddress", profile.address)

            put("violationDate", reportCase.violationDate)
            put("violationTime", reportCase.violationTimeHHmm.filter { it.isDigit() }.take(4))
            put("plate1", reportCase.platePart1.uppercase())
            put("plate2", reportCase.platePart2.uppercase())
            put("vehicleType", reportCase.vehicleType.portalKeyword)

            put("district", reportCase.district)
            put("road", reportCase.road)
            put("kilometer", reportCase.kilometer)
            put("lane", reportCase.lane)
            put("alley", reportCase.alley)
            put("number", reportCase.number)
            put("subNumber", reportCase.subNumber)
            put("crossRoad", reportCase.crossRoad)
            put("locationNote", reportCase.locationNote)

            put("violationTitle", violationItem?.title.orEmpty())
            put("description", reportCase.violationDescription)
        }

        val escapedJson = JSONObject.quote(payload.toString())

        return """
            (function() {
              try {
                var data = JSON.parse($escapedJson);
                var filled = [];

                function setNativeValue(el, value) {
                  if (!el || !value) return false;
                  var tag = (el.tagName || '').toUpperCase();
                  if (tag !== 'INPUT' && tag !== 'TEXTAREA') return false;
                  var type = (el.type || '').toLowerCase();
                  if (type === 'hidden' || type === 'file' || type === 'checkbox' || type === 'radio' || type === 'submit') return false;
                  var proto = tag === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                  var setter = Object.getOwnPropertyDescriptor(proto, 'value');
                  if (setter && setter.set) {
                    setter.set.call(el, value);
                  } else {
                    el.value = value;
                  }
                  el.dispatchEvent(new Event('input', { bubbles: true }));
                  el.dispatchEvent(new Event('change', { bubbles: true }));
                  el.dispatchEvent(new Event('blur', { bubbles: true }));
                  return true;
                }

                function labelForInput(el) {
                  var texts = [];
                  if (el.getAttribute('aria-label')) texts.push(el.getAttribute('aria-label'));
                  if (el.placeholder) texts.push(el.placeholder);
                  if (el.name) texts.push(el.name);
                  if (el.id) {
                    var lbl = document.querySelector('label[for="' + CSS.escape(el.id) + '"]');
                    if (lbl) texts.push(lbl.innerText || lbl.textContent || '');
                  }
                  var slot = el.closest('.v-input, .form-group, .v-text-field');
                  if (slot) {
                    var slotLbl = slot.querySelector('label');
                    if (slotLbl) texts.push(slotLbl.innerText || slotLbl.textContent || '');
                  }
                  return texts.join(' ').replace(/\s+/g, ' ').trim();
                }

                var fields = Array.prototype.slice.call(document.querySelectorAll('input, textarea'));
                fields.forEach(function(el) {
                  var lbl = labelForInput(el);
                  if (!lbl) return;
                  // Never touch verification / captcha inputs
                  if (/驗證碼|captcha|verify|code/i.test(lbl)) return;

                  var val = null;
                  if (/姓名/.test(lbl) && !/違規/.test(lbl)) val = data.name;
                  else if (/身分證|統一編號|證號/.test(lbl) && !/違規人/.test(lbl)) val = data.idNumber;
                  else if (/手機|電話|聯絡/.test(lbl)) val = data.phone;
                  else if (/信箱|mail/i.test(lbl)) val = data.email;
                  else if (/聯絡地址|通訊地址/.test(lbl)) val = data.reporterAddress;
                  else if (/違規日期/.test(lbl)) val = data.violationDate;
                  else if (/違規時間/.test(lbl)) val = data.violationTime;
                  else if (/車牌\s*1|車號.*前/.test(lbl)) val = data.plate1;
                  else if (/車牌\s*2|車號.*後/.test(lbl)) val = data.plate2;
                  else if (/公里/.test(lbl)) val = data.kilometer;
                  else if (/違規地點-巷|^巷$/.test(lbl)) val = data.lane;
                  else if (/違規地點-弄|^弄$/.test(lbl)) val = data.alley;
                  else if (/違規地點-號|^號$/.test(lbl)) val = data.number;
                  else if (/違規地點-之|^之$/.test(lbl)) val = data.subNumber;
                  else if (/地點備註/.test(lbl)) val = data.locationNote || (data.crossRoad ? ('與' + data.crossRoad + '路口') : '');
                  else if (/違規事實說明/.test(lbl)) val = data.description;

                  if (val && setNativeValue(el, val)) {
                    filled.push(lbl.slice(0, 18));
                  }
                });

                return JSON.stringify({ ok: true, count: filled.length, fields: filled });
              } catch (e) {
                return JSON.stringify({ ok: false, error: String(e) });
              }
            })();
        """.trimIndent()
    }
}
