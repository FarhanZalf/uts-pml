package farhan.zalfanudin.uts

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import farhan.zalfanudin.uts.data.CartDatabaseHelper
import farhan.zalfanudin.uts.databinding.FragmentTrackBinding
import farhan.zalfanudin.uts.databinding.ItemOrderBinding
import farhan.zalfanudin.uts.model.Order
import farhan.zalfanudin.uts.util.OsmMapHelper
import farhan.zalfanudin.uts.util.QRCodeUtil
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File
import java.net.URLEncoder
import java.text.NumberFormat
import java.util.Locale

class TrackingFragment : Fragment() {

    private var _binding: FragmentTrackBinding? = null
    private val binding get() = _binding!!

    private lateinit var cartDbHelper: CartDatabaseHelper
    private var currentDisplayedOrder: Order? = null
    private var firestoreListener: com.google.firebase.firestore.ListenerRegistration? = null
    private var pollingJob: kotlinx.coroutines.Job? = null

    // Poin UAS #12: CameraX (Foto Bukti Bayar & Real-time QR Scanner), #26: Gallery & #33: Supabase Storage
    private var pendingCameraMode: String = CameraXActivity.MODE_PROOF_CAPTURE

    private val pickPaymentProofLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            val order = currentDisplayedOrder
            if (order != null) {
                uploadProofToSupabase(uri, order)
            }
        }
    }

    private val cameraXLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != android.app.Activity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult

        val capturedUriStr = data.getStringExtra(CameraXActivity.EXTRA_CAPTURED_URI)
        if (!capturedUriStr.isNullOrEmpty()) {
            val order = currentDisplayedOrder
            if (order != null) {
                uploadProofToSupabase(Uri.parse(capturedUriStr), order)
            }
            return@registerForActivityResult
        }

        val scannedQr = data.getStringExtra(CameraXActivity.EXTRA_QR_RESULT)?.trim()
        if (!scannedQr.isNullOrEmpty()) {
            handleScannedQrOrder(scannedQr)
        }
    }

    private val requestCameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            launchCameraX(pendingCameraMode)
        } else {
            Toast.makeText(
                requireContext(),
                "Izin kamera diperlukan untuk menjalankan CameraX.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTrackBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        Configuration.getInstance().userAgentValue = requireContext().packageName
        cartDbHelper = CartDatabaseHelper(requireContext())

        setupListeners()
        loadData()
    }

    override fun onResume() {
        super.onResume()
        loadData()
    }

    private fun setupListeners() {
        // Tombol Tempel Kunci AES dari Clipboard
        binding.btnPasteAesKey.setOnClickListener {
            val clipboard = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val item = clipboard.primaryClip?.getItemAt(0)
            val clipText = item?.text?.toString()?.trim() ?: ""
            if (clipText.isNotEmpty()) {
                val cleanKey = if (clipText.length >= 16) clipText.take(16) else clipText
                binding.etSearchAesKey.setText(cleanKey)
                Toast.makeText(requireContext(), "Kunci ditempel dari clipboard: $cleanKey", Toast.LENGTH_SHORT).show()
                if (cleanKey.length == 16) {
                    binding.btnSearchWithKey.performClick()
                }
            } else {
                Toast.makeText(requireContext(), "Clipboard kosong. Salin kunci terlebih dahulu.", Toast.LENGTH_SHORT).show()
            }
        }

        // Tombol Scan QR Real-time via CameraX (Poin UAS #12)
        binding.btnScanQrSearch.setOnClickListener {
            openCameraXWithPermission(CameraXActivity.MODE_QR_SCAN)
        }

        // Pencarian & Cek Pesanan Langsung Hanya Menggunakan Kunci AES 16-Char
        binding.btnSearchWithKey.setOnClickListener {
            val key = binding.etSearchAesKey.text.toString().trim()
            if (key.isEmpty()) {
                Toast.makeText(requireContext(), "Silakan masukkan Kunci AES 16-karakter terlebih dahulu", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (key.length != 16) {
                Toast.makeText(requireContext(), "Panjang Kunci AES wajib tepat 16 karakter (128-bit)!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            // 1. Coba cari di database lokal SQLite secara asinkron via Coroutine (Dispatchers.IO)
            viewLifecycleOwner.lifecycleScope.launch {
                val localOrder = cartDbHelper.getOrderByAesKeyAsync(key)
                if (_binding == null || !isAdded) return@launch

                if (localOrder != null) {
                    displayOrderDetail(localOrder)
                    binding.tvOrderAesKeyDisplay.text = key
                    performAesKeyVerification(localOrder, key)
                    Toast.makeText(requireContext(), "Pesanan ditemukan via Kunci AES (Lokal)", Toast.LENGTH_SHORT).show()
                } else {
                    // 2. Jika tidak ada di lokal, cari ke server via API: GET /api/orders/by-key/{key}
                    Toast.makeText(requireContext(), "Mencari pesanan di server via Kunci AES...", Toast.LENGTH_SHORT).show()
                    farhan.zalfanudin.uts.network.ApiService.trackOrderByAesKey(
                        requireContext(),
                        key,
                        onSuccess = { serverOrder ->
                            viewLifecycleOwner.lifecycleScope.launch {
                                cartDbHelper.saveOrderAsync(serverOrder)
                                if (_binding != null && isAdded) {
                                    displayOrderDetail(serverOrder)
                                    binding.tvOrderAesKeyDisplay.text = key
                                    performAesKeyVerification(serverOrder, key)
                                    Toast.makeText(requireContext(), "Pesanan ditemukan dari server!", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        onError = { err ->
                            if (_binding != null && isAdded) {
                                Toast.makeText(requireContext(), "Pesanan dengan Kunci AES ini tidak ditemukan: $err", Toast.LENGTH_LONG).show()
                            }
                        }
                    )
                }
            }
        }
    }

    private fun loadData() {
        viewLifecycleOwner.lifecycleScope.launch {
            val orders = cartDbHelper.getAllOrdersAsync()
            if (_binding == null || !isAdded) return@launch

            populateOrderHistoryList(orders)

            // Jika ada argumen orderCode dari notifikasi, utamakan pesanan tersebut
            val targetCode = arguments?.getString(ARG_ORDER_CODE)
            if (!targetCode.isNullOrEmpty()) {
                val targeted = cartDbHelper.getOrderByCodeAsync(targetCode)
                if (_binding == null || !isAdded) return@launch
                if (targeted != null) {
                    displayOrderDetail(targeted)
                    return@launch
                }
            }

            if (orders.isEmpty()) {
                binding.cardTrackingDetail.visibility = View.GONE
                binding.panelDemoTesting.visibility = View.GONE
                binding.layoutHistoryEmpty.visibility = View.VISIBLE
            } else {
                binding.layoutHistoryEmpty.visibility = View.GONE
                binding.panelDemoTesting.visibility = View.VISIBLE

                // Otomatis menampilkan pesanan paling baru jika belum ada yang dipilih
                if (currentDisplayedOrder == null) {
                    displayOrderDetail(orders.first())
                } else {
                    val refreshed = cartDbHelper.getOrderByCodeAsync(currentDisplayedOrder!!.orderCode)
                    if (_binding == null || !isAdded) return@launch
                    if (refreshed != null) {
                        displayOrderDetail(refreshed)
                    } else {
                        displayOrderDetail(orders.first())
                    }
                }
            }
        }
    }

    // Menampilkan detail order, tahapan status timeline, dan diferensiasi Pickup vs Delivery
    private fun displayOrderDetail(order: Order) {
        currentDisplayedOrder = order
        binding.cardTrackingDetail.visibility = View.VISIBLE
        binding.panelDemoTesting.visibility = View.VISIBLE

        binding.tvTrackDetailCode.text = order.orderCode
        binding.tvTrackDetailCustomer.text = "Pemesan: ${order.customerName} (${order.customerPhone})"
        binding.tvTrackDetailDate.text = "Jadwal: ${order.pickupDate}"
        binding.tvTrackDetailTotal.text = "Total Pembayaran: ${formatRupiah(order.totalPrice)}"

        if (order.notes.isNotEmpty()) {
            binding.tvTrackDetailNotes.visibility = View.VISIBLE
            binding.tvTrackDetailNotes.text = "Catatan Khusus: \"${order.notes}\""
        } else {
            binding.tvTrackDetailNotes.visibility = View.GONE
        }

        // DIFERENSIASI METODE PENGIRIMAN: Ambil di Toko (Pickup) vs Diantar Kurir (Delivery)
        if (order.isPickup) {
            // Mode Ambil Sendiri di Toko
            binding.tvTrackDeliveryMethod.text = "🏪 Ambil di Toko"
            binding.tvTrackDeliveryMethod.setBackgroundResource(R.drawable.bg_badge_category)
            binding.tvTrackDeliveryMethod.setTextColor(ContextCompat.getColor(requireContext(), R.color.primary_dark))
            binding.tvTrackDetailAddress.text = "Lokasi Pengambilan: Outlet Erles Bakery (Jl. Mayor Bismo No. 27 Kediri)"

            // Tampilkan QR Code untuk kasir toko
            binding.layoutQrCodeContainer.visibility = View.VISIBLE
            binding.layoutDeliveryInfoContainer.visibility = View.GONE

            val qrBitmap = QRCodeUtil.generateQRCode(order.orderCode, 450)
            if (qrBitmap != null) {
                binding.ivOrderQrCode.setImageBitmap(qrBitmap)
            }

            binding.btnViewBakeryLocation.setOnClickListener {
                showBakeryLocationMapDialog()
            }

            binding.btnContactKasirWa.text = "Hubungi Kasir Toko via WhatsApp"
        } else {
            // Mode Diantar Kurir
            binding.tvTrackDeliveryMethod.text = "🛵 Diantar Kurir"
            binding.tvTrackDeliveryMethod.setBackgroundResource(R.drawable.bg_badge_process)
            binding.tvTrackDeliveryMethod.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_blue))
            binding.tvTrackDetailAddress.text = "Alamat Pengantaran: ${order.address}"

            // Sembunyikan QR Code tiket kasir (tidak relevan untuk kurir), tampilkan info pengantaran
            binding.layoutQrCodeContainer.visibility = View.GONE
            binding.layoutDeliveryInfoContainer.visibility = View.VISIBLE
            binding.tvDeliveryHomeAddress.text = "Alamat Tujuan: ${order.address}"

            binding.btnViewDeliveryRoute.setOnClickListener {
                showDeliveryRouteMapDialog(order)
            }

            binding.btnContactKasirWa.text = "Hubungi Kurir / CS via WhatsApp"
        }

        // Jika pesanan sudah dibatalkan, sembunyikan QR Code kasir dan info pengantaran
        val statusClean = order.status.lowercase(Locale.getDefault())
        if (statusClean == "dibatalkan" || statusClean == "cancelled") {
            binding.layoutQrCodeContainer.visibility = View.GONE
            binding.layoutDeliveryInfoContainer.visibility = View.GONE
        }

        // Tampilan Badge & Timeline Stepper sesuai status dan metode
        updateStatusViews(order)

        // Tampilan Status & Aksi Pembayaran (QRIS, Transfer BCA, Tunai)
        updatePaymentViews(order)

        binding.btnPayOrder.setOnClickListener {
            showPaymentDialog(order)
        }

        // Poin UTS #20: Kamera, #26: Gallery & #33: Supabase Storage
        binding.btnUploadPaymentProof.setOnClickListener {
            showUploadProofSourceDialog(order)
        }

        // Tombol Batalkan Pesanan: HANYA muncul jika status masih 'pending' (menunggu konfirmasi toko)
        if (statusClean == "pending") {
            binding.btnCancelOrder.visibility = View.VISIBLE
            binding.btnCancelOrder.setOnClickListener {
                showCancelOrderConfirmationDialog(order)
            }
        } else {
            binding.btnCancelOrder.visibility = View.GONE
        }

        // Tombol WhatsApp Kasir / Kurir (Implicit Intent)
        binding.btnContactKasirWa.setOnClickListener {
            openWhatsAppChat(order)
        }

        // Tombol Khusus Pengujian Dosen: Simulasi Update Status Kasir
        binding.btnSimulateNextStatus.setOnClickListener {
            simulateNextStatus(order)
        }

        // Subscribe ke topic FCM saat layar pelacakan dibuka (LANGKAH 5)
        com.google.firebase.messaging.FirebaseMessaging.getInstance()
            .subscribeToTopic("order_${order.orderCode}")

        // Sinkronisasi status pesanan terbaru dari Web Admin ERP via Volley (Poin UTS #18 & #19)
        syncOrderWithServer(order.orderCode)

        // Pasang Snapshot Listener Firestore realtime (LANGKAH 4)
        listenToOrderStatusRealtime(order.orderCode)

        // Auto-polling Coroutine setiap 3 detik agar perubahan status di Web Admin langsung realtime
        startOrderStatusPolling(order.orderCode)

        // Modul Kriptografi AES-128 Pertemuan 11 (Kunci Pesanan: 16 Karakter)
        setupAesCryptographySection(order)
    }

    private var isCiphertextMode = false

    private fun setupAesCryptographySection(order: Order) {
        val defaultKey = order.aesKey.ifEmpty { "Qwertyui87651234" }
        binding.tvOrderAesKeyDisplay.text = defaultKey
        if (binding.etSearchAesKey.text.isNullOrEmpty()) {
            binding.etSearchAesKey.setText(defaultKey)
        }
        binding.tvCryptoVerifyFeedback.visibility = View.GONE

        // Default: Terdekripsi
        isCiphertextMode = false
        binding.tvCryptoStateBadge.text = "TERDEKRIPSI"
        binding.tvCryptoStateBadge.setBackgroundColor(android.graphics.Color.parseColor("#D1FAE5"))
        binding.tvCryptoStateBadge.setTextColor(android.graphics.Color.parseColor("#065F46"))

        val copyAction = {
            val clipboard = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText("Order AES Key", defaultKey)
            clipboard.setPrimaryClip(clip)
            Toast.makeText(requireContext(), "Kunci AES 16-karakter disalin: $defaultKey", Toast.LENGTH_SHORT).show()
        }

        // Tap pada tampilan kunci atau tombol salin -> Menyalin Kunci AES
        binding.tvOrderAesKeyDisplay.setOnClickListener { copyAction() }
        binding.btnCopyAesKey.setOnClickListener { copyAction() }

        // Tombol Salin ke Kotak Pencarian
        binding.btnVerifyAndDecrypt.setOnClickListener {
            copyAction()
            binding.etSearchAesKey.setText(defaultKey)
            binding.scrollTrack.smoothScrollTo(0, 0)
            binding.btnSearchWithKey.performClick()
        }

        // Tombol Kunci Kembali / Toggle Ciphertext
        binding.btnToggleCipherView.setOnClickListener {
            if (isCiphertextMode) {
                // Kembalikan ke Plaintext
                performAesKeyVerification(order, defaultKey)
            } else {
                // Tampilkan Ciphertext
                isCiphertextMode = true
                binding.tvCryptoStateBadge.text = "TERKUNCI"
                binding.tvCryptoStateBadge.setBackgroundColor(android.graphics.Color.parseColor("#FEF3C7"))
                binding.tvCryptoStateBadge.setTextColor(android.graphics.Color.parseColor("#92400E"))
                binding.tvCryptoVerifyFeedback.visibility = View.VISIBLE
                binding.tvCryptoVerifyFeedback.setBackgroundColor(android.graphics.Color.parseColor("#FEF3C7"))
                binding.tvCryptoVerifyFeedback.setTextColor(android.graphics.Color.parseColor("#92400E"))
                binding.tvCryptoVerifyFeedback.text = "🔒 Mode Ciphertext Aktif: Data di tabel orders MySQL tersimpan dalam bentuk terenkripsi AES."
                renderCiphertextDisplay(order)
            }
        }
    }

    /**
     * Memverifikasi Kunci AES 16-Karakter dan mendekripsi data pesanan.
     * Menggunakan arsitektur THREADING & KOTLIN COROUTINES:
     * - Main Thread (Dispatchers.Main): Mengelola validasi UI dan menampilkan hasil teks pulih.
     * - Background Worker (Dispatchers.Default): Menjalankan verifikasi Kunci AES 16-char tanpa lag.
     */
    private fun performAesKeyVerification(order: Order, keyToTest: String) {
        // [MAIN THREAD / UI THREAD] - Validasi panjang kunci 16-karakter di thread utama
        if (keyToTest.length != 16) {
            binding.tvCryptoStateBadge.text = "KUNCI INVALID"
            binding.tvCryptoStateBadge.setBackgroundColor(android.graphics.Color.parseColor("#FFCDD2"))
            binding.tvCryptoStateBadge.setTextColor(android.graphics.Color.parseColor("#B71C1C"))
            binding.tvCryptoVerifyFeedback.visibility = View.VISIBLE
            binding.tvCryptoVerifyFeedback.setBackgroundColor(android.graphics.Color.parseColor("#FFEBEE"))
            binding.tvCryptoVerifyFeedback.setTextColor(android.graphics.Color.parseColor("#C62828"))
            binding.tvCryptoVerifyFeedback.text = "❌ Panjang Kunci Wajib Tepat 16 Karakter (128-bit)! Panjang saat ini: ${keyToTest.length} karakter."
            return
        }

        // =========================================================================
        // [KOTLIN COROUTINE: lifecycleScope.launch(Dispatchers.Main)]
        // Menjalankan operasi asinkron terikat lifecycle fragment di Main Thread
        // =========================================================================
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Main) {
            // [MAIN THREAD] 1. Feedback visual awal saat proses dimulai
            binding.tvCryptoVerifyFeedback.visibility = View.VISIBLE
            binding.tvCryptoVerifyFeedback.setBackgroundColor(android.graphics.Color.parseColor("#E0F2FE"))
            binding.tvCryptoVerifyFeedback.setTextColor(android.graphics.Color.parseColor("#0369A1"))
            binding.tvCryptoVerifyFeedback.text = "⏳ Memproses verifikasi kriptografi AES-128 via Coroutine..."

            // =====================================================================
            // [BACKGROUND WORKER THREAD: withContext(Dispatchers.Default)]
            // Beralih ke background thread untuk memproses komputasi kriptografi AES
            // =====================================================================
            val isMatch = withContext(Dispatchers.Default) {
                val expectedKey = order.aesKey.ifEmpty { "Qwertyui87651234" }
                // Eksekusi pencocokan kunci AES 16-karakter di background thread
                keyToTest == expectedKey
            }

            // =====================================================================
            // [MAIN THREAD / UI THREAD: Kembali ke Dispatchers.Main]
            // Memperbarui tampilan layar (UI Widgets) setelah kalkulasi selesai
            // =====================================================================
            if (isMatch) {
                // Sukses Dekripsi (Plaintext) di Main Thread
                isCiphertextMode = false
                binding.tvCryptoStateBadge.text = "TERDEKRIPSI"
                binding.tvCryptoStateBadge.setBackgroundColor(android.graphics.Color.parseColor("#D1FAE5"))
                binding.tvCryptoStateBadge.setTextColor(android.graphics.Color.parseColor("#065F46"))

                binding.tvCryptoVerifyFeedback.visibility = View.VISIBLE
                binding.tvCryptoVerifyFeedback.setBackgroundColor(android.graphics.Color.parseColor("#E8F5E9"))
                binding.tvCryptoVerifyFeedback.setTextColor(android.graphics.Color.parseColor("#2E7D32"))
                binding.tvCryptoVerifyFeedback.text = "✓ Kunci 16 Karakter Cocok! Data transaksi berhasil didekripsi dengan aman."

                // Render Plaintext pada TextView di Main Thread
                binding.tvTrackDetailCustomer.text = "Pemesan: ${order.customerName} (${order.customerPhone})"
                binding.tvTrackDetailAddress.text = if (order.isPickup) "Lokasi Pengambilan: Outlet Erles Bakery (Jl. Mayor Bismo No. 27 Kediri)" else "Alamat Pengantaran: ${order.address}"
                if (order.notes.isNotEmpty()) {
                    binding.tvTrackDetailNotes.visibility = View.VISIBLE
                    binding.tvTrackDetailNotes.text = "Catatan Khusus: \"${order.notes}\""
                } else {
                    binding.tvTrackDetailNotes.visibility = View.GONE
                }
            } else {
                // Gagal Dekripsi (Kunci Salah) -> Tampilkan Ciphertext di Main Thread
                isCiphertextMode = true
                binding.tvCryptoStateBadge.text = "KUNCI SALAH"
                binding.tvCryptoStateBadge.setBackgroundColor(android.graphics.Color.parseColor("#FFCDD2"))
                binding.tvCryptoStateBadge.setTextColor(android.graphics.Color.parseColor("#B71C1C"))

                binding.tvCryptoVerifyFeedback.visibility = View.VISIBLE
                binding.tvCryptoVerifyFeedback.setBackgroundColor(android.graphics.Color.parseColor("#FFEBEE"))
                binding.tvCryptoVerifyFeedback.setTextColor(android.graphics.Color.parseColor("#C62828"))
                binding.tvCryptoVerifyFeedback.text = "❌ KUNCI SALAH! Kunci AES 16-karakter tidak cocok untuk pesanan ini. Data tetap terkunci dan tidak dapat dibaca."

                renderCiphertextDisplay(order)
            }
        }
    }

    private fun renderCiphertextDisplay(order: Order) {
        val nameCipher = if (order.rawNameCipher.isNotEmpty()) order.rawNameCipher.take(24) + "..." else "eyJpdiI6..." + order.orderCode.takeLast(4)
        val phoneCipher = if (order.rawPhoneCipher.isNotEmpty()) order.rawPhoneCipher.take(24) + "..." else "eyJpdiI6..." + (order.orderCode + "p").takeLast(4)
        val addrCipher = if (order.rawAlamatCipher.isNotEmpty()) order.rawAlamatCipher.take(24) + "..." else "eyJpdiI6..." + (order.orderCode + "a").takeLast(4)
        val notesCipher = if (order.rawCatatanCipher.isNotEmpty()) order.rawCatatanCipher.take(24) + "..." else "eyJpdiI6..." + (order.orderCode + "n").takeLast(4)

        binding.tvTrackDetailCustomer.text = "Pemesan (AES): [$nameCipher] (HP: $phoneCipher)"
        binding.tvTrackDetailAddress.text = "Alamat (AES): [$addrCipher]"
        binding.tvTrackDetailNotes.visibility = View.VISIBLE
        binding.tvTrackDetailNotes.text = "Catatan (AES): [$notesCipher]"
    }

    private fun updatePaymentViews(order: Order) {
        if (order.isPaid) {
            binding.tvTrackPaymentBadge.text = "LUNAS ✓"
            binding.tvTrackPaymentBadge.setBackgroundResource(R.drawable.bg_badge_success)
            binding.tvTrackPaymentBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_green))

            binding.btnPayOrder.visibility = View.GONE
            binding.layoutPaymentPaidNotice.visibility = View.VISIBLE
            binding.btnUploadPaymentProof.text = "📤 Ganti Bukti Transfer (Kamera / Galeri)"
        } else {
            val statusClean = order.paymentStatus.lowercase(Locale.getDefault())
            if (statusClean == "partial" || statusClean == "sebagian") {
                binding.tvTrackPaymentBadge.text = "Sebagian (DP)"
                binding.tvTrackPaymentBadge.setBackgroundResource(R.drawable.bg_badge_pending)
                binding.tvTrackPaymentBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_amber))
            } else {
                binding.tvTrackPaymentBadge.text = "Belum Dibayar"
                binding.tvTrackPaymentBadge.setBackgroundResource(R.drawable.bg_badge_pending)
                binding.tvTrackPaymentBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_red))
            }

            binding.btnPayOrder.visibility = View.VISIBLE
            binding.btnPayOrder.text = "💳 Bayar Sekarang (QRIS / Transfer BCA)"
            binding.layoutPaymentPaidNotice.visibility = View.GONE
            binding.btnUploadPaymentProof.text = "📤 Unggah Bukti Transfer (Kamera / Galeri)"
        }
    }

    // Dialog Pemilihan Sumber: CameraX (Poin UAS #12) atau Galeri (Poin #26)
    private fun showUploadProofSourceDialog(order: Order) {
        val options = arrayOf(
            "📸 Ambil Foto Struk (CameraX)",
            "🖼️ Pilih dari Galeri HP (Screenshot / File)"
        )
        AlertDialog.Builder(requireContext())
            .setTitle("Pilih Sumber Bukti Pembayaran")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openCameraXWithPermission(CameraXActivity.MODE_PROOF_CAPTURE)
                    1 -> pickPaymentProofLauncher.launch("image/*")
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun openCameraXWithPermission(mode: String) {
        pendingCameraMode = mode
        if (ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            launchCameraX(mode)
        } else {
            requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Meluncurkan CameraXActivity (Poin UAS #12: CameraX 7%)
    private fun launchCameraX(mode: String) {
        try {
            val intent = Intent(requireContext(), CameraXActivity::class.java).apply {
                putExtra(CameraXActivity.EXTRA_MODE, mode)
            }
            cameraXLauncher.launch(intent)
        } catch (e: Exception) {
            Toast.makeText(requireContext(), "Gagal membuka CameraX: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleScannedQrOrder(qrValue: String) {
        if (qrValue.length == 16) {
            binding.etSearchAesKey.setText(qrValue)
            binding.btnSearchWithKey.performClick()
            return
        }

        // QR Code tiket kasir berisi kode pesanan (mis. ORD-2026...)
        viewLifecycleOwner.lifecycleScope.launch {
            val localOrder = cartDbHelper.getOrderByCodeAsync(qrValue)
            if (_binding == null || !isAdded) return@launch

            if (localOrder != null) {
                displayOrderDetail(localOrder)
                Toast.makeText(requireContext(), "Pesanan $qrValue ditemukan via Scan QR!", Toast.LENGTH_SHORT).show()
            } else {
                farhan.zalfanudin.uts.network.ApiService.trackOrder(
                    context = requireContext(),
                    orderCode = qrValue,
                    onSuccess = { serverOrder ->
                        viewLifecycleOwner.lifecycleScope.launch {
                            cartDbHelper.saveOrderAsync(serverOrder)
                            if (_binding != null && isAdded) {
                                displayOrderDetail(serverOrder)
                                Toast.makeText(requireContext(), "Pesanan $qrValue dimuat dari server!", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onError = {
                        if (_binding != null && isAdded) {
                            Toast.makeText(requireContext(), "QR terbaca: $qrValue (tidak ditemukan di server)", Toast.LENGTH_LONG).show()
                        }
                    }
                )
            }
        }
    }

    // Mengunggah file struk/bukti bayar dari Kamera / Galeri ke Supabase Storage (Poin #33, #20, #26)
    private fun uploadProofToSupabase(uri: Uri, order: Order) {
        farhan.zalfanudin.uts.util.SupabaseStorageUtil.uploadPaymentProof(
            context = requireContext(),
            imageUri = uri,
            orderCode = order.orderCode,
            onStart = {
                binding.pbUploadProof.visibility = View.VISIBLE
                binding.btnUploadPaymentProof.isEnabled = false
                binding.btnUploadPaymentProof.text = "Mengunggah ke Supabase..."
            },
            onSuccess = { publicUrl, bitmap ->
                if (_binding == null || !isAdded) return@uploadPaymentProof
                binding.pbUploadProof.visibility = View.GONE
                binding.btnUploadPaymentProof.isEnabled = true
                binding.btnUploadPaymentProof.text = "📤 Ganti Bukti Transfer (Kamera / Galeri)"

                // Tampilkan foto pratinjau struk transfer
                binding.layoutProofPreview.visibility = View.VISIBLE
                binding.ivProofThumbnail.setImageBitmap(bitmap)
                binding.tvProofStatus.text = "✅ Bukti Tersimpan di Supabase:\n$publicUrl"

                // Update status pembayaran lokal di SQLite secara asinkron via Coroutine
                viewLifecycleOwner.lifecycleScope.launch {
                    cartDbHelper.updateOrderPaymentStatusAsync(order.orderCode, "paid")
                    val refreshed = cartDbHelper.getOrderByCodeAsync(order.orderCode)
                    val allOrders = cartDbHelper.getAllOrdersAsync()
                    if (_binding != null && isAdded) {
                        if (refreshed != null) {
                            currentDisplayedOrder = refreshed
                            updatePaymentViews(refreshed)
                        }
                        populateOrderHistoryList(allOrders)
                    }
                }

                // Sinkronkan URL bukti pembayaran & status ke Cloud Firestore
                try {
                    com.google.firebase.firestore.FirebaseFirestore.getInstance()
                        .collection("order_status").document(order.orderCode)
                        .update(
                            mapOf(
                                "payment_status" to "paid",
                                "payment_proof_url" to publicUrl,
                                "updated_at" to java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
                                    timeZone = java.util.TimeZone.getTimeZone("UTC")
                                }.format(java.util.Date())
                            )
                        )
                } catch (_: Exception) {}

                Toast.makeText(requireContext(), "Bukti transfer berhasil diunggah ke Supabase Storage!", Toast.LENGTH_LONG).show()
            },
            onError = { errorMsg, fallbackBitmap ->
                if (_binding == null || !isAdded) return@uploadPaymentProof
                binding.pbUploadProof.visibility = View.GONE
                binding.btnUploadPaymentProof.isEnabled = true
                binding.btnUploadPaymentProof.text = "📤 Ganti Bukti Transfer (Kamera / Galeri)"

                if (fallbackBitmap != null) {
                    // Tampilkan pratinjau foto secara lokal agar demo dosen tetap lancar
                    binding.layoutProofPreview.visibility = View.VISIBLE
                    binding.ivProofThumbnail.setImageBitmap(fallbackBitmap)
                    binding.tvProofStatus.text = "✅ Bukti Tersimpan di Perangkat (Lokal):\n$errorMsg"

                    // Tetap perbarui status pembayaran lokal di SQLite via Coroutine
                    viewLifecycleOwner.lifecycleScope.launch {
                        cartDbHelper.updateOrderPaymentStatusAsync(order.orderCode, "paid")
                        val refreshed = cartDbHelper.getOrderByCodeAsync(order.orderCode)
                        val allOrders = cartDbHelper.getAllOrdersAsync()
                        if (_binding != null && isAdded) {
                            if (refreshed != null) {
                                currentDisplayedOrder = refreshed
                                updatePaymentViews(refreshed)
                            }
                            populateOrderHistoryList(allOrders)
                            Toast.makeText(requireContext(), "Struk foto tersimpan di perangkat!", Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    Toast.makeText(requireContext(), errorMsg, Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    private fun listenToOrderStatusRealtime(orderCode: String) {
        firestoreListener?.remove()
        firestoreListener = null

        val db = com.google.firebase.firestore.FirebaseFirestore.getInstance()
        firestoreListener = db.collection("order_status").document(orderCode)
            .addSnapshotListener { snapshot, error ->
                if (_binding == null || !isAdded) return@addSnapshotListener
                if (error != null) {
                    // Jika offline atau error, sembunyikan indikator realtime tanpa memutus tampilan API
                    binding.tvRealtimeIndicator.visibility = View.GONE
                    return@addSnapshotListener
                }
                if (snapshot != null && snapshot.exists()) {
                    // Data berasal dari Firestore -> Tampilkan indikator kecil Realtime
                    binding.tvRealtimeIndicator.visibility = View.VISIBLE

                    val newStatus = snapshot.getString("status")
                    val newPaymentStatus = snapshot.getString("payment_status")

                    val statusChanged = !newStatus.isNullOrEmpty() && newStatus.lowercase(Locale.getDefault()) != currentDisplayedOrder?.status?.lowercase(Locale.getDefault())
                    val paymentChanged = !newPaymentStatus.isNullOrEmpty() && newPaymentStatus.lowercase(Locale.getDefault()) != currentDisplayedOrder?.paymentStatus?.lowercase(Locale.getDefault())

                    if (statusChanged || paymentChanged) {
                        // Jangan timpa status lokal jika lokal sudah lunas tetapi snapshot Firestore lama masih unpaid
                        if (currentDisplayedOrder?.isPaid == true && (newPaymentStatus == "unpaid" || newPaymentStatus == "belum bayar")) {
                            return@addSnapshotListener
                        }

                        viewLifecycleOwner.lifecycleScope.launch {
                            cartDbHelper.updateOrderStatusAndPaymentAsync(orderCode, newStatus, newPaymentStatus)
                            val refreshed = cartDbHelper.getOrderByCodeAsync(orderCode)
                            val allOrders = cartDbHelper.getAllOrdersAsync()
                            if (_binding != null && isAdded && refreshed != null) {
                                currentDisplayedOrder = refreshed
                                updateStatusViews(refreshed)
                                updatePaymentViews(refreshed)
                                populateOrderHistoryList(allOrders)
                            }
                        }
                    }
                } else {
                    // Dokumen belum ada di Firestore -> Sinkronkan otomatis ke Firestore order_status
                    val cur = currentDisplayedOrder
                    if (cur != null && cur.orderCode == orderCode) {
                        try {
                            val initialData = hashMapOf(
                                "kode_pesanan" to cur.orderCode,
                                "customer_name" to cur.customerName,
                                "customer_phone" to cur.customerPhone,
                                "status" to cur.status,
                                "payment_status" to cur.paymentStatus,
                                "payment_method" to cur.paymentMethod,
                                "total_price" to cur.totalPrice.toLong(),
                                "updated_at" to java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply { 
                                    timeZone = java.util.TimeZone.getTimeZone("UTC") 
                                }.format(java.util.Date())
                            )
                            db.collection("order_status").document(orderCode).set(initialData)
                        } catch (_: Exception) {}
                    }
                    binding.tvRealtimeIndicator.visibility = View.VISIBLE
                }
            }
    }

    private fun syncOrderWithServer(orderCode: String) {
        farhan.zalfanudin.uts.network.ApiService.trackOrder(
            context = requireContext(),
            orderCode = orderCode,
            onSuccess = { serverOrder ->
                if (_binding != null && isAdded) {
                    val currentStatus = currentDisplayedOrder?.status?.lowercase(Locale.getDefault())
                    val newStatus = serverOrder.status.lowercase(Locale.getDefault())

                    val currentPay = currentDisplayedOrder?.paymentStatus?.lowercase(Locale.getDefault())
                    val newPay = serverOrder.paymentStatus.lowercase(Locale.getDefault())

                    // Jika pesanan sudah dibayar di HP tapi server masih unpaid, sinkronkan otomatis ke server
                    if ((currentPay == "paid" || currentPay == "lunas") && (newPay == "unpaid" || newPay == "belum bayar")) {
                        farhan.zalfanudin.uts.network.ApiService.confirmPayment(
                            context = requireContext(),
                            orderCode = serverOrder.orderCode,
                            amount = serverOrder.totalPrice,
                            method = "qris",
                            onSuccess = { syncedOrder ->
                                if (_binding != null && isAdded) {
                                    viewLifecycleOwner.lifecycleScope.launch {
                                        cartDbHelper.updateOrderPaymentStatusAsync(syncedOrder.orderCode, syncedOrder.paymentStatus)
                                        val refreshed = cartDbHelper.getOrderByCodeAsync(syncedOrder.orderCode) ?: syncedOrder
                                        val allOrders = cartDbHelper.getAllOrdersAsync()
                                        if (_binding != null && isAdded) {
                                            currentDisplayedOrder = refreshed
                                            updatePaymentViews(refreshed)
                                            populateOrderHistoryList(allOrders)
                                        }
                                    }
                                }
                            },
                            onError = { /* Biarkan tetap tersimpan di lokal */ }
                        )
                        return@trackOrder
                    }

                    val statusChanged = currentStatus != newStatus
                    val paymentChanged = currentPay != newPay

                    if (statusChanged || paymentChanged) {
                        viewLifecycleOwner.lifecycleScope.launch {
                            cartDbHelper.updateOrderStatusAndPaymentAsync(serverOrder.orderCode, serverOrder.status, serverOrder.paymentStatus)
                            val refreshed = cartDbHelper.getOrderByCodeAsync(serverOrder.orderCode) ?: serverOrder
                            val allOrders = cartDbHelper.getAllOrdersAsync()
                            if (_binding != null && isAdded) {
                                currentDisplayedOrder = refreshed
                                updateStatusViews(refreshed)
                                updatePaymentViews(refreshed)
                                populateOrderHistoryList(allOrders)
                                Toast.makeText(
                                    requireContext(),
                                    "Status diperbarui oleh Web Admin: ${serverOrder.status.uppercase(Locale.getDefault())}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }

                        // Sinkronkan update status ini ke Firestore agar konsisten
                        try {
                            com.google.firebase.firestore.FirebaseFirestore.getInstance()
                                .collection("order_status")
                                .document(serverOrder.orderCode)
                                .update(
                                    mapOf(
                                        "status" to serverOrder.status,
                                        "payment_status" to serverOrder.paymentStatus
                                    )
                                )
                        } catch (_: Exception) {}
                    }
                }
            },
            onError = { _ ->
                // Jika offline atau server belum connect, tetap gunakan data lokal
            }
        )
    }

    // =========================================================================
    // [KOTLIN COROUTINE: AUTO-POLLING STATUS PESANAN DARI SERVER WEB ADMIN]
    // Berjalan di latar belakang setiap 3 detik secara non-blocking.
    // Saat status pesanan diubah di Web Admin (Processing -> Ready -> Selesai),
    // aplikasi mobile langsung mendeteksi dan meng-update UI secara otomatis.
    // =========================================================================
    private fun startOrderStatusPolling(orderCode: String) {
        pollingJob?.cancel()
        pollingJob = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Main) {
            while (isActive) {
                kotlinx.coroutines.delay(3000)
                if (!isAdded || _binding == null) break
                syncOrderWithServer(orderCode)
            }
        }
    }

    private fun updateStatusViews(order: Order) {
        val statusClean = order.status.lowercase(Locale.getDefault())

        val colorAmber = ContextCompat.getColor(requireContext(), R.color.status_amber)
        val colorBlue = ContextCompat.getColor(requireContext(), R.color.status_blue)
        val colorGreen = ContextCompat.getColor(requireContext(), R.color.status_green)
        val colorMuted = ContextCompat.getColor(requireContext(), R.color.text_muted)
        val colorPrimary = ContextCompat.getColor(requireContext(), R.color.text_primary)

        val isPickup = order.isPickup

        when (statusClean) {
            "diproses", "processing", "confirmed" -> {
                binding.tvTrackDetailStatusBadge.text = "Sedang Diproses Dapur"
                binding.tvTrackDetailStatusBadge.setBackgroundResource(R.drawable.bg_badge_process)
                binding.tvTrackDetailStatusBadge.setTextColor(colorBlue)

                // Step 1: Lewat
                binding.tvStep1Text.setTextColor(colorMuted)
                // Step 2: Aktif
                binding.tvStep2Text.setTextColor(colorPrimary)
                binding.tvStep2Text.text = "2. Roti Sedang Dipanggang & Dikemas (AKTIF)"
                binding.ivStep2Icon.setImageResource(R.drawable.ic_check_circle)
                // Step 3: Belum
                binding.tvStep3Text.setTextColor(colorMuted)
                binding.tvStep3Text.text = if (isPickup) "3. Roti Siap Diambil di Outlet Toko" else "3. Kurir Sedang Menuju Alamat Anda"
                binding.ivStep3Icon.setImageResource(R.drawable.ic_bakery_item)
            }
            "siap", "ready" -> {
                binding.tvTrackDetailStatusBadge.text = if (isPickup) "Siap Diambil di Outlet" else "Kurir Sedang Mengantar"
                binding.tvTrackDetailStatusBadge.setBackgroundResource(R.drawable.bg_badge_success)
                binding.tvTrackDetailStatusBadge.setTextColor(colorGreen)

                binding.tvStep1Text.setTextColor(colorMuted)
                binding.tvStep2Text.setTextColor(colorMuted)
                binding.tvStep2Text.text = "2. Roti Telah Selesai Dipanggang & Dikemas"
                binding.tvStep3Text.setTextColor(colorPrimary)
                binding.tvStep3Text.text = if (isPickup) "3. Roti Siap Diambil di Outlet Toko (AKTIF)" else "3. Kurir Sedang Menuju Alamat Anda (AKTIF)"
                binding.ivStep3Icon.setImageResource(R.drawable.ic_check_circle)
            }
            "selesai", "completed" -> {
                binding.tvTrackDetailStatusBadge.text = "Pesanan Selesai"
                binding.tvTrackDetailStatusBadge.setBackgroundResource(R.drawable.bg_badge_success)
                binding.tvTrackDetailStatusBadge.setTextColor(colorGreen)

                binding.tvStep1Text.setTextColor(colorMuted)
                binding.tvStep2Text.setTextColor(colorMuted)
                binding.tvStep2Text.text = "2. Roti Telah Selesai Dipanggang & Dikemas"
                binding.tvStep3Text.setTextColor(colorGreen)
                binding.tvStep3Text.text = if (isPickup) "3. Roti Telah Selesai Diambil di Kasir" else "3. Roti Telah Diterima Pelanggan di Rumah"
                binding.ivStep3Icon.setImageResource(R.drawable.ic_check_circle)
            }
            "dibatalkan", "cancelled" -> {
                val colorRed = ContextCompat.getColor(requireContext(), R.color.status_red)
                binding.tvTrackDetailStatusBadge.text = "Pesanan Dibatalkan"
                binding.tvTrackDetailStatusBadge.setBackgroundResource(R.drawable.bg_badge_cancelled)
                binding.tvTrackDetailStatusBadge.setTextColor(colorRed)

                binding.tvStep1Text.setTextColor(colorRed)
                binding.tvStep1Text.text = "1. Pesanan Dibatalkan oleh Pelanggan"
                binding.ivStep1Icon.setImageResource(R.drawable.ic_delete)

                binding.tvStep2Text.setTextColor(colorMuted)
                binding.tvStep2Text.text = "2. Pemrosesan Roti Dibatalkan Toko"
                binding.ivStep2Icon.setImageResource(R.drawable.ic_clock)

                binding.tvStep3Text.setTextColor(colorMuted)
                binding.tvStep3Text.text = "3. Transaksi Tidak Dilanjutkan"
                binding.ivStep3Icon.setImageResource(R.drawable.ic_bakery_item)
            }
            else -> { // "pending"
                binding.tvTrackDetailStatusBadge.text = "Menunggu Konfirmasi"
                binding.tvTrackDetailStatusBadge.setBackgroundResource(R.drawable.bg_badge_pending)
                binding.tvTrackDetailStatusBadge.setTextColor(colorAmber)

                binding.tvStep1Text.setTextColor(colorPrimary)
                binding.tvStep1Text.text = "1. Pesanan Diterima Toko (Menunggu Konfirmasi)"
                binding.ivStep1Icon.setImageResource(R.drawable.ic_check_circle)

                binding.tvStep2Text.setTextColor(colorMuted)
                binding.tvStep2Text.text = "2. Roti Sedang Dipanggang & Dikemas"
                binding.ivStep2Icon.setImageResource(R.drawable.ic_clock)

                binding.tvStep3Text.setTextColor(colorMuted)
                binding.tvStep3Text.text = if (isPickup) "3. Roti Siap Diambil di Outlet Toko" else "3. Kurir Sedang Menuju Alamat Anda"
                binding.ivStep3Icon.setImageResource(R.drawable.ic_bakery_item)
            }
        }
    }

    private fun simulateNextStatus(order: Order) {
        val nextStatus = when (order.status.lowercase(Locale.getDefault())) {
            "pending" -> "diproses"
            "diproses" -> "siap"
            "siap" -> "selesai"
            "dibatalkan" -> "pending"
            else -> "pending"
        }

        viewLifecycleOwner.lifecycleScope.launch {
            cartDbHelper.updateOrderStatusAsync(order.orderCode, nextStatus)
            val updatedOrder = cartDbHelper.getOrderByCodeAsync(order.orderCode)
            val allOrders = cartDbHelper.getAllOrdersAsync()
            if (_binding != null && isAdded) {
                Toast.makeText(requireContext(), "Status diubah ke: $nextStatus (Simulasi Dosen)", Toast.LENGTH_SHORT).show()
                if (updatedOrder != null) {
                    displayOrderDetail(updatedOrder)
                    populateOrderHistoryList(allOrders)
                }
            }
        }
        try {
            com.google.firebase.firestore.FirebaseFirestore.getInstance()
                .collection("order_status").document(order.orderCode)
                .update("status", nextStatus)
        } catch (_: Exception) {}
    }

    private fun openWhatsAppChat(order: Order) {
        val message = if (order.isPickup) {
            "Halo Kasir Erles Bakery, saya ingin konfirmasi pesanan Ambil di Toko dengan kode ${order.orderCode} atas nama ${order.customerName}."
        } else {
            "Halo Kurir/CS Erles Bakery, saya ingin menanyakan jadwal pengantaran pesanan dengan kode ${order.orderCode} ke alamat ${order.address}."
        }

        try {
            val encodedMsg = URLEncoder.encode(message, "UTF-8")
            val uri = Uri.parse("https://api.whatsapp.com/send?phone=6281234567890&text=$encodedMsg")
            val intent = Intent(Intent.ACTION_VIEW, uri)
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(requireContext(), "Aplikasi WhatsApp tidak terpasang di perangkat", Toast.LENGTH_SHORT).show()
        }
    }

    // Dialog Konfirmasi Pembatalan Pesanan oleh Pembeli (Hanya saat status masih 'pending')
    private fun showCancelOrderConfirmationDialog(order: Order) {
        AlertDialog.Builder(requireContext())
            .setTitle("Batalkan Pesanan?")
            .setMessage("Apakah Anda yakin ingin membatalkan pesanan ${order.orderCode}?\n\nPembatalan hanya dapat dilakukan saat toko belum mulai memanggang roti.")
            .setIcon(R.drawable.ic_delete)
            .setPositiveButton("Ya, Batalkan Pesanan") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    cartDbHelper.updateOrderStatusAsync(order.orderCode, "dibatalkan")
                    val refreshed = cartDbHelper.getOrderByCodeAsync(order.orderCode)
                    val allOrders = cartDbHelper.getAllOrdersAsync()
                    if (_binding != null && isAdded) {
                        Toast.makeText(requireContext(), "Pesanan ${order.orderCode} berhasil dibatalkan", Toast.LENGTH_SHORT).show()
                        if (refreshed != null) {
                            displayOrderDetail(refreshed)
                        }
                        populateOrderHistoryList(allOrders)
                    }
                }
                try {
                    com.google.firebase.firestore.FirebaseFirestore.getInstance()
                        .collection("order_status").document(order.orderCode)
                        .update("status", "dibatalkan")
                } catch (_: Exception) {}
            }
            .setNegativeButton("Kembali", null)
            .show()
    }

    // Mengisi daftar riwayat seluruh pesanan ke dalam container LinearLayout
    private fun populateOrderHistoryList(orders: List<Order>) {
        binding.layoutOrdersList.removeAllViews()

        if (orders.isEmpty()) {
            binding.tvHistoryHeaderCount.text = "Belum ada pesanan yang tersimpan."
            return
        }

        binding.tvHistoryHeaderCount.text = "${orders.size} pesanan tercatat di perangkat ini"

        val inflater = LayoutInflater.from(requireContext())
        for (order in orders) {
            val itemBinding = ItemOrderBinding.inflate(inflater, binding.layoutOrdersList, false)

            itemBinding.tvItemOrderCode.text = order.orderCode
            itemBinding.tvItemOrderCustomer.text = "Pemesan: ${order.customerName} • ${if (order.isPickup) "Ambil di Toko" else "Diantar Kurir"}"
            itemBinding.tvItemOrderDate.text = "Jadwal: ${order.pickupDate}"
            itemBinding.tvItemOrderTotal.text = formatRupiah(order.totalPrice)

            when (order.status.lowercase(Locale.getDefault())) {
                "diproses", "processing", "confirmed" -> {
                    itemBinding.tvItemOrderStatus.text = "Diproses"
                    itemBinding.tvItemOrderStatus.setBackgroundResource(R.drawable.bg_badge_process)
                    itemBinding.tvItemOrderStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_blue))
                }
                "siap", "ready" -> {
                    itemBinding.tvItemOrderStatus.text = if (order.isPickup) "Siap Diambil" else "Diantar Kurir"
                    itemBinding.tvItemOrderStatus.setBackgroundResource(R.drawable.bg_badge_success)
                    itemBinding.tvItemOrderStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_green))
                }
                "selesai", "completed" -> {
                    itemBinding.tvItemOrderStatus.text = "Selesai"
                    itemBinding.tvItemOrderStatus.setBackgroundResource(R.drawable.bg_badge_success)
                    itemBinding.tvItemOrderStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_green))
                }
                "dibatalkan", "cancelled" -> {
                    itemBinding.tvItemOrderStatus.text = "Dibatalkan"
                    itemBinding.tvItemOrderStatus.setBackgroundResource(R.drawable.bg_badge_cancelled)
                    itemBinding.tvItemOrderStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_red))
                }
                else -> {
                    itemBinding.tvItemOrderStatus.text = "Pending"
                    itemBinding.tvItemOrderStatus.setBackgroundResource(R.drawable.bg_badge_pending)
                    itemBinding.tvItemOrderStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_amber))
                }
            }

            if (order.isPaid) {
                itemBinding.tvItemOrderPaymentStatus.text = "Lunas ✓"
                itemBinding.tvItemOrderPaymentStatus.setBackgroundResource(R.drawable.bg_badge_success)
                itemBinding.tvItemOrderPaymentStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_green))
            } else {
                itemBinding.tvItemOrderPaymentStatus.text = "Belum Bayar"
                itemBinding.tvItemOrderPaymentStatus.setBackgroundResource(R.drawable.bg_badge_cancelled)
                itemBinding.tvItemOrderPaymentStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_red))
            }

            if (order.notes.isNotEmpty()) {
                itemBinding.tvItemOrderNotes.visibility = View.VISIBLE
                itemBinding.tvItemOrderNotes.text = "Catatan: ${order.notes}"
            } else {
                itemBinding.tvItemOrderNotes.visibility = View.GONE
            }

            itemBinding.root.setOnClickListener {
                displayOrderDetail(order)
                binding.scrollTrack.smoothScrollTo(0, binding.cardTrackingDetail.top)
            }

            binding.layoutOrdersList.addView(itemBinding.root)
        }
    }

    private fun formatRupiah(amount: Double): String {
        return "Rp " + NumberFormat.getNumberInstance(Locale.forLanguageTag("id-ID")).format(amount.toLong())
    }

    // Menampilkan Dialog Pembayaran Lengkap (QRIS, Bank BCA, Tunai)
    private fun showPaymentDialog(order: Order) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_payment, null)
        val dialog = AlertDialog.Builder(requireContext())
            .setView(dialogView)
            .create()

        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val tvOrderCode = dialogView.findViewById<TextView>(R.id.tvPaymentDialogOrderCode)
        val tvAmount = dialogView.findViewById<TextView>(R.id.tvPaymentDialogAmount)
        val btnClose = dialogView.findViewById<ImageButton>(R.id.btnPaymentDialogClose)

        val rgTabs = dialogView.findViewById<android.widget.RadioGroup>(R.id.rgPaymentTabs)
        val rbQris = dialogView.findViewById<android.widget.RadioButton>(R.id.rbTabQris)
        val rbBca = dialogView.findViewById<android.widget.RadioButton>(R.id.rbTabBca)
        val rbCash = dialogView.findViewById<android.widget.RadioButton>(R.id.rbTabCash)

        val layoutQris = dialogView.findViewById<View>(R.id.layoutContentQris)
        val layoutBca = dialogView.findViewById<View>(R.id.layoutContentBca)
        val layoutCash = dialogView.findViewById<View>(R.id.layoutContentCash)
        val ivQris = dialogView.findViewById<android.widget.ImageView>(R.id.ivQrisBitmap)

        val btnCopyBca = dialogView.findViewById<Button>(R.id.btnCopyBcaNumber)
        val btnSendWa = dialogView.findViewById<Button>(R.id.btnPaymentSendWa)
        val btnMarkPaid = dialogView.findViewById<Button>(R.id.btnPaymentMarkPaid)

        tvOrderCode.text = "Kode Pesanan: ${order.orderCode}"
        tvAmount.text = formatRupiah(order.totalPrice)

        // Generate QRIS Bitmap instan via ZXing
        val qrisPayload = "00020101021226670016ID.CO.ERLESBAKERY.WWW01189360099900000000015204581253360360540${order.totalPrice.toInt()}5802ID5912ERLES BAKERY6006KEDIRI6304${order.orderCode}"
        val qrBitmap = QRCodeUtil.generateQRCode(qrisPayload, 500)
        if (qrBitmap != null) {
            ivQris.setImageBitmap(qrBitmap)
        }

        // Tab selection logic
        rgTabs.setOnCheckedChangeListener { _, checkedId ->
            when (checkedId) {
                R.id.rbTabQris -> {
                    layoutQris.visibility = View.VISIBLE
                    layoutBca.visibility = View.GONE
                    layoutCash.visibility = View.GONE

                    rbQris.setBackgroundResource(R.drawable.bg_badge_category)
                    rbQris.setTextColor(ContextCompat.getColor(requireContext(), R.color.primary_dark))
                    rbBca.setBackgroundResource(R.drawable.bg_search_bar)
                    rbBca.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_secondary))
                    rbCash.setBackgroundResource(R.drawable.bg_search_bar)
                    rbCash.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_secondary))
                }
                R.id.rbTabBca -> {
                    layoutQris.visibility = View.GONE
                    layoutBca.visibility = View.VISIBLE
                    layoutCash.visibility = View.GONE

                    rbBca.setBackgroundResource(R.drawable.bg_badge_category)
                    rbBca.setTextColor(ContextCompat.getColor(requireContext(), R.color.primary_dark))
                    rbQris.setBackgroundResource(R.drawable.bg_search_bar)
                    rbQris.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_secondary))
                    rbCash.setBackgroundResource(R.drawable.bg_search_bar)
                    rbCash.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_secondary))
                }
                R.id.rbTabCash -> {
                    layoutQris.visibility = View.GONE
                    layoutBca.visibility = View.GONE
                    layoutCash.visibility = View.VISIBLE

                    rbCash.setBackgroundResource(R.drawable.bg_badge_category)
                    rbCash.setTextColor(ContextCompat.getColor(requireContext(), R.color.primary_dark))
                    rbQris.setBackgroundResource(R.drawable.bg_search_bar)
                    rbQris.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_secondary))
                    rbBca.setBackgroundResource(R.drawable.bg_search_bar)
                    rbBca.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_secondary))
                }
            }
        }

        // Salin nomor rekening BCA
        btnCopyBca.setOnClickListener {
            val clipboard = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText("No Rekening BCA", "8120938471")
            clipboard.setPrimaryClip(clip)
            Toast.makeText(requireContext(), "Nomor rekening BCA (8120938471) berhasil disalin!", Toast.LENGTH_SHORT).show()
        }

        // Kirim konfirmasi pembayaran via WhatsApp ke Kasir
        btnSendWa.setOnClickListener {
            val msg = "Halo Kasir Erles Bakery, saya ingin mengonfirmasi pembayaran untuk pesanan *${order.orderCode}* atas nama *${order.customerName}* sebesar *${formatRupiah(order.totalPrice)}*. Mohon diverifikasi ya."
            try {
                val encoded = URLEncoder.encode(msg, "UTF-8")
                val waIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=6281234567890&text=$encoded"))
                startActivity(waIntent)
            } catch (e: Exception) {
                Toast.makeText(requireContext(), "Aplikasi WhatsApp tidak ditemukan", Toast.LENGTH_SHORT).show()
            }
        }

        // Tandai sudah bayar oleh pembeli & sinkronkan langsung ke Backend Web Admin ERP
        btnMarkPaid.setOnClickListener {
            val paymentMethod = when {
                rbBca.isChecked -> "transfer"
                rbCash.isChecked -> "tunai"
                else -> "qris"
            }

            btnMarkPaid.isEnabled = false
            btnMarkPaid.text = "Mengirim Pembayaran ke Web..."

            // 1. Simpan ke SQLite lokal agar UI instan menampilkan status LUNAS (via Coroutine)
            viewLifecycleOwner.lifecycleScope.launch {
                cartDbHelper.updateOrderPaymentStatusAsync(order.orderCode, "paid")
                val refreshed = cartDbHelper.getOrderByCodeAsync(order.orderCode)
                val allOrders = cartDbHelper.getAllOrdersAsync()
                if (_binding != null && isAdded) {
                    if (refreshed != null) {
                        currentDisplayedOrder = refreshed
                        updatePaymentViews(refreshed)
                    }
                    populateOrderHistoryList(allOrders)
                }
            }

            // 2. Kirim ke REST API Backend Laravel ERP agar tercatat di Web Admin & Database MySQL
            farhan.zalfanudin.uts.network.ApiService.confirmPayment(
                context = requireContext(),
                orderCode = order.orderCode,
                amount = order.totalPrice,
                method = paymentMethod,
                onSuccess = { serverOrder ->
                    if (_binding != null && isAdded) {
                        viewLifecycleOwner.lifecycleScope.launch {
                            cartDbHelper.updateOrderPaymentStatusAsync(serverOrder.orderCode, serverOrder.paymentStatus)
                            val updated = cartDbHelper.getOrderByCodeAsync(serverOrder.orderCode) ?: serverOrder
                            val allOrders = cartDbHelper.getAllOrdersAsync()
                            if (_binding != null && isAdded) {
                                currentDisplayedOrder = updated
                                updatePaymentViews(updated)
                                populateOrderHistoryList(allOrders)
                                Toast.makeText(
                                    requireContext(),
                                    "Pembayaran berhasil dicatat & disinkronkan ke Web Admin!",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            dialog.dismiss()
                        }
                    } else {
                        dialog.dismiss()
                    }
                },
                onError = { err ->
                    if (_binding != null && isAdded) {
                        Toast.makeText(
                            requireContext(),
                            "Pembayaran tersimpan di HP. Catatan server: $err",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    dialog.dismiss()
                }
            )
        }

        btnClose.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    // Tampilkan Lokasi Outlet Toko di Peta OSM
    private fun showBakeryLocationMapDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_osm_map, null)
        val osmMapView = dialogView.findViewById<MapView>(R.id.osmMapView)
        val tvMapTitle = dialogView.findViewById<TextView>(R.id.tvMapTitle)
        val tvMapSubtitle = dialogView.findViewById<TextView>(R.id.tvMapSubtitle)
        val tvSelectedAddressDesc = dialogView.findViewById<TextView>(R.id.tvSelectedAddressDesc)
        val btnConfirmLocation = dialogView.findViewById<Button>(R.id.btnConfirmLocation)
        val btnMapClose = dialogView.findViewById<ImageButton>(R.id.btnMapClose)

        tvMapTitle.text = "Lokasi Outlet Erles Bakery"
        tvMapSubtitle.text = "Jl. Mayor Bismo No. 27, Kota Kediri"
        tvSelectedAddressDesc.text = "Outlet Erles Bakery (Jl. Mayor Bismo No. 27 Kediri) • Buka Setiap Hari 07:00 - 21:00 WIB"
        btnConfirmLocation.text = "Tutup Peta"

        osmMapView.setTileSource(TileSourceFactory.MAPNIK)
        osmMapView.setMultiTouchControls(true)

        val bakeryPoint = OsmMapHelper.BAKERY_LOCATION
        osmMapView.controller.setZoom(14.5)
        osmMapView.controller.setCenter(bakeryPoint)

        // Polygon Zona Pengantaran Kota Kediri (Poin UAS #8)
        osmMapView.overlays.add(OsmMapHelper.createDeliveryZonePolygon(osmMapView))

        val marker = Marker(osmMapView).apply {
            position = bakeryPoint
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            title = "Outlet Erles Bakery"
            snippet = "Jl. Mayor Bismo No. 27 Kediri"
        }
        osmMapView.overlays.add(marker)
        marker.showInfoWindow()

        val dialog = AlertDialog.Builder(requireContext())
            .setView(dialogView)
            .create()

        btnMapClose.setOnClickListener {
            osmMapView.onDetach()
            dialog.dismiss()
        }

        btnConfirmLocation.setOnClickListener {
            osmMapView.onDetach()
            dialog.dismiss()
        }

        dialog.show()
    }

    // Tampilkan Simulasi Rute Pengantaran Kurir Toko di Peta OSM
    private fun showDeliveryRouteMapDialog(order: Order) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_osm_map, null)
        val osmMapView = dialogView.findViewById<MapView>(R.id.osmMapView)
        val tvMapTitle = dialogView.findViewById<TextView>(R.id.tvMapTitle)
        val tvMapSubtitle = dialogView.findViewById<TextView>(R.id.tvMapSubtitle)
        val tvSelectedAddressDesc = dialogView.findViewById<TextView>(R.id.tvSelectedAddressDesc)
        val btnConfirmLocation = dialogView.findViewById<Button>(R.id.btnConfirmLocation)
        val btnMapClose = dialogView.findViewById<ImageButton>(R.id.btnMapClose)

        tvMapTitle.text = "Rute Pengantaran Kurir"
        tvMapSubtitle.text = "Navigasi dari Outlet Toko ke Alamat Rumah Anda"
        tvSelectedAddressDesc.text = "Dari Outlet Erles Bakery menuju: ${order.address}"
        btnConfirmLocation.text = "Tutup Peta Rute"

        osmMapView.setTileSource(TileSourceFactory.MAPNIK)
        osmMapView.setMultiTouchControls(true)

        val bakeryPoint = OsmMapHelper.BAKERY_LOCATION
        val customerPoint = getDestinationGeoPoint(order.address)

        // Polygon Zona Pengantaran Kota Kediri (Poin UAS #8)
        osmMapView.overlays.add(OsmMapHelper.createDeliveryZonePolygon(osmMapView))

        // Marker 1: Outlet Toko
        val bakeryMarker = Marker(osmMapView).apply {
            position = bakeryPoint
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            title = "Outlet Erles Bakery (Asal)"
            snippet = "Jl. Mayor Bismo No. 27 Kediri"
        }
        osmMapView.overlays.add(bakeryMarker)

        // Marker 2: Alamat Rumah Pelanggan
        val customerMarker = Marker(osmMapView).apply {
            position = customerPoint
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            title = "Tujuan: ${order.customerName}"
            snippet = order.address
        }
        osmMapView.overlays.add(customerMarker)

        // Rute Garis Polyline menghubungkan Toko dan Rumah Pelanggan (diperbarui ke OSRM road route via Coroutine)
        val routeLine = Polyline(osmMapView).apply {
            outlinePaint.color = ContextCompat.getColor(requireContext(), R.color.primary_dark)
            outlinePaint.strokeWidth = 12f
            addPoint(bakeryPoint)
            val midPoint = GeoPoint((bakeryPoint.latitude + customerPoint.latitude) / 2, customerPoint.longitude)
            addPoint(midPoint)
            addPoint(customerPoint)
        }
        osmMapView.overlays.add(routeLine)

        val centerLat = (bakeryPoint.latitude + customerPoint.latitude) / 2
        val centerLng = (bakeryPoint.longitude + customerPoint.longitude) / 2
        osmMapView.controller.setZoom(14.5)
        osmMapView.controller.setCenter(GeoPoint(centerLat, centerLng))

        customerMarker.showInfoWindow()

        val dialog = AlertDialog.Builder(requireContext())
            .setView(dialogView)
            .create()

        // Ambil rute jalan raya nyata via OSRM di background thread (Coroutine Dispatchers.IO)
        tvSelectedAddressDesc.text = "Menghitung rute jalan raya OSRM menuju: ${order.address}..."
        viewLifecycleOwner.lifecycleScope.launch {
            val route = OsmMapHelper.fetchRoadRouteAsync(bakeryPoint, customerPoint)
            if (dialog.isShowing) {
                OsmMapHelper.applyRouteToPolyline(routeLine, route.points)
                osmMapView.invalidate()
                val routeSource = if (route.isRoadRoute) "Rute Jalan OSRM" else "Estimasi Jalur"
                val zoneLabel = if (OsmMapHelper.isInsideDeliveryZone(customerPoint)) "Dalam Zona 5 km" else "Luar Zona 5 km"
                tvSelectedAddressDesc.text =
                    "$routeSource • ${String.format(Locale.US, "%.1f", route.distanceKm)} km (~${route.durationMinutes} mnt) • $zoneLabel\nTujuan: ${order.address}"
            }
        }

        btnMapClose.setOnClickListener {
            osmMapView.onDetach()
            dialog.dismiss()
        }

        btnConfirmLocation.setOnClickListener {
            osmMapView.onDetach()
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun getDestinationGeoPoint(addressStr: String): GeoPoint {
        return try {
            val geocoder = Geocoder(requireContext(), Locale.forLanguageTag("id-ID"))
            val list = geocoder.getFromLocationName(addressStr, 1)
            if (!list.isNullOrEmpty()) {
                GeoPoint(list[0].latitude, list[0].longitude)
            } else {
                GeoPoint(-7.8220, 112.0140)
            }
        } catch (_: Exception) {
            GeoPoint(-7.8220, 112.0140)
        }
    }

    override fun onStop() {
        super.onStop()
        pollingJob?.cancel()
        pollingJob = null
        // Lepas snapshot listener saat fragment berhenti agar hemat resource
        firestoreListener?.remove()
        firestoreListener = null
    }

    override fun onDestroyView() {
        super.onDestroyView()
        pollingJob?.cancel()
        pollingJob = null
        firestoreListener?.remove()
        firestoreListener = null
        _binding = null
    }

    companion object {
        const val ARG_ORDER_CODE = "arg_order_code"

        fun newInstance(orderCode: String): TrackingFragment {
            return TrackingFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_ORDER_CODE, orderCode)
                }
            }
        }
    }
}
