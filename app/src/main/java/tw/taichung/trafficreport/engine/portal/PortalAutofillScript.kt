package tw.taichung.trafficreport.engine.portal

import org.json.JSONObject

object TaichungPortalConfig {
    const val PORTAL_HOST = "tvrweb.police.taichung.gov.tw"
    const val PORTAL_HOME_URL = "https://tvrweb.police.taichung.gov.tw/"
    const val PORTAL_REPORT_URL = "https://tvrweb.police.taichung.gov.tw/#/wCase"
    const val PORTAL_SEARCH_URL = "https://tvrweb.police.taichung.gov.tw/#/wSearch"
    const val MAX_TOTAL_UPLOAD_MB = 100
    const val MAX_FILE_COUNT = 5
}

/**
 * JavaScript that reads and writes the state of the Taichung Police report form
 * (https://tvrweb.police.taichung.gov.tw/#/wCase, Vue 2 + Vuetify 2).
 *
 * The form keeps every field in the page component's `vilcase` object and its dropdown options in `drop`,
 * so values are written there instead of into DOM inputs: dropdowns, the ROC-calendar date picker and the
 * road list that loads after choosing a district cannot be filled reliably through the inputs.
 *
 * Security & Compliance Guarantee:
 * - Verifies HTTPS + exact portal hostname inside JS before touching the page
 * - Only writes the keys it is given, and only if they already exist in `vilcase`
 * - NEVER touches the human verification, declaration checkboxes, or Submit buttons (none are in `vilcase`)
 */
object PortalAutofillScript {

    /** Returns `{state, loading, zip, zips, laws, roads}`; options are `{text, value}`. */
    val SNAPSHOT_JS: String = script(
        """
        var pick = function(list) {
          return (list || []).map(function(o) { return { text: o.text, value: o.value }; });
        };
        var loading = !!vm.ui.loadingsAddRoads;
        return JSON.stringify({
          state: 'ok',
          loading: loading,
          zip: vm.vilcase.zip,
          zips: pick(vm.drop.zip),
          laws: pick(vm.drop.lawPublic),
          roads: loading ? [] : pick(vm.drop.addRoad)
        });
        """
    )

    /** Writes [values] (keys of the portal's `vilcase`) into the form. Returns `{state}`. */
    fun applyJs(values: Map<String, Any>): String = script(
        """
        var data = JSON.parse(${quoteJsonString(JSONObject(values).toString())});
        Object.keys(data).forEach(function(key) {
          if (Object.prototype.hasOwnProperty.call(vm.vilcase, key)) vm.vilcase[key] = data[key];
        });
        return JSON.stringify({ state: 'ok' });
        """
    )

    /** Opens the portal's evidence file input if no files are attached yet. Returns `{state, count}`. */
    val TRIGGER_FILE_PICKER_JS: String = script(
        """
        var count = Array.isArray(vm.photos) ? vm.photos.length : 0;
        if (count > 0) return JSON.stringify({ state: 'already_attached', count: count });
        var input = vm.${'$'}refs && vm.${'$'}refs.extFile;
        if (!input || typeof input.click !== 'function') return JSON.stringify({ state: 'no_input' });
        input.click();
        return JSON.stringify({ state: 'ok', count: 0 });
        """
    )

    /** Scrolls the evidence upload section into view so the user can tap 「加入檔案」 directly. */
    val SCROLL_TO_UPLOAD_JS: String = script(
        """
        var input = vm.${'$'}refs && vm.${'$'}refs.extFile;
        var target = input && input.parentElement;
        if (target && typeof target.scrollIntoView === 'function') {
          target.scrollIntoView({ behavior: 'smooth', block: 'center' });
          return JSON.stringify({ state: 'ok' });
        }
        return JSON.stringify({ state: 'no_input' });
        """
    )

    /** Returns how many evidence files are currently attached on the portal page. */
    val PHOTOS_COUNT_JS: String = script(
        """
        var count = Array.isArray(vm.photos) ? vm.photos.length : 0;
        return JSON.stringify({ state: 'ok', count: count });
        """
    )

    /** Runs [body] with `vm` bound to the report form component. `state` is ok / untrusted / no_form / error. */
    private fun script(body: String): String = """
        (function() {
          try {
            if (location.protocol !== 'https:' || location.hostname !== '${TaichungPortalConfig.PORTAL_HOST}') {
              return JSON.stringify({ state: 'untrusted' });
            }
            var vm = null;
            var inputs = document.querySelectorAll('input[aria-label]');
            for (var i = 0; i < inputs.length && !vm; i++) {
              var node = inputs[i];
              while (node && !node.__vue__) node = node.parentElement;
              var candidate = node && node.__vue__;
              while (candidate && !(candidate.vilcase && candidate.drop && candidate.ui)) {
                candidate = candidate.${'$'}parent;
              }
              vm = candidate || null;
            }
            if (!vm) return JSON.stringify({ state: 'no_form' });
            $body
          } catch (e) {
            return JSON.stringify({ state: 'error', error: String(e) });
          }
        })();
    """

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
