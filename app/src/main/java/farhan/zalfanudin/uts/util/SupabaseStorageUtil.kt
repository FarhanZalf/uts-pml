package farhan.zalfanudin.uts.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

// Fitur UAS #7 (Supabase Storage): unggah foto bukti pembayaran ke bucket publik dan ambil URL publiknya.
object SupabaseStorageUtil {

    const val SUPABASE_URL = "https://qjkveuvuqdpxzoeocbqx.supabase.co"
    const val SUPABASE_ANON_KEY = "sb_publishable_PLDGK5XLYBLBCiZdPxXkow_tn-1XQCS"
    const val BUCKET_NAME = "storage"

    // =========================================================================
    // [MODEL 1: THREADING MANUAL DENGAN JAVA EXECUTOR & MAIN HANDLER]
    // =========================================================================
    // 1. Thread Latar Belakang (Worker Thread):
    //    Executors.newSingleThreadExecutor() mengeksekusi operasi upload & kompresi.
    // 2. Thread Utama (Main Thread / UI Thread):
    //    Handler(Looper.getMainLooper()) mem-posting callback kembali ke UI Thread.
    // =========================================================================
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * #33 & #26: Pengunggahan bukti transfer ke Supabase Storage
     */
    fun uploadPaymentProof(
        context: Context,
        imageUri: Uri,
        orderCode: String,
        onStart: () -> Unit,
        onSuccess: (publicUrl: String, bitmap: Bitmap) -> Unit,
        onError: (errorMessage: String, fallbackBitmap: Bitmap?) -> Unit
    ) {
        onStart()

        executor.execute {
            var scaledBitmap: Bitmap? = null
            try {
                // 1. Baca data gambar dari Uri Galeri / Kamera HP
                val inputStream: InputStream? = context.contentResolver.openInputStream(imageUri)
                if (inputStream == null) {
                    mainHandler.post { onError("Gagal membuka file gambar dari perangkat.", null) }
                    return@execute
                }

                val originalBitmap = BitmapFactory.decodeStream(inputStream)
                inputStream.close()

                if (originalBitmap == null) {
                    mainHandler.post { onError("Format gambar tidak dikenali.", null) }
                    return@execute
                }

                // 2. Optimasi resolusi bitmap agar hemat kuota & cepat terkirim
                scaledBitmap = scaleBitmapIfNeeded(originalBitmap, 1200)
                val byteArrayOutputStream = ByteArrayOutputStream()
                scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 85, byteArrayOutputStream)
                val imageBytes = byteArrayOutputStream.toByteArray()

                // 3. Susun nama file unik di Supabase
                val cleanOrderCode = orderCode.replace(Regex("[^a-zA-Z0-9-]"), "_")
                val fileName = "bukti_${cleanOrderCode}_${System.currentTimeMillis()}.jpg"

                // 4. Endpoint Supabase Storage: POST /storage/v1/object/{bucket}/{filename}
                val uploadEndpoint = "$SUPABASE_URL/storage/v1/object/$BUCKET_NAME/$fileName"
                val url = URL(uploadEndpoint)
                val conn = url.openConnection() as HttpURLConnection

                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.doInput = true
                conn.useCaches = false
                conn.connectTimeout = 15000
                conn.readTimeout = 15000

                // Header otentikasi resmi Supabase
                conn.setRequestProperty("apikey", SUPABASE_ANON_KEY)
                if (SUPABASE_ANON_KEY.startsWith("eyJ")) { conn.setRequestProperty("Authorization", "Bearer $SUPABASE_ANON_KEY") }
                conn.setRequestProperty("Content-Type", "image/jpeg")
                conn.setRequestProperty("x-upsert", "true")
                conn.setFixedLengthStreamingMode(imageBytes.size)

                // 5. Tulis binary gambar ke body request
                conn.outputStream.use { os ->
                    os.write(imageBytes)
                    os.flush()
                }

                val responseCode = conn.responseCode
                if (responseCode in 200..299) {
                    // Berhasil diunggah! Susun URL publik file di Supabase
                    val publicUrl = "$SUPABASE_URL/storage/v1/object/public/$BUCKET_NAME/$fileName"
                    mainHandler.post {
                        onSuccess(publicUrl, scaledBitmap)
                    }
                } else {
                    val errorBody = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                    mainHandler.post {
                        onError("Gagal mengunggah ke Supabase (HTTP $responseCode): $errorBody", scaledBitmap)
                    }
                }
                conn.disconnect()

            } catch (e: Exception) {
                mainHandler.post {
                    onError("Terjadi kesalahan koneksi cloud: ${e.localizedMessage ?: e.message}", scaledBitmap)
                }
            }
        }
    }

    private fun scaleBitmapIfNeeded(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= maxDimension && height <= maxDimension) return bitmap

        val ratio = width.toFloat() / height.toFloat()
        val newWidth: Int
        val newHeight: Int
        if (width > height) {
            newWidth = maxDimension
            newHeight = (maxDimension / ratio).toInt()
        } else {
            newHeight = maxDimension
            newWidth = (maxDimension * ratio).toInt()
        }
        return Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
    }

    // =========================================================================
    // [MODEL 2: ASYNCHRONOUS DENGAN KOTLIN COROUTINES (DISPATCHERS.IO & MAIN)]
    // =========================================================================
    // 1. Dispatchers.IO:
    //    Menjalankan proses kompresi gambar & koneksi HTTP Network I/O di Background Thread.
    // 2. Dispatchers.Main:
    //    Mem-posting hasil pemanggilan sukses/gagal ke Main Thread (UI Thread)
    //    secara deklaratif tanpa perlu manual Handler.
    // =========================================================================
    suspend fun uploadPaymentProofCoroutine(
        context: Context,
        imageUri: Uri,
        orderCode: String,
        onSuccess: (publicUrl: String, bitmap: Bitmap) -> Unit,
        onError: (errorMessage: String) -> Unit
    ) {
        // [BACKGROUND THREAD / COROUTINE WORKER - DISPATCHERS.IO]
        withContext(Dispatchers.IO) {
            try {
                val inputStream: InputStream? = context.contentResolver.openInputStream(imageUri)
                if (inputStream == null) {
                    // [MAIN THREAD] Callback error ke UI Thread
                    withContext(Dispatchers.Main) { onError("Gagal membuka file gambar dari galeri.") }
                    return@withContext
                }

                val originalBitmap = BitmapFactory.decodeStream(inputStream)
                inputStream.close()

                if (originalBitmap == null) {
                    withContext(Dispatchers.Main) { onError("Format gambar tidak dikenali.") }
                    return@withContext
                }

                val scaledBitmap = scaleBitmapIfNeeded(originalBitmap, maxDimension = 1280)
                val outputStream = ByteArrayOutputStream()
                scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 80, outputStream)
                val imageBytes = outputStream.toByteArray()

                val fileName = "bukti_${orderCode}_${System.currentTimeMillis()}.jpg"
                val uploadEndpoint = "$SUPABASE_URL/storage/v1/object/$BUCKET_NAME/$fileName"

                val url = URL(uploadEndpoint)
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                if (SUPABASE_ANON_KEY.startsWith("eyJ")) { conn.setRequestProperty("Authorization", "Bearer $SUPABASE_ANON_KEY") }
                conn.setRequestProperty("apikey", SUPABASE_ANON_KEY)
                conn.setRequestProperty("Content-Type", "image/jpeg")
                conn.doOutput = true

                conn.outputStream.use { os ->
                    os.write(imageBytes)
                    os.flush()
                }

                val responseCode = conn.responseCode
                if (responseCode in 200..299) {
                    val publicUrl = "$SUPABASE_URL/storage/v1/object/public/$BUCKET_NAME/$fileName"
                    // [MAIN THREAD / UI THREAD] Callback sukses kembali ke thread utama
                    withContext(Dispatchers.Main) {
                        onSuccess(publicUrl, scaledBitmap)
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        onError("Gagal mengunggah ke Supabase (HTTP $responseCode)")
                    }
                }
                conn.disconnect()
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onError("Terjadi kesalahan jaringan: ${e.localizedMessage ?: e.message}")
                }
            }
        }
    }
}
