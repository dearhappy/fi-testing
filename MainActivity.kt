package com.fieldincharge.app

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var nativeSplash: View
    private lateinit var offlineView: View
    private var initialLoaded = false

    companion object {
        private const val APP_URL = "https://fieldincharge.vercel.app/"
        private val ALLOWED_HOSTS = setOf(
            "fieldincharge.vercel.app",
            "script.google.com",
            "script.googleusercontent.com"
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val rootContainer = findViewById<View>(android.R.id.content).getChildAt(0)
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { view, windowInsets ->
            val bars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            windowInsets
        }

        window.statusBarColor = Color.parseColor("#0F172A")
        window.navigationBarColor = Color.parseColor("#0F172A")

        webView = findViewById(R.id.webView)
        nativeSplash = findViewById(R.id.nativeSplash)
        offlineView = findViewById(R.id.offlineView)

        findViewById<Button>(R.id.retryBtn).setOnClickListener {
            offlineView.visibility = View.GONE
            nativeSplash.visibility = View.VISIBLE
            webView.loadUrl(APP_URL)
        }

        // Security-hardened WebView settings
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = true
        }

        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")

        webView.webChromeClient = object : WebChromeClient() {}

        webView.webViewClient = object : WebViewClient() {

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: ""
                val host = uri.host?.lowercase() ?: ""

                // Open phone dialer, email, or WhatsApp natively
                if (scheme == "tel" || scheme == "mailto" || scheme == "whatsapp") {
                    openExternalIntent(uri)
                    return true
                }

                if (host == "wa.me" || host == "api.whatsapp.com" || host == "chat.whatsapp.com") {
                    openExternalIntent(uri)
                    return true
                }

                // Keep only trusted app domains inside WebView
                if (scheme == "https" && ALLOWED_HOSTS.contains(host)) {
                    return false
                }

                // Open any other external link safely in default browser
                if (scheme == "https") {
                    openExternalIntent(uri)
                }
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                offlineView.visibility = View.GONE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectNativeBridges()
                if (!initialLoaded) {
                    initialLoaded = true
                    webView.visibility = View.VISIBLE
                    nativeSplash.animate()
                        .alpha(0f)
                        .setDuration(250)
                        .withEndAction { nativeSplash.visibility = View.GONE }
                        .start()
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    nativeSplash.visibility = View.GONE
                    webView.visibility = View.INVISIBLE
                    offlineView.visibility = View.VISIBLE
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        webView.loadUrl(APP_URL)
    }

    /**
     * Injects lightweight client hooks so blob:/data: downloads (jsPDF, html2canvas, SheetJS)
     * and window.open('https://wa.me/...') work natively inside Android WebView.
     */
    private fun injectNativeBridges() {
        val js = """
            (function() {
              if (window.__fiNativeBridgeInstalled) return;
              window.__fiNativeBridgeInstalled = true;

              // 1. Intercept window.open for WhatsApp / tel links
              var origOpen = window.open;
              window.open = function(url, target, features) {
                if (url && typeof url === 'string') {
                  if (url.indexOf('wa.me') !== -1 || url.indexOf('whatsapp.com') !== -1 || url.indexOf('tel:') === 0) {
                    window.AndroidBridge.openExternal(url);
                    return null;
                  }
                }
                return origOpen ? origOpen.apply(window, arguments) : null;
              };

              // 2. Intercept <a download> clicks for blob: and data: URLs (PDF, JPG, PNG, XLSX)
              var origClick = HTMLAnchorElement.prototype.click;
              HTMLAnchorElement.prototype.click = function() {
                try {
                  var href = this.getAttribute('href') || this.href || '';
                  var dl = this.getAttribute('download') || this.download || '';
                  if (href.indexOf('data:') === 0) {
                    var fname = dl || 'Field_Incharge_Report';
                    window.AndroidBridge.saveDataUrl(href, fname);
                    return;
                  }
                  if (href.indexOf('blob:') === 0) {
                    var fname2 = dl || 'Field_Incharge_Report';
                    fetch(href)
                      .then(function(r) { return r.blob(); })
                      .then(function(blob) {
                        var reader = new FileReader();
                        reader.onloadend = function() {
                          if (reader.result) {
                            window.AndroidBridge.saveDataUrl(reader.result, fname2);
                          }
                        };
                        reader.readAsDataURL(blob);
                      })
                      .catch(function() { origClick.apply(this, arguments); });
                    return;
                  }
                } catch (e) {}
                return origClick.apply(this, arguments);
              };
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun openExternalIntent(uri: Uri) {
        try {
            val action = if (uri.scheme == "tel") Intent.ACTION_DIAL else Intent.ACTION_VIEW
            val intent = Intent(action, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "No app found to open this link.", Toast.LENGTH_SHORT).show()
        }
    }

    inner class AndroidBridge {

        @JavascriptInterface
        fun openExternal(url: String) {
            Handler(Looper.getMainLooper()).post {
                openExternalIntent(Uri.parse(url))
            }
        }

        @JavascriptInterface
        fun saveDataUrl(dataUrl: String, rawFileName: String) {
            try {
                val commaIdx = dataUrl.indexOf(',')
                if (commaIdx == -1) return
                val header = dataUrl.substring(0, commaIdx)
                val base64Part = dataUrl.substring(commaIdx + 1)
                val bytes = Base64.decode(base64Part, Base64.DEFAULT)

                val mimeType = header
                    .removePrefix("data:")
                    .substringBefore(";")
                    .ifBlank { "application/octet-stream" }

                val safeName = rawFileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val finalName = ensureExtension(safeName, mimeType)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, finalName)
                        put(MediaStore.Downloads.MIME_TYPE, mimeType)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FieldIncharge")
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    }
                } else {
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "FieldIncharge"
                    )
                    if (!dir.exists()) dir.mkdirs()
                    val outFile = File(dir, finalName)
                    FileOutputStream(outFile).use { it.write(bytes) }
                    MediaScannerConnection.scanFile(
                        applicationContext,
                        arrayOf(outFile.absolutePath),
                        arrayOf(mimeType),
                        null
                    )
                }

                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(
                        this@MainActivity,
                        "Saved to Downloads/FieldIncharge/$finalName",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(
                        this@MainActivity,
                        "Download failed: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        private fun ensureExtension(name: String, mime: String): String {
            if (name.contains('.')) return name
            return when {
                mime.contains("pdf") -> "$name.pdf"
                mime.contains("png") -> "$name.png"
                mime.contains("jpeg") || mime.contains("jpg") -> "$name.jpg"
                mime.contains("spreadsheet") || mime.contains("excel") -> "$name.xlsx"
                else -> name
            }
        }
    }
}
