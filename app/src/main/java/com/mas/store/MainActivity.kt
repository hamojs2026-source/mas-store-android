package com.mas.store

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONObject

/**
 * MAS STORE — a lean native wrapper around the live web store.
 *
 * The store itself stays on the web (https://mas-store-six.vercel.app); this
 * activity adds what a browser cannot do well: direct APK downloads with
 * progress and one-tap install, opening installed apps, native notifications
 * and sharing — all exposed to the page as `window.MASAndroid`.
 */
class MainActivity : ComponentActivity() {

    companion object {
        const val STORE_URL = "https://mas-store-six.vercel.app"
        const val STORE_HOST = "mas-store-six.vercel.app"
        /** Suffix added to the user agent; the page's real app detection is the MASAndroid bridge. */
        const val UA_SUFFIX = " MASStoreApp/1.0"
    }

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var splash: View
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private var splashHidden = false

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            val uris = when {
                result.resultCode != RESULT_OK -> null
                data?.clipData != null -> Array(data.clipData!!.itemCount) { i -> data.clipData!!.getItemAt(i).uri }
                data?.data != null -> arrayOf(data.data!!)
                else -> null
            }
            filePathCallback?.onReceiveValue(uris)
            filePathCallback = null
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        ApkInstaller.init(this)
        ApkInstaller.eventSink = { json -> pushNativeEvent(json) }

        webView = findViewById(R.id.webView)
        progressBar = findViewById(R.id.progressBar)
        splash = findViewById(R.id.splash)
        swipeRefresh = findViewById(R.id.swipeRefresh)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            // A desktop-like UA without the "; wv" WebView marker, so Google
            // OAuth is far less likely to refuse the sign-in page, plus our
            // own suffix so the store can recognise the app shell.
            userAgentString = WebSettings.getDefaultUserAgent(this@MainActivity)
                .replace("; wv", "") + UA_SUFFIX
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        // The contract the live store's app.js already looks for.
        webView.addJavascriptInterface(MasAndroidBridge(this), "MASAndroid")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                return handleUrl(uri)
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                val uri = url?.let { Uri.parse(it) } ?: return false
                return handleUrl(uri)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                swipeRefresh.isRefreshing = false
                if (!splashHidden) {
                    splashHidden = true
                    splash.visibility = View.GONE
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                progressBar.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                return try {
                    fileChooserLauncher.launch(fileChooserParams?.createIntent())
                    true
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }

        // Downloads started from plain links (the MASAndroid.install path is
        // the main one): APKs go through the same install flow, anything
        // else goes to the system DownloadManager.
        webView.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            if (fileName.lowercase().endsWith(".apk") ||
                mimeType == "application/vnd.android.package-archive"
            ) {
                ApkInstaller.install(this, url, "dl" + System.currentTimeMillis(), fileName, "")
            } else {
                downloadWithSystemManager(url, fileName, mimeType)
            }
        }

        swipeRefresh.setColorSchemeColors(0xFF0071E3.toInt())
        swipeRefresh.setOnRefreshListener { webView.reload() }
        webView.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            swipeRefresh.isEnabled = scrollY == 0
        }

        val startUrl = intent?.data?.let { deepLinkToStoreUrl(it) } ?: STORE_URL
        webView.loadUrl(startUrl)
    }

    /** Routes a URL the WebView wants to open. Returns true when handled outside the page. */
    private fun handleUrl(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return false
        when (scheme) {
            "tel", "mailto", "sms", "geo", "whatsapp", "market" -> {
                openExternal(uri.toString())
                return true
            }
            "intent" -> {
                return try {
                    val intent = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                    true
                } catch (_: Exception) {
                    true
                }
            }
            "masstore" -> {
                // Google sign-in callback: hand the auth result back to the store page.
                deepLinkToStoreUrl(uri)?.let { webView.loadUrl(it) }
                return true
            }
            "http", "https" -> {
                val host = uri.host ?: ""
                val inside = host == STORE_HOST ||
                    host.endsWith(".supabase.co") ||
                    host == "accounts.google.com"
                if (inside) return false
                openExternal(uri.toString())
                return true
            }
            else -> {
                openExternal(uri.toString())
                return true
            }
        }
    }

    private fun openExternal(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }

    /** Maps an incoming deep link to the store URL the WebView should show. */
    private fun deepLinkToStoreUrl(uri: Uri): String? {
        return when {
            uri.scheme == "masstore" -> {
                val fragment = uri.fragment
                if (fragment.isNullOrBlank()) STORE_URL else "$STORE_URL#$fragment"
            }
            uri.scheme == "https" && uri.host == STORE_HOST -> uri.toString()
            else -> null
        }
    }

    private fun downloadWithSystemManager(url: String, fileName: String, mimeType: String?) {
        try {
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(fileName)
                if (!mimeType.isNullOrBlank()) setMimeType(mimeType)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                val cookie = CookieManager.getInstance().getCookie(url)
                if (!cookie.isNullOrBlank()) addRequestHeader("Cookie", cookie)
            }
            getSystemService(DownloadManager::class.java).enqueue(request)
            Toast.makeText(this, "بدأ التنزيل: $fileName", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            openExternal(url)
        }
    }

    /** Pushes one native event into the page, exactly as its onNativeEvent expects. */
    private fun pushNativeEvent(json: String) {
        runOnUiThread {
            if (this::webView.isInitialized) {
                webView.evaluateJavascript(
                    "if(window.onNativeEvent){window.onNativeEvent(" + JSONObject.quote(json) + ")}",
                    null
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.data?.let { deepLinkToStoreUrl(it)?.let { url -> webView.loadUrl(url) } }
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        ApkInstaller.onHostResume()
    }

    override fun onPause() {
        ApkInstaller.noteHostPaused()
        webView.onPause()
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (this::webView.isInitialized && webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        if (this::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }
}
