package com.mas.store

import android.content.Intent
import android.net.Uri
import android.webkit.JavascriptInterface
import java.util.UUID

/**
 * The JavaScript bridge exposed to the store page as `window.MASAndroid`.
 *
 * IMPORTANT: this name and these method signatures are the exact contract the
 * live store's app.js already calls (it checks `window.MASAndroid` and calls
 * install / open / isInstalled / getActive / cancel / openSite / openExternal /
 * notify / setNotify / getVersion / getVersionCode / getFcmToken /
 * getDeviceId / share). If app.js ever changes the marker it looks for,
 * rename the interface here (MainActivity.addJavascriptInterface) and the
 * methods to match — the page detects the app only through this object.
 */
class MasAndroidBridge(private val activity: MainActivity) {

    private val prefs by lazy {
        activity.getSharedPreferences("mas_store", android.content.Context.MODE_PRIVATE)
    }

    // ----- APK install flow (handled by ApkInstaller) -----

    @JavascriptInterface
    fun install(url: String, id: String, title: String, sha256: String?) {
        activity.runOnUiThread {
            ApkInstaller.install(activity, url, id, title, sha256 ?: "")
        }
    }

    @JavascriptInterface
    fun cancel(id: String) {
        ApkInstaller.cancel(id)
    }

    @JavascriptInterface
    fun getActive(): String = ApkInstaller.activeJson()

    // ----- Installed apps -----

    @JavascriptInterface
    fun isInstalled(pkg: String): Boolean {
        return try {
            @Suppress("DEPRECATION")
            activity.packageManager.getPackageInfo(pkg, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    @JavascriptInterface
    fun open(pkg: String): Boolean {
        val intent = activity.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return try {
            activity.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    // ----- Opening things -----

    /** Used by the page for Google sign-in: the OAuth page opens in the real browser. */
    @JavascriptInterface
    fun openExternal(url: String) {
        activity.runOnUiThread {
            try {
                activity.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
        }
    }

    /** Opens a product website inside the app, without an address bar. */
    @JavascriptInterface
    fun openSite(url: String, title: String) {
        activity.runOnUiThread { SiteViewerActivity.start(activity, url, title) }
    }

    @JavascriptInterface
    fun share(title: String, url: String) {
        activity.runOnUiThread {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, "$title\n$url")
            }
            activity.startActivity(Intent.createChooser(send, title))
        }
    }

    // ----- Notifications -----

    @JavascriptInterface
    fun notify(title: String, body: String) {
        if (prefs.getBoolean("notify_enabled", true)) {
            Notifier.show(activity, title, body)
        }
    }

    @JavascriptInterface
    fun setNotify(enabled: Boolean) {
        prefs.edit().putBoolean("notify_enabled", enabled).apply()
    }

    // ----- App / device info -----

    @JavascriptInterface
    fun getVersion(): String = BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")"

    @JavascriptInterface
    fun getVersionCode(): Int = BuildConfig.VERSION_CODE

    /**
     * This lean wrapper does not embed Firebase, so there is no FCM token.
     * The page treats an empty token as "no push token" and simply skips
     * registering it; in-app notifications still work through notify().
     */
    @JavascriptInterface
    fun getFcmToken(): String = ""

    @JavascriptInterface
    fun getDeviceId(): String {
        var id = prefs.getString("device_id", null)
        if (id == null) {
            id = UUID.randomUUID().toString()
            prefs.edit().putString("device_id", id).apply()
        }
        return id
    }
}
