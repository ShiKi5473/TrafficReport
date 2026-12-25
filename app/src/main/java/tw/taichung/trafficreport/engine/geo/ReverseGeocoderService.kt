package tw.taichung.trafficreport.engine.geo

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import tw.taichung.trafficreport.data.model.StructuredTaichungAddress
import tw.taichung.trafficreport.data.model.TaichungDistricts
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Reverse geocodes GPS coordinates into structured Taichung City addresses
 * (行政區 / 路段 / 巷弄號 / 交叉路口).
 *
 * Strategy:
 * 1. Android Geocoder (zh-TW) with 6s timeout
 * 2. Fallback to OpenStreetMap Nominatim (zh-TW) serialized via Mutex (<= 1 req/s)
 * 3. Preserves partial Android Geocoder result if offline / Nominatim fails
 */
class ReverseGeocoderService(private val context: Context) {

    private val nominatimMutex = Mutex()
    private var lastNominatimElapsedMs: Long = 0L

    suspend fun reverseGeocode(lat: Double, lon: Double): StructuredTaichungAddress =
        withContext(Dispatchers.IO) {
            // 1. Try Android Geocoder first with bounded timeout
            val androidAddr = withTimeoutOrNull(6_000L) {
                queryAndroidGeocoder(lat, lon)
            }
            val androidParsed = androidAddr?.let { addr ->
                val rawLine = addr.getAddressLine(0).orEmpty()
                val fallbackDistrict = addr.subAdminArea ?: addr.locality
                TaichungAddressParser.parse(
                    rawAddress = rawLine,
                    lat = lat,
                    lon = lon,
                    fallbackDistrict = fallbackDistrict
                )
            }
            if (androidParsed != null && androidParsed.district.isNotBlank() && androidParsed.road.isNotBlank()) {
                return@withContext androidParsed
            }

            // 2. Fallback to OpenStreetMap Nominatim
            val osm = queryNominatim(lat, lon)
            if (osm != null) return@withContext osm

            // 3. Preserve partial Android result if we got at least a district or road
            if (androidParsed != null && (androidParsed.district.isNotBlank() || androidParsed.road.isNotBlank())) {
                return@withContext androidParsed
            }

            // 4. Final offline fallback
            StructuredTaichungAddress(
                locationNote = "GPS %.5f, %.5f（離線或查詢失敗，請手動確認路段）".format(lat, lon),
                rawFormattedAddress = "%.5f, %.5f".format(lat, lon),
                isInTaichung = TaichungDistricts.isRoughlyInTaichung(lat, lon)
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

    private suspend fun queryNominatim(lat: Double, lon: Double): StructuredTaichungAddress? {
        // Strictly enforce Nominatim usage policy (max 1 req/sec) using Mutex + monotonic clock
        nominatimMutex.withLock {
            val now = SystemClock.elapsedRealtime()
            val elapsed = now - lastNominatimElapsedMs
            if (lastNominatimElapsedMs > 0L && elapsed in 0L..1050L) {
                delay(1050L - elapsed)
            }
            lastNominatimElapsedMs = SystemClock.elapsedRealtime()
        }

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

                val cityOrCounty = addr?.optString("city", "").orEmpty()
                    .ifBlank { addr?.optString("county", "").orEmpty() }
                val suburb = addr?.optString("suburb", "").orEmpty()
                    .ifBlank { addr?.optString("town", "").orEmpty() }
                    .ifBlank { addr?.optString("city_district", "").orEmpty() }
                val road = addr?.optString("road", "").orEmpty()
                val houseNumber = addr?.optString("house_number", "").orEmpty()

                val composed = buildString {
                    if (cityOrCounty.isNotBlank()) append(cityOrCounty)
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
