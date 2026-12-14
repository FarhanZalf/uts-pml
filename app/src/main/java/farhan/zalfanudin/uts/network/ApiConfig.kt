package farhan.zalfanudin.uts.network

import android.content.Context

/**
 * Konfigurasi Endpoint REST API Erles Bakery ERP.
 * Default untuk Android Emulator: http://10.0.2.2:8000/api
 * Mendukung SharedPreferences jika ingin diarahkan ke IP LAN PC (misal: http://192.168.1.10:8000/api).
 */
// Fitur UAS #1 (Integrasi Web & DB): konfigurasi base URL REST API backend Laravel untuk USB atau Wi-Fi LAN.
object ApiConfig {

    private const val PREFS_NAME = "erles_api_prefs"
    private const val KEY_BASE_URL = "pref_base_url"

    // Host backend PC (USB adb reverse: 127.0.0.1:8000 / LAN Wi-Fi: 192.168.48.125:8000):
    const val DEFAULT_BASE_URL = "http://127.0.0.1:8000/api"
    const val LAN_BASE_URL = "http://192.168.1.25:8000/api"

    fun getBaseUrl(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val url = prefs.getString(KEY_BASE_URL, DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL
        if (url.contains("192.168.1.78") || url.contains("192.168.0.196")) {
            setBaseUrl(context, DEFAULT_BASE_URL)
            return DEFAULT_BASE_URL
        }
        return url
    }

    fun setBaseUrl(context: Context, newUrl: String) {
        val cleanUrl = newUrl.trim().removeSuffix("/")
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_BASE_URL, cleanUrl).apply()
    }

    fun getCategoriesUrl(context: Context): String = "${getBaseUrl(context)}/categories"

    fun getProductsUrl(context: Context): String = "${getBaseUrl(context)}/products"

    fun getOrdersUrl(context: Context): String = "${getBaseUrl(context)}/orders"

    fun getTrackOrderUrl(context: Context, orderCode: String): String =
        "${getBaseUrl(context)}/orders/track/$orderCode"

    fun getOrderByKeyUrl(context: Context, aesKey: String): String =
        "${getBaseUrl(context)}/orders/by-key/$aesKey"

    fun getConfirmPaymentUrl(context: Context): String =
        "${getBaseUrl(context)}/orders/pay"
}
