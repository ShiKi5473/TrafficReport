package tw.taichung.trafficreport.engine.geo

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import tw.taichung.trafficreport.data.model.StructuredTaichungAddress
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Reverse geocodes GPS coordinates into structured Taichung City addresses
 * (行政區 / 路段 / 巷弄號 / 交叉路口).
 *
 * Strategy:
 * 1. Android Geocoder (zh-TW) - fast & accurate Google address DB on Android devices
 * 2. Fallback to OpenStreetMap Nominatim (zh-TW) if Geocoder is unavailable or incomplete
 */
class ReverseGeocoderService(private val context: Context) {

    @Volatile
    private var lastNominatimCallMs: Long = 0L

    suspend fun reverseGeocode(lat: Double, lon: Double): StructuredTaichungAddress =
        withContext(Dispatchers.IO) {
            // Try Android Geocoder first
            val androidAddr = queryAndroidGeocoder(lat, lon)
            if (androidAddr != null) {
                val rawLine = androidAddr.getAddressLine(0).orEmpty()
                val fallbackDistrict = androidAddr.subAdminArea ?: androidAddr.locality
                val parsed = TaichungAddressParser.parse(
                    rawAddress = rawLine,
                    lat = lat,
                    lon = lon,
                    fallbackDistrict = fallbackDistrict
                )
                if (parsed.district.isNotBlank() && parsed.road.isNotBlank()) {
                    return@withContext parsed
                }
            }

            // Fallback to OpenStreetMap Nominatim
            val osm = queryNominatim(lat, lon)
            if (osm != null) return@withContext osm

            // Final fallback: return coordinates in locationNote so user can still proceed
            StructuredTaichungAddress(
                locationNote = "GPS %.5f, %.5f（離線或查詢失敗，請手動確認路段）".format(lat, lon),
                rawFormattedAddress = "%.5f, %.5f".format(lat, lon),
                isInTaichung = tw.taichung.trafficreport.data.model.TaichungDistricts.isRoughlyInTaichung(lat, lon)
            )
        }

    private suspend fun queryAndroidGeocoder(lat: Double, lon: Double): Address? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.TRADITIONAL_CHINESE)
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine<Address?> { cont ->
                    geocoder.getFromLocation(lat, lon, 3, object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) {
                            if (cont.isActive) cont.resume(addresses.firstOrNull())
                        }

                        override fun onError(errorMessage: String?) {
                            if (cont.isActive) cont.resume(null)
                        }
                    })
                }
            } else {
                @Suppress("DEPRECATION")
                geocoder.getFromLocation(lat, lon, 3)?.firstOrNull()
            }
        }.getOrNull()
    }

    private fun queryNominatim(lat: Double, lon: Double): StructuredTaichungAddress? {
        // Respect Nominatim usage policy (max 1 req/sec)
        val now = System.currentTimeMillis()
        val elapsed = now - lastNominatimCallMs
        if (elapsed in 0..1050L) {
            Thread.sleep(1050L - elapsed)
        }
        lastNominatimCallMs = System.currentTimeMillis()

        return runCatching {
            val url = URL(
                "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=$lat&lon=$lon&zoom=18&addressdetails=1&accept-language=zh-TW"
            )
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 7000
                readTimeout = 7000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "TaichungTrafficReportHelper/1.0 (Android; contact: local-user)")
            }
            try {
                if (conn.responseCode != 200) return@runCatching null
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(body)
                val addr = json.optJSONObject("address")
                val displayName = json.optString("display_name", "")

                val city = addr?.optString("city", "").orEmpty()
                val suburb = addr?.optString("suburb", "").orEmpty()
                    .ifBlank { addr?.optString("town", "").orEmpty() }
                    .ifBlank { addr?.optString("city_district", "").orEmpty() }
                val road = addr?.optString("road", "").orEmpty()
                val houseNumber = addr?.optString("house_number", "").orEmpty()

                val composed = buildString {
                    if (city.isNotBlank()) append(city)
                    if (suburb.isNotBlank()) append(suburb)
                    if (road.isNotBlank()) append(road)
                    if (houseNumber.isNotBlank()) append("${houseNumber}號")
                }.ifBlank { displayName }

                TaichungAddressParser.parse(
                    rawAddress = composed,
                    lat = lat,
                    lon = lon,
                    fallbackDistrict = suburb
                )
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }
}
