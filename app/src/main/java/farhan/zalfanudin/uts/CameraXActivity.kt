package farhan.zalfanudin.uts

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import farhan.zalfanudin.uts.databinding.ActivityCameraxBinding
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Implementasi Jetpack CameraX (Poin UAS #12: CameraX 7%)
 * Mendukung 2 mode operasional:
 * 1. MODE_PROOF_CAPTURE: Foto bukti transfer berbingkai panduan + flash + preview sebelum upload ke Supabase.
 * 2. MODE_QR_SCAN: Real-time ImageAnalysis + ZXing untuk memindai QR Code tiket/kunci pesanan.
 */
class CameraXActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCameraxBinding
    private lateinit var cameraExecutor: ExecutorService

    private var mode: String = MODE_PROOF_CAPTURE
    private var lensFacing: Int = CameraSelector.LENS_FACING_BACK
    private var isFlashEnabled: Boolean = false
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var capturedFile: File? = null
    private val qrDetected = AtomicBoolean(false)

    private val qrReader by lazy {
        MultiFormatReader().apply {
            setHints(
                mapOf(
                    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                    DecodeHintType.TRY_HARDER to true
                )
            )
        }
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startCamera()
        } else {
            Toast.makeText(this, "Izin kamera diperlukan untuk menjalankan CameraX.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityCameraxBinding.inflate(layoutInflater)
        setContentView(binding.root)

        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_PROOF_CAPTURE
        cameraExecutor = Executors.newSingleThreadExecutor()

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.layoutTopControls.setPadding(16, systemBars.top + 12, 16, 12)
            binding.layoutBottomControls.setPadding(24, 16, 24, systemBars.bottom + 20)
            insets
        }

        configureModeUi()
        setupListeners()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            requestPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun configureModeUi() {
        if (mode == MODE_QR_SCAN) {
            binding.tvCamTitle.text = "Scan QR Pesanan (CameraX)"
            binding.tvCamSubtitle.text = "Arahkan kamera ke QR Code tiket kasir / nota"
            binding.tvGuideHint.text = "Memindai QR Code secara real-time..."
            binding.btnCapturePhoto.visibility = View.GONE

            val sizePx = (240 * resources.displayMetrics.density).toInt()
            binding.viewGuideFrame.layoutParams = binding.viewGuideFrame.layoutParams.apply {
                width = sizePx
                height = sizePx
            }
        } else {
            binding.tvCamTitle.text = "Foto Bukti Bayar (CameraX)"
            binding.tvCamSubtitle.text = "Posisikan struk / bukti transfer di dalam bingkai"
            binding.tvGuideHint.text = "Pastikan nominal transfer terbaca jelas"
            binding.btnCapturePhoto.visibility = View.VISIBLE
        }
    }

    private fun setupListeners() {
        binding.btnCamClose.setOnClickListener {
            finish()
        }

        binding.btnToggleFlash.setOnClickListener {
            isFlashEnabled = !isFlashEnabled
            camera?.cameraControl?.enableTorch(isFlashEnabled)
            binding.btnToggleFlash.text = if (isFlashEnabled) "⚡ Flash: On" else "⚡ Flash: Off"
        }

        binding.btnSwitchCamera.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            isFlashEnabled = false
            binding.btnToggleFlash.text = "⚡ Flash: Off"
            startCamera()
        }

        binding.btnCapturePhoto.setOnClickListener {
            takeProofPhoto()
        }

        binding.btnRetakePhoto.setOnClickListener {
            capturedFile?.delete()
            capturedFile = null
            binding.layoutCapturePreview.visibility = View.GONE
        }

        binding.btnConfirmPhoto.setOnClickListener {
            val file = capturedFile
            if (file != null && file.exists()) {
                val uri: Uri = FileProvider.getUriForFile(
                    this,
                    "${packageName}.fileprovider",
                    file
                )
                val resultIntent = Intent().apply {
                    putExtra(EXTRA_CAPTURED_URI, uri.toString())
                }
                setResult(RESULT_OK, resultIntent)
                finish()
            } else {
                Toast.makeText(this, "File foto tidak ditemukan, silakan ambil ulang.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = binding.previewView.surfaceProvider
            }

            val cameraSelector = CameraSelector.Builder()
                .requireLensFacing(lensFacing)
                .build()

            try {
                cameraProvider.unbindAll()

                if (mode == MODE_QR_SCAN) {
                    val imageAnalysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .also { analysis ->
                            analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                                analyzeQrFrame(imageProxy)
                            }
                        }

                    camera = cameraProvider.bindToLifecycle(
                        this,
                        cameraSelector,
                        preview,
                        imageAnalysis
                    )
                } else {
                    imageCapture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build()

                    camera = cameraProvider.bindToLifecycle(
                        this,
                        cameraSelector,
                        preview,
                        imageCapture
                    )
                }
            } catch (e: Exception) {
                Toast.makeText(this, "Gagal menjalankan CameraX: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takeProofPhoto() {
        val capture = imageCapture ?: return
        val photoFile = File(cacheDir, "camerax_bukti_${System.currentTimeMillis()}.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(photoFile).build()

        binding.btnCapturePhoto.isEnabled = false
        binding.btnCapturePhoto.text = "Memproses..."

        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    binding.btnCapturePhoto.isEnabled = true
                    binding.btnCapturePhoto.text = "📸 Ambil Foto"
                    capturedFile = photoFile

                    val bitmap = BitmapFactory.decodeFile(photoFile.absolutePath)
                    binding.ivCapturedPreview.setImageBitmap(bitmap)
                    binding.layoutCapturePreview.visibility = View.VISIBLE
                }

                override fun onError(exception: ImageCaptureException) {
                    binding.btnCapturePhoto.isEnabled = true
                    binding.btnCapturePhoto.text = "📸 Ambil Foto"
                    Toast.makeText(
                        this@CameraXActivity,
                        "Gagal mengambil foto: ${exception.message}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }

    private fun analyzeQrFrame(imageProxy: ImageProxy) {
        if (qrDetected.get()) {
            imageProxy.close()
            return
        }

        try {
            val plane = imageProxy.planes[0]
            val buffer = plane.buffer
            val data = ByteArray(buffer.remaining())
            buffer.get(data)

            val width = imageProxy.width
            val height = imageProxy.height
            val source = PlanarYUVLuminanceSource(
                data,
                plane.rowStride,
                height,
                0,
                0,
                width,
                height,
                false
            )
            val binaryBitmap = BinaryBitmap(HybridBinarizer(source))
            val result = qrReader.decodeWithState(binaryBitmap)

            val qrText = result.text?.trim().orEmpty()
            if (qrText.isNotEmpty() && qrDetected.compareAndSet(false, true)) {
                runOnUiThread {
                    Toast.makeText(this, "QR Terdeteksi: $qrText", Toast.LENGTH_SHORT).show()
                    val resultIntent = Intent().apply {
                        putExtra(EXTRA_QR_RESULT, qrText)
                    }
                    setResult(RESULT_OK, resultIntent)
                    finish()
                }
            }
        } catch (_: Exception) {
            // Frame tidak mengandung QR Code, lanjut ke frame berikutnya
        } finally {
            qrReader.reset()
            imageProxy.close()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }

    companion object {
        const val EXTRA_MODE = "extra_camerax_mode"
        const val MODE_PROOF_CAPTURE = "proof_capture"
        const val MODE_QR_SCAN = "qr_scan"

        const val EXTRA_CAPTURED_URI = "extra_captured_uri"
        const val EXTRA_QR_RESULT = "extra_qr_result"
    }
}
