package farhan.zalfanudin.uts.network

import android.content.Context
import android.util.Log
import com.android.volley.DefaultRetryPolicy
import com.android.volley.Request
import com.android.volley.toolbox.JsonObjectRequest
import farhan.zalfanudin.uts.R
import farhan.zalfanudin.uts.model.CartItem
import farhan.zalfanudin.uts.model.Category
import farhan.zalfanudin.uts.model.Order


import farhan.zalfanudin.uts.model.Product
import farhan.zalfanudin.uts.util.ProductImageLoader
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * #18 & #19: Komunikasi jaringan REST API Erles Bakery ERP menggunakan Android Volley.
 */
// Fitur UAS #1 (Integrasi Web & DB): komunikasi REST API katalog, checkout, pelacakan, dan pembayaran via Volley.
object ApiService {

    private const val TAG = "ApiService"
    private const val TIMEOUT_MS = 10000

    /**
     * Mengambil daftar kategori dari backend Laravel: GET /api/categories
     */
    fun getCategories(
        context: Context,
        onSuccess: (List<Category>) -> Unit,
        onError: (String) -> Unit
    ) {
        val url = ApiConfig.getCategoriesUrl(context)

        val request = object : JsonObjectRequest(
            Method.GET,
            url,
            null,
            { response ->
                try {
                    val categories = mutableListOf<Category>()
                    // Opsi default untuk menampilkan semua produk
                    categories.add(Category(id = 0, name = "Semua Kategori"))

                    val dataArray = response.optJSONArray("data") ?: JSONArray()
                    for (i in 0 until dataArray.length()) {
                        val item = dataArray.getJSONObject(i)
                        val id = item.optInt("id", i + 1)
                        val name = item.optString("name", "")
                        if (name.isNotEmpty()) {
                            categories.add(Category(id = id, name = name))
                        }
                    }
                    onSuccess(categories)
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing categories: ${e.message}", e)
                    onError("Gagal memproses data kategori dari server")
                }
            },
            { error ->
                val errorMsg = error.message ?: "Koneksi ke backend gagal"
                Log.e(TAG, "Volley getCategories error: $errorMsg")
                onError(errorMsg)
            }
        ) {
            override fun getHeaders(): MutableMap<String, String> {
                return mutableMapOf(
                    "Accept" to "application/json",
                    "Content-Type" to "application/json"
                )
            }
        }

        request.retryPolicy = DefaultRetryPolicy(
            TIMEOUT_MS,
            DefaultRetryPolicy.DEFAULT_MAX_RETRIES,
            DefaultRetryPolicy.DEFAULT_BACKOFF_MULT
        )

        VolleySingleton.getInstance(context).addToRequestQueue(request)
    }

    /**
     * Mengambil daftar produk dari backend Laravel: GET /api/products?per_page=50
     */
    fun getProducts(
        context: Context,
        search: String? = null,
        category: String? = null,
        onSuccess: (List<Product>) -> Unit,
        onError: (String) -> Unit
    ) {
        var url = "${ApiConfig.getProductsUrl(context)}?per_page=50"
        if (!search.isNullOrBlank()) {
            url += "&search=${java.net.URLEncoder.encode(search, "UTF-8")}"
        }
        if (!category.isNullOrBlank() && category != "Semua Kategori") {
            url += "&kategori=${java.net.URLEncoder.encode(category, "UTF-8")}"
        }

        val request = object : JsonObjectRequest(
            Method.GET,
            url,
            null,
            { response ->
                try {
                    val products = mutableListOf<Product>()
                    val dataArray = response.optJSONArray("data") ?: JSONArray()
                    for (i in 0 until dataArray.length()) {
                        val item = dataArray.getJSONObject(i)
                        val id = item.optInt("id", i + 1)
                        val name = item.optString("nama", item.optString("name", "Produk"))
                        val cat = item.optString("kategori", item.optString("category", "Roti"))
                        val price = item.optDouble("harga", item.optDouble("price", 0.0))
                        val stock = item.optInt("stok", item.optInt("stock", 0))
                        val desc = item.optString("deskripsi", item.optString("description", ""))
                        val rawGambar = item.optString("gambar", item.optString("image_url", ""))
                        val resolvedImageUrl = ProductImageLoader.resolveCatalogImageUrl(
                            productName = name,
                            category = cat,
                            rawApiGambar = rawGambar,
                            apiBaseUrl = ApiConfig.getBaseUrl(context)
                        )

                        products.add(
                            Product(
                                id = id,
                                name = name,
                                category = cat,
                                price = price,
                                stock = stock,
                                description = desc,


                                imageRes = R.drawable.ic_bakery_item,
                                imageUrl = resolvedImageUrl
                            )
                        )
                    }
                    onSuccess(products)
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing products: ${e.message}", e)
                    onError("Gagal memproses data produk dari server")
                }
            },
            { error ->
                val errorMsg = error.message ?: "Koneksi ke backend gagal"
                Log.e(TAG, "Volley getProducts error: $errorMsg")
                onError(errorMsg)
            }
        ) {
            override fun getHeaders(): MutableMap<String, String> {
                return mutableMapOf(
                    "Accept" to "application/json",
                    "Content-Type" to "application/json"
                )
            }
        }

        request.retryPolicy = DefaultRetryPolicy(
            TIMEOUT_MS,
            DefaultRetryPolicy.DEFAULT_MAX_RETRIES,
            DefaultRetryPolicy.DEFAULT_BACKOFF_MULT
        )

        VolleySingleton.getInstance(context).addToRequestQueue(request)
    }

    /**
     * Mengirim pesanan baru ke backend Laravel ERP: POST /api/orders
     * Sesuai kontrak API Erles Bakery ERP.
     */
    fun submitOrder(
        context: Context,
        customerName: String,
        customerPhone: String,
        address: String,
        notes: String,
        pickupDate: String,
        cartItems: List<CartItem>,
        onSuccess: (Order) -> Unit,
        onError: (String) -> Unit
    ) {
        val url = ApiConfig.getOrdersUrl(context)

        val payload = JSONObject().apply {
            put("customer_name", customerName)
            put("customer_phone", customerPhone)
            put("alamat", address)
            put("catatan", notes)
            put("tanggal_ambil", pickupDate)

            val itemsArray = JSONArray()
            for (item in cartItems) {
                val itemObj = JSONObject().apply {
                    put("product_id", item.productId)
                    put("qty", item.quantity)
                }
                itemsArray.put(itemObj)
            }
            put("items", itemsArray)
        }

        val request = object : JsonObjectRequest(
            Method.POST,
            url,
            payload,
            { response ->
                try {
                    val dataObj = response.optJSONObject("data")
                    if (dataObj != null) {
                        val orderCode = dataObj.optString("kode_pesanan", "")
                        val totalPrice = dataObj.optDouble("total_price", 0.0)
                        val status = dataObj.optString("status", "pending")
                        val paymentStatus = dataObj.optString("payment_status", "unpaid")
                        val createdAt = dataObj.optString("created_at", "")
                        val orderId = dataObj.optInt("id", 0)

                        val encInfo = dataObj.optJSONObject("encryption_info")
                        val aesKey = dataObj.optString("aes_key", "")
                            .ifEmpty { encInfo?.optString("aes_key", "Qwertyui87651234") ?: "Qwertyui87651234" }
                        val rawName = encInfo?.optString("raw_name_cipher", "") ?: ""
                        val rawPhone = encInfo?.optString("raw_phone_cipher", "") ?: ""
                        val rawAlamat = encInfo?.optString("raw_alamat_cipher", "") ?: ""
                        val rawCatatan = encInfo?.optString("raw_catatan_cipher", "") ?: ""

                        val createdOrder = Order(
                            id = orderId,
                            orderCode = orderCode,
                            customerName = customerName,
                            customerPhone = customerPhone,
                            address = address,
                            notes = notes,
                            pickupDate = pickupDate,
                            totalPrice = totalPrice,
                            status = status,
                            paymentStatus = paymentStatus,
                            createdAt = createdAt,
                            aesKey = aesKey,
                            rawNameCipher = rawName,
                            rawPhoneCipher = rawPhone,
                            rawAlamatCipher = rawAlamat,
                            rawCatatanCipher = rawCatatan
                        )
                        onSuccess(createdOrder)
                    } else {
                        val message = response.optString("message", "Pesanan berhasil dibuat")
                        onError(message)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing submitOrder response: ${e.message}", e)
                    onError("Gagal membaca respon pesanan dari server")
                }
            },
            { error ->
                var errorMsg = "Gagal mengirim pesanan ke server"
                try {
                    error.networkResponse?.data?.let { data ->
                        val respStr = String(data, Charsets.UTF_8)
                        val errorJson = JSONObject(respStr)
                        errorMsg = errorJson.optString("message", errorMsg)
                    }
                } catch (_: Exception) {}

                Log.e(TAG, "Volley submitOrder error: $errorMsg")
                onError(errorMsg)
            }
        ) {
            override fun getHeaders(): MutableMap<String, String> {
                return mutableMapOf(
                    "Accept" to "application/json",
                    "Content-Type" to "application/json"
                )
            }
        }

        request.retryPolicy = DefaultRetryPolicy(
            TIMEOUT_MS,
            0, // Tidak retry otomatis untuk operasi POST pesanan agar tidak double order
            DefaultRetryPolicy.DEFAULT_BACKOFF_MULT
        )

        VolleySingleton.getInstance(context).addToRequestQueue(request)
    }

    /**
     * Melacak status pesanan publik via HTTP: GET /api/orders/track/{orderCode}
     */
    fun trackOrder(
        context: Context,
        orderCode: String,
        onSuccess: (Order) -> Unit,
        onError: (String) -> Unit
    ) {
        val url = ApiConfig.getTrackOrderUrl(context, orderCode.trim())

        val request = object : JsonObjectRequest(
            Method.GET,
            url,
            null,
            { response ->
                try {
                    val dataObj = response.optJSONObject("data")
                    if (dataObj != null) {
                        val code = dataObj.optString("kode_pesanan", orderCode)
                        val customerName = dataObj.optString("customer_name", "")
                        val customerPhone = dataObj.optString("customer_phone", "")
                        val address = dataObj.optString("alamat", "")
                        val notes = dataObj.optString("catatan", "")
                        val pickupDate = dataObj.optString("tanggal_ambil", "")
                        val totalPrice = dataObj.optDouble("total_price", 0.0)
                        val status = dataObj.optString("status", "pending")
                        val paymentStatus = dataObj.optString("payment_status", "unpaid")
                        val createdAt = dataObj.optString("created_at", "")
                        val orderId = dataObj.optInt("id", 0)

                        val encInfo = dataObj.optJSONObject("encryption_info")
                        val aesKey = dataObj.optString("aes_key", "")
                            .ifEmpty { encInfo?.optString("aes_key", "Qwertyui87651234") ?: "Qwertyui87651234" }
                        val rawName = encInfo?.optString("raw_name_cipher", "") ?: ""
                        val rawPhone = encInfo?.optString("raw_phone_cipher", "") ?: ""
                        val rawAlamat = encInfo?.optString("raw_alamat_cipher", "") ?: ""
                        val rawCatatan = encInfo?.optString("raw_catatan_cipher", "") ?: ""

                        val trackedOrder = Order(
                            id = orderId,
                            orderCode = code,
                            customerName = customerName,
                            customerPhone = customerPhone,
                            address = address,
                            notes = notes,
                            pickupDate = pickupDate,
                            totalPrice = totalPrice,
                            status = status,
                            paymentStatus = paymentStatus,
                            createdAt = createdAt,
                            aesKey = aesKey,
                            rawNameCipher = rawName,
                            rawPhoneCipher = rawPhone,
                            rawAlamatCipher = rawAlamat,
                            rawCatatanCipher = rawCatatan
                        )
                        onSuccess(trackedOrder)
                    } else {
                        onError("Data pesanan tidak ditemukan")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing trackOrder response: ${e.message}", e)
                    onError("Gagal memproses data pelacakan dari server")
                }
            },
            { error ->
                val errorMsg = error.message ?: "Pesanan tidak ditemukan di server"
                Log.e(TAG, "Volley trackOrder error: $errorMsg")
                onError(errorMsg)
            }
        ) {
            override fun getHeaders(): MutableMap<String, String> {
                return mutableMapOf(
                    "Accept" to "application/json",
                    "Content-Type" to "application/json"
                )
            }
        }

        request.retryPolicy = DefaultRetryPolicy(
            TIMEOUT_MS,
            DefaultRetryPolicy.DEFAULT_MAX_RETRIES,
            DefaultRetryPolicy.DEFAULT_BACKOFF_MULT
        )

        VolleySingleton.getInstance(context).addToRequestQueue(request)
    }

    /**
     * Melacak status pesanan publik langsung menggunakan Kunci AES 16-Karakter: GET /api/orders/by-key/{aesKey}
     */
    fun trackOrderByAesKey(
        context: Context,
        aesKey: String,
        onSuccess: (Order) -> Unit,
        onError: (String) -> Unit
    ) {
        val url = ApiConfig.getOrderByKeyUrl(context, aesKey.trim())

        val request = object : JsonObjectRequest(
            Method.GET,
            url,
            null,
            { response ->
                try {
                    val dataObj = response.optJSONObject("data")
                    if (dataObj != null) {
                        val code = dataObj.optString("kode_pesanan", "")
                        val customerName = dataObj.optString("customer_name", "")
                        val customerPhone = dataObj.optString("customer_phone", "")
                        val address = dataObj.optString("alamat", "")
                        val notes = dataObj.optString("catatan", "")
                        val pickupDate = dataObj.optString("tanggal_ambil", "")
                        val totalPrice = dataObj.optDouble("total_price", 0.0)
                        val status = dataObj.optString("status", "pending")
                        val paymentStatus = dataObj.optString("payment_status", "unpaid")
                        val createdAt = dataObj.optString("created_at", "")
                        val orderId = dataObj.optInt("id", 0)

                        val encInfo = dataObj.optJSONObject("encryption_info")
                        val key = dataObj.optString("aes_key", "")
                            .ifEmpty { encInfo?.optString("aes_key", aesKey) ?: aesKey }
                        val rawName = encInfo?.optString("raw_name_cipher", "") ?: ""
                        val rawPhone = encInfo?.optString("raw_phone_cipher", "") ?: ""
                        val rawAlamat = encInfo?.optString("raw_alamat_cipher", "") ?: ""
                        val rawCatatan = encInfo?.optString("raw_catatan_cipher", "") ?: ""

                        val trackedOrder = Order(
                            id = orderId,
                            orderCode = code,
                            customerName = customerName,
                            customerPhone = customerPhone,
                            address = address,
                            notes = notes,
                            pickupDate = pickupDate,
                            totalPrice = totalPrice,
                            status = status,
                            paymentStatus = paymentStatus,
                            createdAt = createdAt,
                            aesKey = key,
                            rawNameCipher = rawName,
                            rawPhoneCipher = rawPhone,
                            rawAlamatCipher = rawAlamat,
                            rawCatatanCipher = rawCatatan
                        )
                        onSuccess(trackedOrder)
                    } else {
                        onError("Pesanan dengan Kunci AES ini tidak ditemukan")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing trackOrderByAesKey response: ${e.message}", e)
                    onError("Gagal memproses data pelacakan dari server")
                }
            },
            { error ->
                var errorMsg = "Pesanan dengan Kunci AES tersebut tidak ditemukan di server"
                try {
                    error.networkResponse?.data?.let { data ->
                        val respStr = String(data, Charsets.UTF_8)
                        val errorJson = JSONObject(respStr)
                        errorMsg = errorJson.optString("message", errorMsg)
                    }
                } catch (_: Exception) {}
                Log.e(TAG, "Volley trackOrderByAesKey error: $errorMsg")
                onError(errorMsg)
            }
        ) {
            override fun getHeaders(): MutableMap<String, String> {
                return mutableMapOf(
                    "Accept" to "application/json",
                    "Content-Type" to "application/json"
                )
            }
        }

        request.retryPolicy = DefaultRetryPolicy(
            TIMEOUT_MS,
            DefaultRetryPolicy.DEFAULT_MAX_RETRIES,
            DefaultRetryPolicy.DEFAULT_BACKOFF_MULT
        )

        VolleySingleton.getInstance(context).addToRequestQueue(request)
    }

    /**
     * Mengirim konfirmasi pembayaran ke backend Laravel ERP: POST /api/orders/pay
     */
    fun confirmPayment(
        context: Context,
        orderCode: String,
        amount: Double,
        method: String,
        buktiBayarUrl: String? = null,
        onSuccess: (Order) -> Unit,
        onError: (String) -> Unit
    ) {
        val url = ApiConfig.getConfirmPaymentUrl(context)

        val payload = JSONObject().apply {
            put("kode_pesanan", orderCode)
            put("nominal", amount)
            put("metode", method.lowercase(Locale.getDefault()))
            put("tipe", "lunas")
            put("catatan", "Pembayaran dari Aplikasi Mobile")
            if (!buktiBayarUrl.isNullOrBlank()) { put("bukti_bayar", buktiBayarUrl) }
        }

        val request = object : JsonObjectRequest(
            Method.POST,
            url,
            payload,
            { response ->
                try {
                    val dataObj = response.optJSONObject("data")
                    if (dataObj != null) {
                        val code = dataObj.optString("kode_pesanan", orderCode)
                        val customerName = dataObj.optString("customer_name", "")
                        val customerPhone = dataObj.optString("customer_phone", "")
                        val address = dataObj.optString("alamat", "")
                        val notes = dataObj.optString("catatan", "")
                        val pickupDate = dataObj.optString("tanggal_ambil", "")
                        val totalPrice = dataObj.optDouble("total_price", amount)
                        val status = dataObj.optString("status", "pending")
                        val paymentStatus = dataObj.optString("payment_status", "paid")
                        val createdAt = dataObj.optString("created_at", "")
                        val orderId = dataObj.optInt("id", 0)

                        val updatedOrder = Order(
                            id = orderId,
                            orderCode = code,
                            customerName = customerName,
                            customerPhone = customerPhone,
                            address = address,
                            notes = notes,
                            pickupDate = pickupDate,
                            totalPrice = totalPrice,
                            status = status,
                            paymentStatus = paymentStatus,
                            paymentMethod = method,
                            createdAt = createdAt
                        )
                        onSuccess(updatedOrder)
                    } else {
                        val message = response.optString("message", "Pembayaran berhasil dicatat")
                        onError(message)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing confirmPayment response: ${e.message}", e)
                    onError("Gagal membaca respon pembayaran dari server")
                }
            },
            { error ->
                var errorMsg = "Gagal mengirim konfirmasi pembayaran ke server"
                try {
                    error.networkResponse?.data?.let { data ->
                        val respStr = String(data, Charsets.UTF_8)
                        val errorJson = JSONObject(respStr)
                        errorMsg = errorJson.optString("message", errorMsg)
                    }
                } catch (_: Exception) {}

                Log.e(TAG, "Volley confirmPayment error: $errorMsg")
                onError(errorMsg)
            }
        ) {
            override fun getHeaders(): MutableMap<String, String> {
                return mutableMapOf(
                    "Accept" to "application/json",
                    "Content-Type" to "application/json"
                )
            }
        }

        request.retryPolicy = DefaultRetryPolicy(
            TIMEOUT_MS,
            0,
            DefaultRetryPolicy.DEFAULT_BACKOFF_MULT
        )

        VolleySingleton.getInstance(context).addToRequestQueue(request)
    }

    /**
     * Verifikasi & Dekripsi Pesanan dengan Kunci AES 16-Karakter ke Backend: POST /api/orders/verify-key
     */
    fun verifyOrderKey(
        context: Context,
        orderCode: String,
        aesKey: String,
        onSuccess: (JSONObject) -> Unit,
        onError: (String) -> Unit
    ) {
        val url = "${ApiConfig.getBaseUrl(context)}/orders/verify-key"
        val payload = JSONObject().apply {
            put("kode_pesanan", orderCode.trim())
            put("aes_key", aesKey.trim())
        }

        val request = object : JsonObjectRequest(
            Method.POST,
            url,
            payload,
            { response ->
                if (response.optBoolean("success", false)) {
                    val data = response.optJSONObject("data") ?: JSONObject()
                    onSuccess(data)
                } else {
                    onError(response.optString("message", "Kunci AES tidak cocok"))
                }
            },
            { error ->
                var errorMsg = "Kunci AES 16-karakter SALAH atau gagal diverifikasi!"
                try {
                    error.networkResponse?.data?.let { data ->
                        val respStr = String(data, Charsets.UTF_8)
                        val errorJson = JSONObject(respStr)
                        errorMsg = errorJson.optString("message", errorMsg)
                    }
                } catch (_: Exception) {}
                onError(errorMsg)
            }
        ) {
            override fun getHeaders(): MutableMap<String, String> {
                return mutableMapOf(
                    "Accept" to "application/json",
                    "Content-Type" to "application/json"
                )
            }
        }

        request.retryPolicy = DefaultRetryPolicy(
            TIMEOUT_MS,
            0,
            DefaultRetryPolicy.DEFAULT_BACKOFF_MULT
        )

        VolleySingleton.getInstance(context).addToRequestQueue(request)
    }
}
