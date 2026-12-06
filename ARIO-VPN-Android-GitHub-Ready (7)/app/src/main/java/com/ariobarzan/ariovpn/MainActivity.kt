package com.ariobarzan.ariovpn

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import androidx.core.content.FileProvider
import java.io.File
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import org.json.JSONObject
import java.io.ByteArrayInputStream

// ARIO VPN - ساخته شده توسط آریوبرزن
class MainActivity : Activity() {

    private lateinit var web: WebView
    private lateinit var backend: GoBackend
    private var pendingConfig: String? = null
    private var chooser: ValueCallback<Array<Uri>>? = null

    private val tunnel = object : Tunnel {
        override fun getName(): String = "ario"
        override fun onStateChange(newState: Tunnel.State) {}
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backend = GoBackend(applicationContext)
        web = WebView(this)
        setContentView(web)

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        web.setBackgroundColor(0xFF0B1020.toInt())

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            // Keep the native JavaScript bridge available only to the bundled app UI.
            // External web pages are opened outside this WebView.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if (uri.scheme == "https" && uri.host == "appassets.androidplatform.net") {
                    return false
                }
                if (uri.scheme == "https" || uri.scheme == "http") {
                    openUrl(uri.toString())
                }
                return true
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                chooser?.onReceiveValue(null)
                chooser = callback
                val i = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                return try {
                    startActivityForResult(Intent.createChooser(i, "انتخاب فایل"), REQ_FILE)
                    true
                } catch (e: Exception) {
                    chooser = null
                    false
                }
            }
        }

        web.addJavascriptInterface(Bridge(), "ArioNative")
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html")
    }

    inner class Bridge {
        @JavascriptInterface
        fun connect(cfg: String) {
            runOnUiThread {
                val intent = VpnService.prepare(this@MainActivity)
                if (intent != null) {
                    pendingConfig = cfg
                    startActivityForResult(intent, REQ_VPN)
                } else {
                    startTunnel(cfg)
                }
            }
        }

        @JavascriptInterface
        fun disconnect() {
            Thread {
                try { backend.setState(tunnel, Tunnel.State.DOWN, null) } catch (e: Exception) {}
                js("window.__vpn&&window.__vpn(false,'')")
            }.start()
        }

        @JavascriptInterface
        fun handoff(engine: String, name: String, cfg: String) {
            runOnUiThread {
                try { doHandoff(engine, name, cfg) }
                catch (e: Exception) { say("ارسال ناموفق بود: " + (e.message ?: "")) }
            }
        }

        @JavascriptInterface
        fun stats(): String = try {
            val s = backend.getStatistics(tunnel)
            "{\"rx\":${s.totalRx()},\"tx\":${s.totalTx()}}"
        } catch (e: Exception) { "{}" }
    }

    private fun startTunnel(cfg: String) {
        Thread {
            try {
                val config = Config.parse(ByteArrayInputStream(cfg.toByteArray()))
                backend.setState(tunnel, Tunnel.State.UP, config)
                js("window.__vpn&&window.__vpn(true,'')")
            } catch (e: Exception) {
                val msg = JSONObject.quote(e.message ?: "خطا")
                js("window.__vpn&&window.__vpn(false,$msg)")
            }
        }.start()
    }

    private fun say(msg: String) = js("window.__toast&&window.__toast(" + JSONObject.quote(msg) + ")")

    private fun openUrl(u: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (e: Exception) {}
    }

    private fun doHandoff(engine: String, name: String, cfg: String) {
        if (engine == "ovpn") {
            val dir = File(cacheDir, "shared").apply { mkdirs() }
            val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "ario" }
            val f = File(dir, "$safe.ovpn")
            f.writeText(cfg)
            val uri = FileProvider.getUriForFile(this, "$packageName.fp", f)
            val i = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/x-openvpn-profile")
                setPackage("de.blinkt.openvpn")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                startActivity(i)
                say("پروفایل به OpenVPN فرستاده شد؛ آنجا روی پروفایل بزن")
            } catch (e: ActivityNotFoundException) {
                openUrl("https://f-droid.org/packages/de.blinkt.openvpn/")
                say("OpenVPN for Android نصب نیست")
            }
        } else {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("ario", cfg))
            val li = packageManager.getLaunchIntentForPackage("com.v2ray.ang")
            if (li != null) {
                startActivity(li)
                say("کانفیگ کپی شد؛ در v2rayNG از کلیپ‌بورد وارد کن و وصل شو")
            } else {
                openUrl("https://github.com/2dust/v2rayNG/releases/latest")
                say("v2rayNG نصب نیست")
            }
        }
    }

    private fun js(code: String) {
        runOnUiThread { web.evaluateJavascript(code, null) }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN) {
            val cfg = pendingConfig
            pendingConfig = null
            if (resultCode == RESULT_OK && cfg != null) startTunnel(cfg)
            else js("window.__vpn&&window.__vpn(false,'اجازه‌ی VPN داده نشد')")
        } else if (requestCode == REQ_FILE) {
            val cb = chooser
            chooser = null
            var uris: Array<Uri>? = null
            if (resultCode == RESULT_OK && data != null) {
                val clip = data.clipData
                uris = if (clip != null) Array(clip.itemCount) { clip.getItemAt(it).uri }
                       else data.data?.let { arrayOf(it) }
            }
            cb?.onReceiveValue(uris)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("(window.__back&&window.__back())") {
            if (it != "true") moveTaskToBack(true)
        }
    }

    companion object {
        private const val REQ_VPN = 1
        private const val REQ_FILE = 2
    }
}
