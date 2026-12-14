package farhan.zalfanudin.uts.ai

import android.content.Context
import farhan.zalfanudin.uts.data.DummyData
import farhan.zalfanudin.uts.model.CartItem
import farhan.zalfanudin.uts.model.Product
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.roundToInt

/**
 * Prediksi waktu siap dan rekomendasi produk berbasis TensorFlow Lite.
 * Memuat model terlatih `assets/bakery_predictor.tflite` dan menjalankan inferensi
 * di background thread (Dispatchers.Default) untuk memprediksi:
 * 1. Estimasi waktu penyiapan & pengemasan pesanan (menit).
 * 2. Rekomendasi kategori/produk pelengkap berdasarkan komposisi keranjang belanja.
 */
object BakeryTflitePredictor {

    private const val MODEL_ASSET_NAME = "bakery_predictor.tflite"

    data class PredictionResult(
        val estimatedMinutes: Int,
        val recommendedCategoryLabel: String,
        val confidencePercent: Int,
        val recommendedProduct: Product,
        val reasonText: String
    )

    @Volatile
    private var cachedInterpreter: Interpreter? = null

    private fun getInterpreter(context: Context): Interpreter {
        val existing = cachedInterpreter
        if (existing != null) return existing
        synchronized(this) {
            val rechecked = cachedInterpreter
            if (rechecked != null) return rechecked
            val buffer = loadModelFile(context.applicationContext)
            val created = Interpreter(buffer)
            cachedInterpreter = created
            return created
        }
    }

    private fun loadModelFile(context: Context): MappedByteBuffer {
        val fd = context.assets.openFd(MODEL_ASSET_NAME)
        FileInputStream(fd.fileDescriptor).use { inputStream ->
            val fileChannel = inputStream.channel
            return fileChannel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
        }
    }

    suspend fun predictFromCartAsync(
        context: Context,
        cartItems: List<CartItem>,
        catalogProducts: List<Product> = DummyData.products
    ): PredictionResult? = withContext(Dispatchers.Default) {
        if (cartItems.isEmpty()) return@withContext null

        var rotiQty = 0
        var donatQty = 0
        var totalQty = 0
        var hasLargeLoyang = false
        var totalPrice = 0.0

        for (item in cartItems) {
            val cat = item.category.lowercase()
            when {
                cat.contains("donat") -> donatQty += item.quantity
                else -> rotiQty += item.quantity
            }
            totalQty += item.quantity
            totalPrice += item.price * item.quantity
            if (item.price >= 30000.0 || item.name.contains("loyang", ignoreCase = true)) {
                hasLargeLoyang = true
            }
        }

        val inputArray = arrayOf(
            floatArrayOf(
                (rotiQty / 30.0f).coerceIn(0f, 1f),
                (donatQty / 30.0f).coerceIn(0f, 1f),
                (totalQty / 50.0f).coerceIn(0f, 1f),
                if (hasLargeLoyang) 1.0f else 0.0f,
                (totalPrice.toFloat() / 500000.0f).coerceIn(0f, 1f)
            )
        )

        val interpreter = getInterpreter(context)

        // Deteksi indeks output secara dinamis berdasarkan dimensi tensor ([1,1] vs [1,3])
        var minutesOutputIndex = 0
        var upsellOutputIndex = 1
        for (i in 0 until interpreter.outputTensorCount) {
            val shape = interpreter.getOutputTensor(i).shape()
            if (shape.size >= 2 && shape[1] == 1) {
                minutesOutputIndex = i
            } else if (shape.size >= 2 && shape[1] == 3) {
                upsellOutputIndex = i
            }
        }

        val minutesOut = Array(1) { FloatArray(1) }
        val upsellOut = Array(1) { FloatArray(3) }
        val outputs = HashMap<Int, Any>().apply {
            put(minutesOutputIndex, minutesOut)
            put(upsellOutputIndex, upsellOut)
        }

        interpreter.runForMultipleInputsOutputs(arrayOf<Any>(inputArray), outputs)

        val predictedMinutes = (minutesOut[0][0] * 120.0f).roundToInt().coerceIn(10, 120)
        val probs = upsellOut[0]

        var bestClass = 0
        var bestProb = probs[0]
        for (c in 1..2) {
            if (probs[c] > bestProb) {
                bestProb = probs[c]
                bestClass = c
            }
        }

        val confidencePercent = (bestProb * 100f).roundToInt().coerceIn(1, 99)
        val existingProductIds = cartItems.map { it.productId }.toSet()
        val productsPool = if (catalogProducts.isNotEmpty()) catalogProducts else DummyData.products

        val (categoryLabel, recommendedProduct, reasonText) = when (bestClass) {
            0 -> {
                val pick = productsPool.firstOrNull {
                    it.category.equals("Donat", ignoreCase = true) && it.id !in existingProductIds
                } ?: productsPool.firstOrNull {
                    it.category.equals("Donat", ignoreCase = true)
                } ?: productsPool.first()
                Triple(
                    "Donat Pelengkap",
                    pick,
                    "Keranjang didominasi Roti Manis ($rotiQty pcs), cocok dipadukan dengan ${pick.name}."
                )
            }
            1 -> {
                val pick = productsPool.firstOrNull {
                    it.category.equals("Roti Manis", ignoreCase = true) &&
                        it.price < 30000.0 &&
                        it.id !in existingProductIds
                } ?: productsPool.firstOrNull {
                    it.category.equals("Roti Manis", ignoreCase = true)
                } ?: productsPool.first()
                Triple(
                    "Roti Manis Favorit",
                    pick,
                    "Keranjang banyak Donat ($donatQty pcs), lengkapi dengan ${pick.name}."
                )
            }
            else -> {
                val pick = productsPool.firstOrNull {
                    (it.name.contains("Loyang", ignoreCase = true) || it.price >= 30000.0) &&
                        it.id !in existingProductIds
                } ?: productsPool.firstOrNull {
                    it.name.contains("Loyang", ignoreCase = true) || it.price >= 30000.0
                } ?: productsPool.last()
                Triple(
                    "Paket Hantaran / Loyang",
                    pick,
                    "Total pesanan cukup besar ($totalQty item), pas untuk tambah ${pick.name}."
                )
            }
        }

        PredictionResult(
            estimatedMinutes = predictedMinutes,
            recommendedCategoryLabel = categoryLabel,
            confidencePercent = confidencePercent,
            recommendedProduct = recommendedProduct,
            reasonText = reasonText
        )
    }
}
