package farhan.zalfanudin.uts

import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import farhan.zalfanudin.uts.data.CartDatabaseHelper
import farhan.zalfanudin.uts.databinding.ActivityProductDetailBinding
import farhan.zalfanudin.uts.model.Product
import farhan.zalfanudin.uts.util.ProductImageLoader
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale

class ProductDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityProductDetailBinding

    private var productId: Int = 0
    private var productName: String = ""
    private var productCategory: String = "Bakery"
    private var productPrice: Double = 0.0
    private var productStock: Int = 0
    private var productDescription: String = ""
    private var productImageRes: Int = R.drawable.ic_bakery_item
    private var quantity: Int = 1
    private lateinit var cartDbHelper: CartDatabaseHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityProductDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        cartDbHelper = CartDatabaseHelper(this)

        // Status bar icon gelap agar jelas terlihat
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = true

        // Window insets agar header tidak ketutup status bar dan bottomBar tidak ketutup gestur HP
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.headerBar.setPadding(12, systemBars.top, 16, 0)
            binding.bottomBar.setPadding(16, 12, 16, systemBars.bottom + 12)
            insets
        }

        extractIntentData()
        setupViews()
        setupListeners()
    }

    private fun extractIntentData() {
        productId = intent.getIntExtra(EXTRA_ID, 0)
        productName = intent.getStringExtra(EXTRA_NAME) ?: "Produk Roti"
        productCategory = intent.getStringExtra(EXTRA_CATEGORY) ?: "Bakery"
        productPrice = intent.getDoubleExtra(EXTRA_PRICE, 0.0)
        productStock = intent.getIntExtra(EXTRA_STOCK, 1)
        productDescription = intent.getStringExtra(EXTRA_DESCRIPTION) ?: ""
        productImageRes = intent.getIntExtra(EXTRA_IMAGE_RES, R.drawable.ic_bakery_item)

        binding.tvDetailName.text = productName
        binding.tvDetailCategory.text = productCategory
        binding.tvDetailStock.text = "Stok: $productStock"
        binding.tvDetailPrice.text = "${formatRupiah(productPrice)} / pcs"
        binding.tvDetailDescription.text = productDescription
        val imageUrl = intent.getStringExtra(EXTRA_IMAGE_URL).orEmpty().ifEmpty {
            ProductImageLoader.resolveCatalogImageUrl(productName, productCategory)
        }
        ProductImageLoader.loadInto(
            imageView = binding.ivDetailProduct,
            url = imageUrl,
            fallbackResId = productImageRes,
            fallbackPaddingDp = 36,
            maxSizePx = 800
        )

        updateSubtotal()
    }

    private fun setupViews() {
        binding.tvQuantity.text = quantity.toString()
    }

    private fun setupListeners() {
        // Tombol Kembali
        binding.btnBack.setOnClickListener {
            finish()
        }

        // Tombol Minus
        binding.btnMinus.setOnClickListener {
            if (quantity > 1) {
                quantity--
                binding.tvQuantity.text = quantity.toString()
                updateSubtotal()
            }
        }

        // Tombol Plus
        binding.btnPlus.setOnClickListener {
            if (quantity < productStock) {
                quantity++
                binding.tvQuantity.text = quantity.toString()
                updateSubtotal()
            } else {
                Toast.makeText(this, "Maksimal stok tercapai ($productStock)", Toast.LENGTH_SHORT).show()
            }
        }

        // Tombol Tambah ke Keranjang (Insert SQLite via Coroutine Dispatchers.IO)
        binding.btnAddToCart.setOnClickListener {
            val product = Product(
                id = productId,
                name = productName,
                category = productCategory,
                price = productPrice,
                stock = productStock,
                description = productDescription,
                imageRes = productImageRes
            )
            lifecycleScope.launch {
                cartDbHelper.addToCartAsync(product, quantity)
                Toast.makeText(
                    this@ProductDetailActivity,
                    "$quantity x $productName berhasil ditambahkan ke keranjang!",
                    Toast.LENGTH_SHORT
                ).show()
                finish()
            }
        }
    }

    private fun updateSubtotal() {
        val total = productPrice * quantity
        binding.tvSubtotal.text = formatRupiah(total)
    }

    private fun formatRupiah(amount: Double): String {
        return "Rp " + NumberFormat.getNumberInstance(Locale.forLanguageTag("id-ID")).format(amount.toLong())
    }

    companion object {
        const val EXTRA_ID = "extra_id"
        const val EXTRA_NAME = "extra_name"
        const val EXTRA_CATEGORY = "extra_category"
        const val EXTRA_PRICE = "extra_price"
        const val EXTRA_STOCK = "extra_stock"
        const val EXTRA_DESCRIPTION = "extra_description"
        const val EXTRA_IMAGE_RES = "extra_image_res"
        const val EXTRA_IMAGE_URL = "extra_image_url"
    }
}
