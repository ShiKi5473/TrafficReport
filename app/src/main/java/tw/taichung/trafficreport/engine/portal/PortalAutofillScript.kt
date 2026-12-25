package tw.taichung.trafficreport.engine.portal

import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.ReporterProfile

object TaichungPortalConfig {
    const val PORTAL_HOST = "tvrweb.police.taichung.gov.tw"
    const val PORTAL_HOME_URL = "https://tvrweb.police.taichung.gov.tw/"
    const val PORTAL_REPORT_URL = "https://tvrweb.police.taichung.gov.tw/#/wCase"
    const val PORTAL_SEARCH_URL = "https://tvrweb.police.taichung.gov.tw/#/wSearch"
    const val MAX_TOTAL_UPLOAD_MB = 100
    const val MAX_FILE_COUNT = 5
}

/**
 * Generates safe, user-triggered JavaScript for prefilling editable text fields in the
 * Taichung Police Vue/Vuetify reporting portal (https://tvrweb.police.taichung.gov.tw/#/wCase).
 *
 * Security & Compliance Guarantee:
 * - Verifies HTTPS + exact portal hostname inside JS before touching any DOM element
 * - Only fills visible, enabled, writable text/textarea fields (skips Vuetify readonly combobox/v-select)
 * - NEVER interacts with CAPTCHA, verification codes, declaration checkboxes, or Submit buttons
 * - Pure-Kotlin RFC-8259 + JS-safe escaping prevents any script injection
 */
object PortalAutofillScript {

    fun buildAutofillJs(reportCase: ReportCase, profile: ReporterProfile): String {
        val entries = linkedMapOf(
            "name" to profile.fullName,
            "idNumber" to profile.nationalId.uppercase(),
            "phone" to profile.phone,
            "email" to profile.email,
            "reporterAddress" to profile.address,
            "violationDate" to reportCase.violationDate,
            "violationTime" to reportCase.violationTimeHHmm.filter { it.isDigit() }.take(4),
            "plate1" to reportCase.platePart1.uppercase(),
            "plate2" to reportCase.platePart2.uppercase(),
            "kilometer" to reportCase.kilometer,
            "lane" to reportCase.lane,
            "alley" to reportCase.alley,
            "number" to reportCase.number,
            "subNumber" to reportCase.subNumber,
            "crossRoad" to reportCase.crossRoad,
            "locationNote" to reportCase.locationNote,
            "description" to reportCase.violationDescription
        )

        val payloadJson = buildJsonObject(entries)
        val escapedJsonLiteral = quoteJsonString(payloadJson)

        return """
            (function() {
              try {
                if (location.protocol !== 'https:' || location.hostname !== 'tvrweb.police.taichung.gov.tw') {
                  return JSON.stringify({ ok: false, error: 'untrusted_origin' });
                }
                var data = JSON.parse($escapedJsonLiteral);
                var filled = [];

                function setNativeValue(el, value) {
                  if (!el || !value) return false;
                  var tag = (el.tagName || '').toUpperCase();
                  if (tag !== 'INPUT' && tag !== 'TEXTAREA') return false;
                  if (el.disabled || el.readOnly || el.offsetParent === null) return false;
                  if (el.getAttribute('role') === 'combobox' || el.closest('.v-select')) return false;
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
                  else if (/聯絡地址|通訊地址/.test(lbl)) val = data.reporterAddress;
                  else if (/手機|電話|聯絡電話/.test(lbl)) val = data.phone;
                  else if (/信箱|mail/i.test(lbl)) val = data.email;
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

    internal fun buildJsonObject(map: Map<String, String>): String {
        return map.entries.joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) ->
            "${quoteJsonString(k)}:${quoteJsonString(v)}"
        }
    }

    internal fun quoteJsonString(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '<' -> sb.append("\\u003C")
                '>' -> sb.append("\\u003E")
                '\u2028' -> sb.append("\\u2028")
                '\u2029' -> sb.append("\\u2029")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u%04x".format(ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }
}
