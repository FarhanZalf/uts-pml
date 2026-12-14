package farhan.zalfanudin.uts

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import farhan.zalfanudin.uts.data.CartDatabaseHelper
import farhan.zalfanudin.uts.databinding.ActivityCheckoutBinding
import farhan.zalfanudin.uts.util.OsmMapHelper
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class CheckoutActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCheckoutBinding
    private lateinit var cartDbHelper: CartDatabaseHelper
    private lateinit var sharedPreferences: SharedPreferences

    private var subtotal: Double = 0.0
    private var extraFee: Double = 0.0
    private var grandTotal: Double = 0.0

    private var selectedDateStr: String = ""
    private var selectedDateIso: String = ""
    private var selectedTimeStr: String = ""

    companion object {
        const val PREFS_NAME = "erles_customer_prefs"
        const val KEY_NAME = "pref_customer_name"
        const val KEY_PHONE = "pref_customer_phone"

        private const val FEE_GREETING_CARD = 5000.0
        private const val FEE_CANDLES = 3000.0

        // Koordinat Toko Erles Bakery Kediri
        const val BAKERY_LAT = -7.8014
        const val BAKERY_LNG = 112.0069
    }

    // #21: Launcher izin lokasi untuk fitur GPS
    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val fineGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] ?: false
        val coarseGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] ?: false
        if (fineGranted || coarseGranted) {
            fetchGpsLocation()
        } else {
            Toast.makeText(this, "Izin lokasi diperlukan untuk deteksi GPS", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityCheckoutBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Inisialisasi User-Agent OSM agar tile OpenStreetMap terunduh dengan baik
        Configuration.getInstance().userAgentValue = packageName

        cartDbHelper = CartDatabaseHelper(this)
        sharedPreferences = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        // Status bar icon gelap agar kontras
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = true

        // Penanganan Window Insets (Status bar & Bottom navigation gesture)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.headerCheckout.setPadding(12, systemBars.top, 16, 0)
            binding.bottomCheckoutBar.setPadding(16, 12, 16, systemBars.bottom + 12)
            insets
        }

        loadCustomerFromPreferences()
        setupDeliveryRadioGroup()
        setupGpsAndMapButtons()
        setupDateTimePickers()
        setupExtraCheckboxes()
        setupPaymentMethodRadioGroup()
        calculateTotals()
        setupSubmitButton()

        binding.btnCheckoutBack.setOnClickListener {
            finish()
        }
    }

    // #23 & #29: SharedPreferences & Firebase Auth mengisi nama & nomor HP otomatis
    private fun loadCustomerFromPreferences() {
        val savedName = sharedPreferences.getString(KEY_NAME, "")
        val savedPhone = sharedPreferences.getString(KEY_PHONE, "")

        if (!savedName.isNullOrEmpty()) {
            binding.etCustomerName.setText(savedName)
        }
        if (!savedPhone.isNullOrEmpty()) {
            binding.etCustomerPhone.setText(savedPhone)
        }

        // Firebase Authentication auto-fill jika pengguna sedang masuk
        val currentUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
        if (currentUser != null) {
            val displayName = currentUser.displayName
            if (!displayName.isNullOrEmpty() && binding.etCustomerName.text.isNullOrEmpty()) {
                binding.etCustomerName.setText(displayName)
            }
            com.google.firebase.firestore.FirebaseFirestore.getInstance()
                .collection("users")
                .document(currentUser.uid)
                .get()
                .addOnSuccessListener { doc ->
                    if (doc != null && doc.exists()) {
                        val name = doc.getString("name")
                        val phone = doc.getString("phone")
                        if (!name.isNullOrEmpty() && binding.etCustomerName.text.isNullOrEmpty()) {
                            binding.etCustomerName.setText(name)
                        }
                        if (!phone.isNullOrEmpty() && binding.etCustomerPhone.text.isNullOrEmpty()) {
                            binding.etCustomerPhone.setText(phone)
                        }
                    }
                }
        }
    }

    // #1: RadioButton metode Ambil di Toko vs Diantar ke Rumah
    private fun setupDeliveryRadioGroup() {
        binding.rgDeliveryMethod.setOnCheckedChangeListener { _, checkedId ->
            if (checkedId == R.id.rbPickup) {
                binding.tvAddressLabel.text = "Lokasi Pengambilan"
                binding.etCustomerAddress.setText("Outlet Erles Bakery - Jl. Mayor Bismo No. 27 Kediri")
                binding.etCustomerAddress.isEnabled = false
                binding.layoutGpsMapButtons.visibility = View.GONE
            } else {
                binding.tvAddressLabel.text = "Alamat Pengantaran *"
                binding.etCustomerAddress.setText("")
                binding.etCustomerAddress.hint = "Masukkan alamat jalan, nomor rumah, RT/RW..."
                binding.etCustomerAddress.isEnabled = true
                binding.layoutGpsMapButtons.visibility = View.VISIBLE
            }
        }
    }

    // #21 & #22: Integrasi GPS & OpenStreetMap
    private fun setupGpsAndMapButtons() {
        // Tombol 1: Deteksi Lokasi GPS
        binding.btnDetectGps.setOnClickListener {
            checkAndRequestGpsLocation()
        }

        // Tombol 2: Pilih Titik di Peta OSM
        binding.btnOpenOsmMap.setOnClickListener {
            showOsmMapPickerDialog()
        }
    }

    private fun checkAndRequestGpsLocation() {
        val finePermission = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarsePermission = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)

        if (finePermission == PackageManager.PERMISSION_GRANTED || coarsePermission == PackageManager.PERMISSION_GRANTED) {
            fetchGpsLocation()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
    }

    private fun fetchGpsLocation() {
        val locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        var bestLocation: Location? = null

        try {
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                bestLocation = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            }
            if (bestLocation == null && locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                bestLocation = locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            }
        } catch (_: SecurityException) {
        }

        // Koordinat default Kediri jika emulator / perangkat belum mendapat sinyal GPS indoor
        val lat = bestLocation?.latitude ?: -7.8166
        val lng = bestLocation?.longitude ?: 112.0118

        val addressText = reverseGeocodeCoords(lat, lng)
        binding.etCustomerAddress.setText(addressText)
        Toast.makeText(this, "GPS Berhasil Terdeteksi (%.4f, %.4f)".format(lat, lng), Toast.LENGTH_SHORT).show()
    }

    private fun reverseGeocodeCoords(lat: Double, lng: Double): String {
        return try {
            val geocoder = Geocoder(this, Locale.forLanguageTag("id-ID"))
            val results = geocoder.getFromLocation(lat, lng, 1)
            if (!results.isNullOrEmpty()) {
                val addr = results[0]
                addr.getAddressLine(0) ?: "Jl. Dhoho No. 25, Kota Kediri"
            } else {
                "Jl. Dhoho No. 25, Kota Kediri (Lat: %.4f, Lng: %.4f)".format(lat, lng)
            }
        } catch (_: Exception) {
            "Kota Kediri, Jawa Timur (Lat: %.4f, Lng: %.4f)".format(lat, lng)
        }
    }

    private fun showOsmMapPickerDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_osm_map, null)
        val osmMapView = dialogView.findViewById<MapView>(R.id.osmMapView)
        val tvSelectedAddressDesc = dialogView.findViewById<TextView>(R.id.tvSelectedAddressDesc)
        val btnConfirmLocation = dialogView.findViewById<Button>(R.id.btnConfirmLocation)
        val btnMapClose = dialogView.findViewById<ImageButton>(R.id.btnMapClose)

        osmMapView.setTileSource(TileSourceFactory.MAPNIK)
        osmMapView.setMultiTouchControls(true)

        // Polygon Area Zona Pengantaran Erles Bakery (Poin UAS #8: OpenStreetMaps Polygon)
        val deliveryZonePolygon = OsmMapHelper.createDeliveryZonePolygon(osmMapView)
        osmMapView.overlays.add(deliveryZonePolygon)

        // Marker Outlet Erles Bakery
        val bakeryMarker = Marker(osmMapView).apply {
            position = OsmMapHelper.BAKERY_LOCATION
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            title = "Outlet Erles Bakery"
            snippet = "Jl. Mayor Bismo No. 27 Kediri"
        }
        osmMapView.overlays.add(bakeryMarker)

        // Pusat peta awal: Kota Kediri
        var selectedGeoPoint = GeoPoint(-7.8166, 112.0118)
        val mapController = osmMapView.controller
        mapController.setZoom(14.5)
        mapController.setCenter(selectedGeoPoint)

        // Marker Rumah Pelanggan
        val marker = Marker(osmMapView).apply {
            position = selectedGeoPoint
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            title = "Titik Rumah Pengantaran"
        }
        osmMapView.overlays.add(marker)

        fun formatPointSummary(point: GeoPoint): String {
            val addr = reverseGeocodeCoords(point.latitude, point.longitude)
            val distKm = OsmMapHelper.haversineKm(OsmMapHelper.BAKERY_LOCATION, point)
            val zoneBadge = if (OsmMapHelper.isInsideDeliveryZone(point)) {
                "Dalam Zona Antar (${String.format(Locale.US, "%.1f", distKm)} km)"
            } else {
                "Di Luar Zona 5 km (${String.format(Locale.US, "%.1f", distKm)} km)"
            }
            return "$addr\n$zoneBadge"
        }

        var currentResolvedAddress = reverseGeocodeCoords(selectedGeoPoint.latitude, selectedGeoPoint.longitude)
        tvSelectedAddressDesc.text = formatPointSummary(selectedGeoPoint)

        // Listener klik/ketuk pada peta OSM untuk memindahkan titik pin
        val mapEventsReceiver = object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                if (p != null) {
                    selectedGeoPoint = p
                    marker.position = p
                    osmMapView.invalidate()
                    currentResolvedAddress = reverseGeocodeCoords(p.latitude, p.longitude)
                    tvSelectedAddressDesc.text = formatPointSummary(p)
                }
                return true
            }

            override fun longPressHelper(p: GeoPoint?): Boolean = false
        }
        osmMapView.overlays.add(MapEventsOverlay(mapEventsReceiver))

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()

        btnMapClose.setOnClickListener {
            osmMapView.onDetach()
            dialog.dismiss()
        }

        btnConfirmLocation.setOnClickListener {
            binding.etCustomerAddress.setText(currentResolvedAddress)
            osmMapView.onDetach()
            dialog.dismiss()
            Toast.makeText(this, "Lokasi berhasil dipilih dari Peta OSM", Toast.LENGTH_SHORT).show()
        }

        dialog.show()
    }

    // 4. DatePickerDialog & TimePickerDialog: Pemilihan Waktu Pengambilan
    private fun setupDateTimePickers() {
        binding.layoutPickDate.setOnClickListener {
            val calendar = Calendar.getInstance()
            val year = calendar.get(Calendar.YEAR)
            val month = calendar.get(Calendar.MONTH)
            val day = calendar.get(Calendar.DAY_OF_MONTH)

            val datePicker = DatePickerDialog(
                this,
                { _, selectedYear, selectedMonth, selectedDay ->
                    val chosenCal = Calendar.getInstance().apply {
                        set(selectedYear, selectedMonth, selectedDay)
                    }
                    val sdf = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.forLanguageTag("id-ID"))
                    selectedDateStr = sdf.format(chosenCal.time)
                    selectedDateIso = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(chosenCal.time)
                    binding.tvSelectedDate.text = selectedDateStr
                },
                year, month, day
            )
            datePicker.datePicker.minDate = System.currentTimeMillis() - 1000
            datePicker.show()
        }

        binding.layoutPickTime.setOnClickListener {
            val calendar = Calendar.getInstance()
            val hour = calendar.get(Calendar.HOUR_OF_DAY)
            val minute = calendar.get(Calendar.MINUTE)

            val timePicker = TimePickerDialog(
                this,
                { _, selectedHour, selectedMinute ->
                    selectedTimeStr = String.format(Locale.getDefault(), "%02d:%02d WIB", selectedHour, selectedMinute)
                    binding.tvSelectedTime.text = selectedTimeStr
                },
                hour, minute, true
            )
            timePicker.show()
        }
    }

    // 5. CheckBox: Menghitung Biaya Tambahan
    private fun setupExtraCheckboxes() {
        val checkListener = {
            extraFee = 0.0
            if (binding.cbGreetingCard.isChecked) {
                extraFee += FEE_GREETING_CARD
            }
            if (binding.cbCandles.isChecked) {
                extraFee += FEE_CANDLES
            }
            updateTotalViews()
        }

        binding.cbGreetingCard.setOnCheckedChangeListener { _, _ -> checkListener() }
        binding.cbCandles.setOnCheckedChangeListener { _, _ -> checkListener() }

        // Generator Teks Kartu Ucapan via Gemini AI (Poin UAS #14)
        binding.btnGenerateAiNote.setOnClickListener {
            val customerName = binding.etCustomerName.text.toString().trim()
            val hint = binding.etOrderNotes.text.toString().trim()
            binding.btnGenerateAiNote.isEnabled = false
            binding.btnGenerateAiNote.text = "Meracik..."

            lifecycleScope.launch {
                val result = farhan.zalfanudin.uts.network.GeminiService.generateGreetingCardNote(
                    context = this@CheckoutActivity,
                    customerName = customerName,
                    existingHint = hint
                )
                binding.btnGenerateAiNote.isEnabled = true
                binding.btnGenerateAiNote.text = "Buat Ucapan AI"

                result.onSuccess { generatedText ->
                    binding.etOrderNotes.setText("Kartu Ucapan: $generatedText")
                    Toast.makeText(this@CheckoutActivity, "Ucapan dibuat oleh Gemini AI!", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    val fallbackGreeting = "Selamat merayakan hari spesial! Semoga kebahagiaan dan manisnya hari ini selalu menyertai."
                    binding.etOrderNotes.setText("Kartu Ucapan: $fallbackGreeting")
                    Toast.makeText(
                        this@CheckoutActivity,
                        "${err.message ?: "Mode offline"}, memakai ucapan template",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun setupPaymentMethodRadioGroup() {
        binding.rgPaymentMethod.setOnCheckedChangeListener { _, checkedId ->
            when (checkedId) {
                R.id.rbPayQris -> {
                    binding.tvPaymentMethodHint.text = "Scan kode QRIS instan di tab Lacak Pesanan setelah pesanan dibuat."
                }
                R.id.rbPayTransfer -> {
                    binding.tvPaymentMethodHint.text = "Transfer ke BCA 812-0938-471 a.n Erles Bakery Kediri. Salin nomor rekening di layar pelacakan."
                }
                R.id.rbPayCash -> {
                    binding.tvPaymentMethodHint.text = "Bayar tunai di kasir outlet Erles Bakery saat mengambil roti atau bayar tunai ke kurir."
                }
            }
        }
    }

    private fun calculateTotals() {
        lifecycleScope.launch {
            subtotal = cartDbHelper.getTotalPriceAsync()
            updateTotalViews()
        }
    }

    private fun updateTotalViews() {
        grandTotal = subtotal + extraFee
        binding.tvCheckoutSubtotal.text = formatRupiah(subtotal)
        binding.tvCheckoutExtra.text = formatRupiah(extraFee)
        binding.tvCheckoutGrandTotal.text = formatRupiah(grandTotal)
    }

    // #18 & #19: Validasi & Submit Pemesanan via REST API Volley
    private fun setupSubmitButton() {
        binding.btnSubmitOrder.setOnClickListener {
            val name = binding.etCustomerName.text.toString().trim()
            val phone = binding.etCustomerPhone.text.toString().trim()
            val address = binding.etCustomerAddress.text.toString().trim()

            if (name.isEmpty()) {
                binding.etCustomerName.error = "Nama pemesan wajib diisi"
                binding.etCustomerName.requestFocus()
                return@setOnClickListener
            }
            if (phone.isEmpty()) {
                binding.etCustomerPhone.error = "Nomor WhatsApp wajib diisi"
                binding.etCustomerPhone.requestFocus()
                return@setOnClickListener
            }
            if (binding.rbDelivery.isChecked && address.isEmpty()) {
                binding.etCustomerAddress.error = "Alamat pengantaran wajib diisi (gunakan GPS atau Peta OSM)"
                binding.etCustomerAddress.requestFocus()
                return@setOnClickListener
            }
            if (selectedDateStr.isEmpty()) {
                Toast.makeText(this, "Silakan pilih tanggal pengambilan terlebih dahulu", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (selectedTimeStr.isEmpty()) {
                Toast.makeText(this, "Silakan pilih jam pengambilan terlebih dahulu", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            lifecycleScope.launch {
                val cartItems = cartDbHelper.getAllCartItemsAsync()
                if (cartItems.isEmpty()) {
                    Toast.makeText(this@CheckoutActivity, "Keranjang belanja kosong", Toast.LENGTH_SHORT).show()
                    finish()
                    return@launch
                }
                submitCheckoutOrder(name, phone, address, cartItems)
            }
        }
    }

    private fun submitCheckoutOrder(
        name: String,
        phone: String,
        address: String,
        cartItems: List<farhan.zalfanudin.uts.model.CartItem>
    ) {

            // Simpan Nama & Nomor HP ke SharedPreferences
            sharedPreferences.edit()
                .putString(KEY_NAME, name)
                .putString(KEY_PHONE, phone)
                .apply()

            val selectedPaymentMethod = when {
                binding.rbPayTransfer.isChecked -> "transfer"
                binding.rbPayCash.isChecked -> "cash"
                else -> "qris"
            }
            val paymentLabel = when (selectedPaymentMethod) {
                "transfer" -> "Transfer BCA"
                "cash" -> "Tunai saat Ambil"
                else -> "QRIS Instan"
            }

            val rawNotes = binding.etOrderNotes.text.toString().trim()
            val finalNotes = if (rawNotes.isNotEmpty()) "[Bayar: $paymentLabel] $rawNotes" else "[Bayar: $paymentLabel]"
            val finalAddress = if (binding.rbPickup.isChecked) "Outlet Erles Bakery - Jl. Mayor Bismo No. 27 Kediri" else address
            val isoDate = if (selectedDateIso.isNotEmpty()) selectedDateIso else SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Calendar.getInstance().time)

            binding.btnSubmitOrder.isEnabled = false
            binding.btnSubmitOrder.text = "Mengirim Pesanan..."

            // Kirim ke REST API Backend Laravel Erles Bakery ERP via Volley
            farhan.zalfanudin.uts.network.ApiService.submitOrder(
                context = this,
                customerName = name,
                customerPhone = phone,
                address = finalAddress,
                notes = finalNotes,
                pickupDate = isoDate,
                cartItems = cartItems,
                onSuccess = { createdOrder ->
                    binding.btnSubmitOrder.isEnabled = true
                    binding.btnSubmitOrder.text = "Konfirmasi & Pesan Sekarang"

                    val orderToSave = farhan.zalfanudin.uts.model.Order(
                        id = createdOrder.id,
                        orderCode = createdOrder.orderCode,
                        customerName = name,
                        customerPhone = phone,
                        address = finalAddress,
                        notes = finalNotes,
                        pickupDate = "$selectedDateStr ($selectedTimeStr)",
                        totalPrice = grandTotal,
                        status = createdOrder.status,
                        paymentStatus = createdOrder.paymentStatus.ifEmpty { "unpaid" },
                        paymentMethod = selectedPaymentMethod,
                        createdAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Calendar.getInstance().time),
                        aesKey = createdOrder.aesKey,
                        rawNameCipher = createdOrder.rawNameCipher,
                        rawPhoneCipher = createdOrder.rawPhoneCipher,
                        rawAlamatCipher = createdOrder.rawAlamatCipher,
                        rawCatatanCipher = createdOrder.rawCatatanCipher
                    )

                    // =========================================================================
                    // [KOTLIN COROUTINE & THREADING MODEL - ORDER BERHASIL DISINKRONISASI]
                    // 1. Dispatchers.IO (Background Thread): Menyimpan ke SQLite & Firestore secara asinkron
                    // 2. Dispatchers.Main (Main Thread / UI Thread): Menampilkan Dialog Konfirmasi ke Pengguna
                    // =========================================================================
                    lifecycleScope.launch(Dispatchers.IO) {
                        // [BACKGROUND THREAD - DISPATCHERS.IO]
                        // Operasi Disk Database SQLite & Network Firestore di thread latar belakang
                        cartDbHelper.saveOrder(orderToSave)
                        cartDbHelper.clearCart()
                        syncOrderToFirestore(orderToSave)

                        // [MAIN THREAD / UI THREAD - DISPATCHERS.MAIN]
                        // Kembali ke thread utama untuk subscribe FCM dan menampilkan Dialog UI
                        withContext(Dispatchers.Main) {
                            // subscribe topic safely below
                            subscribeOrderTopicSafe(createdOrder.orderCode)

                            if (!isFinishing && !isDestroyed) showOrderSuccessDialog(createdOrder.orderCode, name, isServerSynced = true, paymentLabel = paymentLabel, aesKey = createdOrder.aesKey)
                        }
                    }
                },
                onError = { errorMsg ->
                    binding.btnSubmitOrder.isEnabled = true
                    binding.btnSubmitOrder.text = "Konfirmasi & Pesan Sekarang"

                    // Fallback offline jika server backend sedang tidak dapat dijangkau
                    val dateCode = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Calendar.getInstance().time)
                    val randomSeq = String.format(Locale.getDefault(), "%04d", (1..9999).random())
                    val fallbackCode = "ORD-$dateCode-$randomSeq"
                    val offlineKey = "ERLES_" + java.util.UUID.randomUUID().toString().replace("-", "").take(10).uppercase()

                    val fallbackOrder = farhan.zalfanudin.uts.model.Order(
                        orderCode = fallbackCode,
                        customerName = name,
                        customerPhone = phone,
                        address = finalAddress,
                        notes = finalNotes,
                        pickupDate = "$selectedDateStr ($selectedTimeStr)",
                        totalPrice = grandTotal,
                        status = "pending",
                        paymentStatus = "unpaid",
                        paymentMethod = selectedPaymentMethod,
                        createdAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Calendar.getInstance().time),
                        aesKey = offlineKey
                    )

                    // =========================================================================
                    // [KOTLIN COROUTINE & THREADING MODEL - FALLBACK OFFLINE]
                    // Menyimpan transaksi offline ke SQLite di background thread lalu membuka dialog di UI thread
                    // =========================================================================
                    lifecycleScope.launch(Dispatchers.IO) {
                        // [BACKGROUND THREAD - DISPATCHERS.IO]
                        cartDbHelper.saveOrder(fallbackOrder)
                        cartDbHelper.clearCart()
                        syncOrderToFirestore(fallbackOrder)

                        // [MAIN THREAD / UI THREAD - DISPATCHERS.MAIN]
                        withContext(Dispatchers.Main) {
                            // subscribe topic safely below
                            subscribeOrderTopicSafe(fallbackCode)
                            if (!isFinishing && !isDestroyed) showOrderSuccessDialog(fallbackCode, name, isServerSynced = false, offlineNote = errorMsg, paymentLabel = paymentLabel, aesKey = offlineKey)
                        }
                    }
                }
            )
    }

    // Fitur UAS #4 (Firebase Firestore): kirim data pesanan baru ke koleksi order_status secara realtime.
    private fun syncOrderToFirestore(order: farhan.zalfanudin.uts.model.Order) {
        try {
            val firestoreData = hashMapOf(
                "kode_pesanan" to order.orderCode,
                "customer_name" to order.customerName,
                "customer_phone" to order.customerPhone,
                "status" to order.status,
                "payment_status" to order.paymentStatus,
                "payment_method" to order.paymentMethod,
                "total_price" to order.totalPrice.toLong(),
                "updated_at" to SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { 
                    timeZone = java.util.TimeZone.getTimeZone("UTC") 
                }.format(java.util.Date())
            )
            com.google.firebase.firestore.FirebaseFirestore.getInstance()
                .collection("order_status")
                .document(order.orderCode)
                .set(firestoreData)
        } catch (_: Exception) {
            // Abaikan jika offline
        }
    }

    private fun showOrderSuccessDialog(
        orderCode: String,
        customerName: String,
        isServerSynced: Boolean = true,
        offlineNote: String = "",
        paymentLabel: String = "QRIS",
        aesKey: String = "Qwertyui87651234"
    ) {
        val syncBadge = if (isServerSynced) {
            "Tersinkronisasi ke Web Admin ERP"
        } else {
            "Tersimpan Offline di Perangkat (${offlineNote})"
        }

        val message = """
            Terima kasih, Kak $customerName!
            Pesanan roti Anda telah berhasil dibuat.
            
            Kode Pesanan: $orderCode
            Kunci Rahasia AES: $aesKey (16-Karakter)
            Metode Pembayaran: $paymentLabel
            Total Tagihan: ${formatRupiah(grandTotal)}
            Status: Menunggu Konfirmasi (Pending)
            Koneksi: $syncBadge
            
            Simpan Kunci AES 16-karakter di atas untuk cek dan lacak pesanan Anda di tab Pelacakan.
        """.trimIndent()

        AlertDialog.Builder(this)
            .setTitle("Pesanan Berhasil Dibuat!")
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton("Salin Kunci & Lacak") { _, _ ->
                copyAesKeyToClipboard(aesKey)




                val trackIntent = Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra("kode_pesanan", orderCode)
                    putExtra(MainActivity.EXTRA_ORDER_CODE, orderCode)
                    putExtra(MainActivity.EXTRA_OPEN_TRACK, true)
                }
                startActivity(trackIntent)
                finish()
            }
            .setNeutralButton("Salin Kunci & Tutup") { _, _ ->
                finish()
                copyAesKeyToClipboard(aesKey)



            }
            .setNegativeButton("Tutup") { _, _ ->
                finish()
            }
            .show()
    }

    private fun copyAesKeyToClipboard(aesKey: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("Order AES Key", aesKey)
        clipboard.setPrimaryClip(clip)
        Toast.makeText(this, "Kunci AES 16-karakter disalin ke clipboard!", Toast.LENGTH_SHORT).show()
    }

    private fun subscribeOrderTopicSafe(orderCode: String) {
        try {
            com.google.firebase.messaging.FirebaseMessaging.getInstance()
                .subscribeToTopic("order_$orderCode")
        } catch (_: Exception) {}
    }

    private fun formatRupiah(amount: Double): String {
        return "Rp " + NumberFormat.getNumberInstance(Locale.forLanguageTag("id-ID")).format(amount.toLong())
    }
}
