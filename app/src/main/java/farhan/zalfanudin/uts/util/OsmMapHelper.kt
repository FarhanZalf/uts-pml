package farhan.zalfanudin.uts.util

import android.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Helper OpenStreetMap (OSM) terpadu untuk fitur UAS #8:
 * - Polygon area zona layanan pengantaran Erles Bakery (radius 5 km Kota Kediri)
 * - Routing jalan raya nyata via OSRM public API menggunakan Kotlin Coroutines (Dispatchers.IO)
 * - Fallback rute & estimasi jarak Haversine jika offline
 */
object OsmMapHelper {

    val BAKERY_LOCATION = GeoPoint(-7.8014, 112.0069)
    const val DELIVERY_RADIUS_KM = 5.0

    data class RouteResult(
        val points: List<GeoPoint>,
        val distanceKm: Double,
        val durationMinutes: Int,
        val isRoadRoute: Boolean
    )

    /**
     * Membuat Polygon lingkaran zona pengantaran Erles Bakery di peta OSM.
     */
    fun createDeliveryZonePolygon(
        mapView: MapView,
        center: GeoPoint = BAKERY_LOCATION,
        radiusKm: Double = DELIVERY_RADIUS_KM
    ): Polygon {
        val circlePoints = buildCirclePoints(center, radiusKm, segments = 40)
        return Polygon(mapView).apply {
            points = circlePoints
            fillPaint.color = Color.argb(36, 200, 125, 56) // Semi-transparent caramel
            outlinePaint.color = Color.argb(190, 180, 83, 9) // Caramel dark border
            outlinePaint.strokeWidth = 4f
            title = "Zona Pengantaran Erles Bakery (Radius ${radiusKm.toInt()} km)"
            snippet = "Area layanan kurir aktif di sekitar Kota Kediri"
        }
    }

    fun isInsideDeliveryZone(target: GeoPoint, center: GeoPoint = BAKERY_LOCATION): Boolean {
        return haversineKm(center, target) <= DELIVERY_RADIUS_KM
    }

    fun haversineKm(a: GeoPoint, b: GeoPoint): Double {
        val earthRadiusKm = 6371.0
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
        return 2 * earthRadiusKm * asin(sqrt(h))
    }

    /**
     * Mengambil rute jalan raya aktual dari OSRM public router di background thread (Dispatchers.IO).
     * Jika perangkat offline atau server OSRM timeout, otomatis fallback ke rute 3-titik lokal.
     */
    suspend fun fetchRoadRouteAsync(origin: GeoPoint, destination: GeoPoint): RouteResult =
        withContext(Dispatchers.IO) {
            try {
                val urlStr =
                    "https://router.project-osrm.org/route/v1/driving/" +
                        "${origin.longitude},${origin.latitude};${destination.longitude},${destination.latitude}" +
                        "?overview=full&geometries=geojson"
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 4500
                    readTimeout = 4500
                    setRequestProperty("User-Agent", "ErlesBakeryAndroid/2.0")
                }

                if (conn.responseCode == 200) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(body)
                    val routes = json.optJSONArray("routes")
                    if (routes != null && routes.length() > 0) {
                        val route = routes.getJSONObject(0)
                        val distanceKm = route.optDouble("distance", 0.0) / 1000.0
                        val durationMin = (route.optDouble("duration", 0.0) / 60.0).toInt().coerceAtLeast(3)
                        val coords = route.getJSONObject("geometry").getJSONArray("coordinates")
                        val pts = ArrayList<GeoPoint>(coords.length())
                        for (i in 0 until coords.length()) {
                            val pair = coords.getJSONArray(i)
                            val lng = pair.getDouble(0)
                            val lat = pair.getDouble(1)
                            pts.add(GeoPoint(lat, lng))
                        }
                        if (pts.size >= 2) {
                            return@withContext RouteResult(pts, distanceKm, durationMin, isRoadRoute = true)
                        }
                    }
                }
            } catch (_: Exception) {
                // Fallback ke rute standar jika offline / gagal menghubungi OSRM
            }

            val fallbackDist = haversineKm(origin, destination)
            val fallbackMin = ((fallbackDist / 25.0) * 60.0).toInt().coerceAtLeast(5)
            val midPoint = GeoPoint((origin.latitude + destination.latitude) / 2, destination.longitude)
            RouteResult(
                points = listOf(origin, midPoint, destination),
                distanceKm = fallbackDist,
                durationMinutes = fallbackMin,
                isRoadRoute = false
            )
        }

    fun applyRouteToPolyline(polyline: Polyline, points: List<GeoPoint>) {
        polyline.setPoints(points)
    }

    private fun buildCirclePoints(center: GeoPoint, radiusKm: Double, segments: Int): List<GeoPoint> {
        val earthRadiusKm = 6371.0
        val latRad = Math.toRadians(center.latitude)
        val lngRad = Math.toRadians(center.longitude)
        val angularDist = radiusKm / earthRadiusKm
        val points = ArrayList<GeoPoint>(segments + 1)

        for (i in 0..segments) {
            val bearing = 2.0 * Math.PI * i / segments
            val pLat = asin(
                sin(latRad) * cos(angularDist) +
                    cos(latRad) * sin(angularDist) * cos(bearing)
            )
            val pLng = lngRad + atan2(
                sin(bearing) * sin(angularDist) * cos(latRad),
                cos(angularDist) - sin(latRad) * sin(pLat)
            )
            points.add(GeoPoint(Math.toDegrees(pLat), Math.toDegrees(pLng)))
        }
        return points
    }
}
