package farhan.zalfanudin.uts

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import farhan.zalfanudin.uts.databinding.ActivityWebviewBinding

/**
 * Implementasi WebView Terintegrasi (Poin UAS #9: WebView 5%)
 * Menampilkan Website Publik Resmi Erles Bakery (https://webprofile-erles-bakery.netlify.app)
 * dengan fallback otomatis ke halaman HTML interaktif lokal di assets/.
 */
class WebViewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWebviewBinding
    private var showingLocalFallback = false
    private val liveWebUrl: String = PUBLIC_WEB_URL

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityWebviewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = true

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.headerWebView.setPadding(12, systemBars.top + 8, 12, 8)
            binding.bottomWebNav.setPadding(8, 8, 8, systemBars.bottom + 8)
            insets
        }

        setupWebView()
        setupControls()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                } else {
                    finish()
                }
            }
        })

        val initialUrl = intent.getStringExtra(EXTRA_URL)
        if (!initialUrl.isNullOrEmpty()) {
            loadRemoteUrl(initialUrl)
        } else {
            loadRemoteUrl(liveWebUrl)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
        }

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    binding.pbWebLoading.visibility = View.VISIBLE
                    binding.pbWebLoading.progress = newProgress
                } else {
                    binding.pbWebLoading.visibility = View.GONE
                }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    binding.tvWebTitle.text = title
                }
            }
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString().orEmpty()
                val scheme = request?.url?.scheme?.lowercase().orEmpty()
                if (scheme != "http" && scheme != "https" && scheme != "file" && url.isNotEmpty()) {
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        true
                    } catch (_: Exception) {
                        true
                    }
                }
                // Pertahankan navigasi HTTP/HTTPS tetap di dalam WebView aplikasi
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                binding.tvWebUrl.text = if (showingLocalFallback) {
                    "Portal Info Lokal (Offline Mode)"
                } else {
                    url ?: liveWebUrl
                }
                updateNavButtons()
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true && !showingLocalFallback) {
                    loadLocalFallback()
                }
            }
        }
    }

    private fun setupControls() {
        binding.btnWebClose.setOnClickListener { finish() }

        binding.btnWebBack.setOnClickListener {
            if (binding.webView.canGoBack()) binding.webView.goBack()
        }

        binding.btnWebForward.setOnClickListener {
            if (binding.webView.canGoForward()) binding.webView.goForward()
        }

        binding.btnWebRefresh.setOnClickListener {
            binding.webView.reload()
        }

        binding.btnWebSwitchSource.setOnClickListener {
            if (showingLocalFallback) {
                loadRemoteUrl(liveWebUrl)
            } else {
                loadLocalFallback()
            }
        }
    }

    private fun loadRemoteUrl(url: String) {
        showingLocalFallback = false
        binding.btnWebSwitchSource.text = "Mode Lokal"
        binding.tvWebUrl.text = url
        binding.webView.loadUrl(url)
    }

    private fun loadLocalFallback() {
        showingLocalFallback = true
        binding.btnWebSwitchSource.text = "Web Live"
        binding.tvWebTitle.text = "Portal Web Erles Bakery"
        binding.tvWebUrl.text = "Portal Info Lokal (Offline Ready)"
        binding.webView.loadUrl(LOCAL_FALLBACK_URL)
    }

    private fun updateNavButtons() {
        binding.btnWebBack.isEnabled = binding.webView.canGoBack()
        binding.btnWebForward.isEnabled = binding.webView.canGoForward()
    }

    companion object {
        const val EXTRA_URL = "extra_web_url"
        const val PUBLIC_WEB_URL = "https://webprofile-erles-bakery.netlify.app"
        private const val LOCAL_FALLBACK_URL = "file:///android_asset/erles_web_info.html"
    }
}
