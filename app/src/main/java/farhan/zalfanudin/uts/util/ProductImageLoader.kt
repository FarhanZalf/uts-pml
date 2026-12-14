package farhan.zalfanudin.uts.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Loader gambar produk asinkron (Kotlin Coroutines + LruCache) tanpa library eksternal.
 * Menyamakan foto katalog Android dengan foto website resmi Erles Bakery (/katalog)
 * serta mendukung path gambar dari REST API Laravel dan fallback ikon lokal saat offline.
 */
object ProductImageLoader {

    private const val IMG_ROTI_ABON =
        "https://images.unsplash.com/photo-1509440159596-0249088772ff?auto=format&fit=crop&w=800&q=80"
    private const val IMG_ROTI_SOSIS =
        "https://images.unsplash.com/photo-1586444248902-2f64eddc13df?auto=format&fit=crop&w=800&q=80"
    private const val IMG_ROTI_KEJU =
        "https://images.unsplash.com/photo-1549931319-a545dcf3bc73?auto=format&fit=crop&w=800&q=80"
    private const val IMG_ROTI_PIZZA =
        "https://images.unsplash.com/photo-1513104890138-7c749659a591?auto=format&fit=crop&w=800&q=80"
    private const val IMG_ROTI_SAKURA =
        "https://images.unsplash.com/photo-1555507036-ab1f4038808a?auto=format&fit=crop&w=800&q=80"
    private const val IMG_ROTI_KEPANG =
        "https://images.unsplash.com/photo-1589367920969-ab8e050bbb04?auto=format&fit=crop&w=800&q=80"
    private const val IMG_ROTI_PISANG_COKLAT =
        "https://images.unsplash.com/photo-1578985545062-69928b1d9587?auto=format&fit=crop&w=800&q=80"
    private const val IMG_ROTI_LOYANG =
        "https://images.unsplash.com/photo-1606313564200-e75d5e30476c?auto=format&fit=crop&w=800&q=80"
    private const val IMG_DONAT_BIASA =
        "https://images.unsplash.com/photo-1551106652-a5bcf4b29ab6?auto=format&fit=crop&w=800&q=80"
    private const val IMG_DONAT_MESES =
        "https://images.unsplash.com/photo-1527515862127-a4fc05baf7a5?auto=format&fit=crop&w=800&q=80"
    private const val IMG_DONAT_PREMIUM =
        "https://images.unsplash.com/photo-1533134242443-d4fd215305ad?auto=format&fit=crop&w=800&q=80"
    private const val IMG_HAMPERS =
        "https://images.unsplash.com/photo-1513519245088-0e12902e5a38?auto=format&fit=crop&w=800&q=80"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val maxCacheKb = ((Runtime.getRuntime().maxMemory() / 1024L).toInt() / 8).coerceAtLeast(4096)
    private val bitmapCache = object : LruCache<String, Bitmap>(maxCacheKb) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    /**
     * Memetakan URL foto dari field API `gambar` (jika tersedia) atau URL foto web resmi Erles Bakery
     * berdasarkan nama dan kategori produk.
     */
    fun resolveCatalogImageUrl(
        productName: String,
        category: String = "",
        rawApiGambar: String? = null,
        apiBaseUrl: String? = null
    ): String {
        val raw = rawApiGambar?.trim().orEmpty()
        if (raw.isNotEmpty() && !raw.equals("null", ignoreCase = true)) {
            if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
                return raw
            }
            if (!apiBaseUrl.isNullOrBlank()) {
                val origin = apiBaseUrl.removeSuffix("/").removeSuffix("/api")
                val path = if (raw.startsWith("/")) raw else "/storage/$raw"
                return origin + path
            }
        }

        val nameLower = productName.lowercase()
        val catLower = category.lowercase()

        return when {
            nameLower.contains("loyang") -> IMG_ROTI_LOYANG
            nameLower.contains("abon") -> IMG_ROTI_ABON
            nameLower.contains("sosis") -> IMG_ROTI_SOSIS
            nameLower.contains("keju") && !nameLower.contains("pisang") -> IMG_ROTI_KEJU
            nameLower.contains("pizza") -> IMG_ROTI_PIZZA
            nameLower.contains("sakura") || nameLower.contains("croissant") || nameLower.contains("ciabatta") -> IMG_ROTI_SAKURA
            nameLower.contains("kepang") || nameLower.contains("sourdough") || nameLower.contains("gandum") -> IMG_ROTI_KEPANG
            nameLower.contains("pisang") || nameLower.contains("brownies") || nameLower.contains("coklat") && !nameLower.contains("donat") && !nameLower.contains("donut") -> IMG_ROTI_PISANG_COKLAT
            nameLower.contains("meses") -> IMG_DONAT_MESES
            nameLower.contains("premium") || nameLower.contains("almond") -> IMG_DONAT_PREMIUM
            nameLower.contains("donat") || nameLower.contains("donut") || catLower.contains("donat") -> IMG_DONAT_BIASA
            nameLower.contains("hamper") || catLower.contains("hamper") -> IMG_HAMPERS
            else -> IMG_ROTI_ABON
        }
    }

    /**
     * Memuat gambar dari [url] ke [imageView] menggunakan memori cache dan background thread.
     * Selama proses unduh atau saat offline, menampilkan [fallbackResId] dengan rapi.
     */
    fun loadInto(
        imageView: ImageView,
        url: String?,
        fallbackResId: Int,
        fallbackPaddingDp: Int = 12,
        maxSizePx: Int = 512
    ) {
        val cleanUrl = url?.trim().orEmpty()
        imageView.tag = cleanUrl

        val parentContainer = imageView.parent as? View
        parentContainer?.clipToOutline = true

        if (cleanUrl.isEmpty()) {
            applyFallback(imageView, parentContainer, fallbackResId, fallbackPaddingDp)
            return
        }

        val cached = bitmapCache.get(cleanUrl)
        if (cached != null && !cached.isRecycled) {
            applyBitmap(imageView, parentContainer, cached)
            return
        }

        applyFallback(imageView, parentContainer, fallbackResId, fallbackPaddingDp)

        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                downloadSampledBitmap(cleanUrl, maxSizePx)
            }
            if (imageView.tag == cleanUrl && loaded != null) {
                bitmapCache.put(cleanUrl, loaded)
                applyBitmap(imageView, parentContainer, loaded)
            }
        }
    }

    private fun applyBitmap(imageView: ImageView, parentContainer: View?, bitmap: Bitmap) {
        parentContainer?.setPadding(0, 0, 0, 0)
        imageView.scaleType = ImageView.ScaleType.CENTER_CROP
        imageView.setImageBitmap(bitmap)
    }

    private fun applyFallback(
        imageView: ImageView,
        parentContainer: View?,
        fallbackResId: Int,
        fallbackPaddingDp: Int
    ) {
        val density = imageView.resources.displayMetrics.density
        val padPx = (fallbackPaddingDp * density).toInt()
        parentContainer?.setPadding(padPx, padPx, padPx, padPx)
        imageView.scaleType = ImageView.ScaleType.FIT_CENTER
        imageView.setImageResource(fallbackResId)
    }

    private fun downloadSampledBitmap(urlStr: String, maxSizePx: Int): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "ErlesBakeryAndroid/2.0")
            }
            if (conn.responseCode !in 200..299) return null

            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.isEmpty()) return null

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)

            var sampleSize = 1
            val longestSide = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
            while (longestSide / sampleSize > maxSizePx * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
