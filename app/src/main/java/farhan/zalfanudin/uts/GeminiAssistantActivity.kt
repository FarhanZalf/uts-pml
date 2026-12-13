package farhan.zalfanudin.uts

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import farhan.zalfanudin.uts.data.DummyData
import farhan.zalfanudin.uts.databinding.ActivityGeminiAssistantBinding
import farhan.zalfanudin.uts.model.Product
import farhan.zalfanudin.uts.network.ApiService
import farhan.zalfanudin.uts.network.GeminiService
import kotlinx.coroutines.launch

/**
 * Halaman Konsultasi Produk Berbasis LLM / Gemini AI (Poin UAS #14: 6%).
 */
class GeminiAssistantActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGeminiAssistantBinding
    private var catalogProducts: List<Product> = DummyData.products

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityGeminiAssistantBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = true

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.headerGemini.setPadding(12, systemBars.top + 8, 12, 8)
            binding.bottomGeminiInput.setPadding(10, 10, 10, systemBars.bottom + 10)
            insets
        }

        updateKeyStatusLabel()
        loadLiveCatalogForContext()
        setupListeners()

        appendMessageBubble(
            sender = "Erles AI",
            message = "Halo! Saya asisten AI Erles Bakery. Tanya saya rekomendasi roti, kue ulang tahun, atau paket snack sesuai budget kamu ya!",
            isUser = false
        )
    }

    private fun updateKeyStatusLabel() {
        binding.tvGeminiModelStatus.text = if (GeminiService.hasApiKey(this)) {
            "Gemini 3.5 Flash-Lite • Khusus Erles Bakery"
        } else {
            "API Key belum diatur (klik 🔑 API Key)"
        }
    }

    private fun loadLiveCatalogForContext() {
        ApiService.getProducts(
            context = this,
            onSuccess = { products ->
                if (products.isNotEmpty()) {
                    catalogProducts = products
                }
            },
            onError = { /* Gunakan DummyData sebagai fallback konteks */ }
        )
    }

    private fun setupListeners() {
        binding.btnGeminiBack.setOnClickListener { finish() }

        binding.btnGeminiApiKey.setOnClickListener { showApiKeyDialog() }

        binding.btnPromptBirthday.setOnClickListener {
            sendPrompt("Saya butuh rekomendasi kue ulang tahun dari katalog Erles Bakery dengan budget sekitar Rp 150.000.")
        }

        binding.btnPromptSnackBox.setOnClickListener {
            sendPrompt("Tolong buatkan rekomendasi paket roti atau pastry untuk rapat 15 orang dan perkiraan total biayanya.")
        }

        binding.btnPromptBestSeller.setOnClickListener {
            sendPrompt("Menu roti atau pastry apa saja yang paling cocok untuk sarapan dan oleh-oleh?")
        }

        binding.btnSendGemini.setOnClickListener {
            val prompt = binding.etGeminiPrompt.text.toString().trim()
            if (prompt.isEmpty()) {
                Toast.makeText(this, "Tuliskan pertanyaan terlebih dahulu", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.etGeminiPrompt.setText("")
            sendPrompt(prompt)
        }
    }

    private fun sendPrompt(prompt: String) {
        appendMessageBubble("Anda", prompt, isUser = true)
        binding.layoutGeminiLoading.visibility = View.VISIBLE
        binding.btnSendGemini.isEnabled = false

        lifecycleScope.launch {
            val result = GeminiService.askBakeryAssistant(this@GeminiAssistantActivity, prompt, catalogProducts)
            binding.layoutGeminiLoading.visibility = View.GONE
            binding.btnSendGemini.isEnabled = true

            result.onSuccess { reply ->
                appendMessageBubble("Erles AI", reply, isUser = false)
            }.onFailure { err ->
                appendMessageBubble(
                    "Sistem",
                    "⚠️ ${err.message ?: "Gagal menghubungi Gemini AI."}",
                    isUser = false
                )
            }
        }
    }

    private fun appendMessageBubble(sender: String, message: String, isUser: Boolean) {
        val density = resources.displayMetrics.density
        val pad = (12 * density).toInt()
        val marginV = (6 * density).toInt()
        val marginSide = (36 * density).toInt()

        val bubble = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundResource(if (isUser) R.drawable.bg_badge_category else R.drawable.bg_product_card)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = if (isUser) Gravity.END else Gravity.START
                topMargin = marginV
                bottomMargin = marginV
                if (isUser) leftMargin = marginSide else rightMargin = marginSide
            }
        }

        val tvSender = TextView(this).apply {
            text = sender
            textSize = 11f
            setTextColor(
                ContextCompat.getColor(
                    this@GeminiAssistantActivity,
                    if (isUser) R.color.primary_dark else R.color.primary_caramel
                )
            )
            setTypeface(null, android.graphics.Typeface.BOLD)
        }

        val tvMessage = TextView(this).apply {
            text = message
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@GeminiAssistantActivity, R.color.text_primary))
            setPadding(0, (4 * density).toInt(), 0, 0)
        }

        bubble.addView(tvSender)
        bubble.addView(tvMessage)
        binding.layoutChatMessages.addView(bubble)

        binding.scrollChatGemini.post {
            binding.scrollChatGemini.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun showApiKeyDialog() {
        val input = EditText(this).apply {
            hint = "Tempel Gemini API Key (AIza...)"
            setText(GeminiService.getApiKey(this@GeminiAssistantActivity))
            setSingleLine(true)
            setPadding(36, 28, 36, 28)
        }

        AlertDialog.Builder(this)
            .setTitle("🔑 Pengaturan Gemini API Key")
            .setMessage("Masukkan API Key dari Google AI Studio (aistudio.google.com) agar Erles AI aktif saat demo.")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                GeminiService.saveApiKey(this, input.text.toString())
                updateKeyStatusLabel()
                Toast.makeText(this, "Gemini API Key disimpan!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
