package farhan.zalfanudin.uts

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.PopupMenu
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import farhan.zalfanudin.uts.adapter.ProductAdapter
import farhan.zalfanudin.uts.data.CartDatabaseHelper
import farhan.zalfanudin.uts.data.DummyData
import farhan.zalfanudin.uts.databinding.DialogProductDetailBinding
import farhan.zalfanudin.uts.databinding.FragmentMenuBinding
import farhan.zalfanudin.uts.model.Product
import farhan.zalfanudin.uts.util.ProductImageLoader
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale

class MenuFragment : Fragment() {

    private var _binding: FragmentMenuBinding? = null
    private val binding get() = _binding!!

    private lateinit var cartDbHelper: CartDatabaseHelper
    private lateinit var productAdapter: ProductAdapter
    private var allProducts = mutableListOf<Product>()
    private var allCategories = mutableListOf<String>()
    private var displayedProducts = mutableListOf<Product>()
    private var selectedCategory: String = "Semua Kategori"
    private var searchQuery: String = ""

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMenuBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        cartDbHelper = CartDatabaseHelper(requireContext())
        allProducts = DummyData.products.toMutableList()
        allCategories = DummyData.categories.map { it.name }.toMutableList()

        setupListView()
        setupAutoCompleteSearch()
        setupCategorySpinner()
        setupSortPopupMenu()

        binding.btnOpenGeminiAi.setOnClickListener {
            startActivity(android.content.Intent(requireContext(), GeminiAssistantActivity::class.java))
        }
        binding.btnOpenWebView.setOnClickListener {
            startActivity(android.content.Intent(requireContext(), WebViewActivity::class.java))
        }

        // #18 & #19: Mengambil data katalog real-time dari REST API Laravel via Volley
        loadCategoriesFromApi()
        loadProductsFromApi()
    }

    private fun loadCategoriesFromApi() {
        farhan.zalfanudin.uts.network.ApiService.getCategories(
            requireContext(),
            onSuccess = { categories ->
                if (_binding != null && isAdded && categories.isNotEmpty()) {
                    allCategories.clear()
                    allCategories.addAll(categories.map { it.name })
                    setupCategorySpinner()
                }
            },
            onError = { _ ->
                // Tetap menggunakan DummyData kategori jika server offline
            }
        )
    }

    private fun loadProductsFromApi() {
        farhan.zalfanudin.uts.network.ApiService.getProducts(
            requireContext(),
            onSuccess = { products ->
                if (_binding != null && isAdded && products.isNotEmpty()) {
                    allProducts = products.toMutableList()
                    setupAutoCompleteSearch()
                    filterAndDisplayProducts()
                }
            },
            onError = { _ ->
                // Tetap menggunakan DummyData jika server offline
            }
        )
    }

    override fun onResume() {
        super.onResume()
        loadProductsFromApi()
    }

    // #9: Setup ListView Produk
    private fun setupListView() {
        displayedProducts = allProducts.toMutableList()

        productAdapter = ProductAdapter(
            context = requireContext(),
            productList = displayedProducts,
            // Saat kartu roti diklik: Munculkan Pop-up BottomSheet Detail
            onProductClick = { product ->
                showProductDetailBottomSheet(product)
            },
            // Saat tombol + Beli diklik: Langsung masuk ke keranjang tanpa ganti halaman
            onAddToCartClick = { product ->
                if (product.stock <= 0) {
                    Toast.makeText(requireContext(), "Maaf, stok ${product.name} sedang habis!", Toast.LENGTH_SHORT).show()
                    return@ProductAdapter
                }
                cartDbHelper.addToCart(product, 1)
                (activity as? MainActivity)?.updateCartBadge()
                Toast.makeText(
                    requireContext(),
                    "${product.name} (1 pcs) dimasukkan ke keranjang!",
                    Toast.LENGTH_SHORT
                ).show()
            }
        )

        binding.lvProducts.adapter = productAdapter
    }

    // Menampilkan Pop-up Detail Roti (BottomSheet Dialog)
    private fun showProductDetailBottomSheet(product: Product) {
        val bottomSheet = BottomSheetDialog(requireContext())
        val dialogBinding = DialogProductDetailBinding.inflate(layoutInflater)
        bottomSheet.setContentView(dialogBinding.root)

        var selectedQty = 1

        // Isi data produk
        dialogBinding.tvDialogName.text = product.name
        dialogBinding.tvDialogCategory.text = product.category
        dialogBinding.tvDialogStock.text = "Tersedia: ${product.stock} pcs"
        dialogBinding.tvDialogPrice.text = "${formatRupiah(product.price)} / pcs"
        dialogBinding.tvDialogDescription.text = product.description
        val dialogImgUrl = product.imageUrl.ifEmpty {
            ProductImageLoader.resolveCatalogImageUrl(product.name, product.category)
        }
        ProductImageLoader.loadInto(
            imageView = dialogBinding.ivDialogProduct,
            url = dialogImgUrl,
            fallbackResId = product.imageRes,
            fallbackPaddingDp = 14
        )
        dialogBinding.tvDialogQuantity.text = selectedQty.toString()
        dialogBinding.tvDialogSubtotal.text = formatRupiah(product.price * selectedQty)

        // Tombol Minus
        dialogBinding.btnDialogMinus.setOnClickListener {
            if (selectedQty > 1) {
                selectedQty--
                dialogBinding.tvDialogQuantity.text = selectedQty.toString()
                dialogBinding.tvDialogSubtotal.text = formatRupiah(product.price * selectedQty)
            }
        }

        // Tombol Plus
        dialogBinding.btnDialogPlus.setOnClickListener {
            if (selectedQty < product.stock) {
                selectedQty++
                dialogBinding.tvDialogQuantity.text = selectedQty.toString()
                dialogBinding.tvDialogSubtotal.text = formatRupiah(product.price * selectedQty)
            } else {
                Toast.makeText(requireContext(), "Stok maksimal tercapai (${product.stock})", Toast.LENGTH_SHORT).show()
            }
        }

        // Tombol Masukkan Keranjang di dalam Pop-up (Insert SQLite via Coroutine Dispatchers.IO)
        dialogBinding.btnDialogAddToCart.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                cartDbHelper.addToCartAsync(product, selectedQty)
                if (_binding != null && isAdded) {
                    (activity as? MainActivity)?.updateCartBadge()
                    Toast.makeText(
                        requireContext(),
                        "${selectedQty}x ${product.name} berhasil dimasukkan ke keranjang!",
                        Toast.LENGTH_SHORT
                    ).show()
                    bottomSheet.dismiss()
                }
            }
        }

        bottomSheet.show()
    }

    // #5: Setup AutoCompleteTextView (Pencarian Otomatis)
    private fun setupAutoCompleteSearch() {
        val productNames = allProducts.map { it.name }
        val searchAdapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_dropdown_item_1line,
            productNames
        )
        binding.actvSearch.setAdapter(searchAdapter)

        binding.actvSearch.setOnItemClickListener { _, _, position, _ ->
            searchQuery = searchAdapter.getItem(position).orEmpty()
            filterAndDisplayProducts()
        }

        binding.actvSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s.toString().trim()
                filterAndDisplayProducts()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    // #8: Setup Spinner (Filter Kategori Roti)
    private fun setupCategorySpinner() {
        val spinnerAdapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_item,
            allCategories
        )
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerCategory.adapter = spinnerAdapter

        // Pertahankan posisi pilihan kategori yang aktif
        val currentIndex = allCategories.indexOf(selectedCategory)
        if (currentIndex >= 0) {
            binding.spinnerCategory.setSelection(currentIndex)
        }

        binding.spinnerCategory.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedCategory = allCategories.getOrNull(position) ?: "Semua Kategori"
                filterAndDisplayProducts()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    // #12: Setup PopupMenu (Sortir Harga & Nama)
    private fun setupSortPopupMenu() {
        binding.btnSort.setOnClickListener { v ->
            val popup = PopupMenu(requireContext(), v)
            popup.menu.add(0, 1, 0, "Harga: Termurah")
            popup.menu.add(0, 2, 1, "Harga: Termahal")
            popup.menu.add(0, 3, 2, "Nama: A - Z")
            popup.menu.add(0, 4, 3, "Stok: Terbanyak")

            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> {
                        displayedProducts.sortBy { it.price }
                        binding.btnSort.text = "Termurah"
                    }
                    2 -> {
                        displayedProducts.sortByDescending { it.price }
                        binding.btnSort.text = "Termahal"
                    }
                    3 -> {
                        displayedProducts.sortBy { it.name }
                        binding.btnSort.text = "Nama A-Z"
                    }
                    4 -> {
                        displayedProducts.sortByDescending { it.stock }
                        binding.btnSort.text = "Stok"
                    }
                }
                productAdapter.updateData(displayedProducts)
                true
            }
            popup.show()
        }
    }

    private fun filterAndDisplayProducts() {
        var filtered = allProducts.toList()

        if (selectedCategory != "Semua Kategori") {
            filtered = filtered.filter { it.category.equals(selectedCategory, ignoreCase = true) }
        }

        if (searchQuery.isNotEmpty()) {
            filtered = filtered.filter { it.name.contains(searchQuery, ignoreCase = true) }
        }

        displayedProducts = filtered.toMutableList()
        productAdapter.updateData(displayedProducts)

        if (displayedProducts.isEmpty()) {
            binding.tvEmpty.visibility = View.VISIBLE
            binding.lvProducts.visibility = View.GONE
        } else {
            binding.tvEmpty.visibility = View.GONE
            binding.lvProducts.visibility = View.VISIBLE
        }
    }

    private fun formatRupiah(amount: Double): String {
        return "Rp " + NumberFormat.getNumberInstance(Locale.forLanguageTag("id-ID")).format(amount.toLong())
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
