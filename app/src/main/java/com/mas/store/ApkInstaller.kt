package com.mas.store

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Downloads APK files for the web store and hands them to the system installer.
 *
 * This implements the native half of the contract that the store's app.js
 * already uses through `window.MASAndroid`:
 *  - install(url, id, title, sha256) starts a background download here.
 *  - Progress and results are pushed back to the page by calling
 *    `window.onNativeEvent(jsonString)` with events:
 *    progress {pc} · installing {pkg} · confirm · done · cancelled ·
 *    permission · error {msg}
 *  - getActive() reports downloads still running, cancel(id) aborts one.
 */
object ApkInstaller {

    private data class Active(var pc: Int, var state: String)
    private data class Pending(val id: String, val pkg: String, var launchedAt: Long, var sawPause: Boolean)

    private val active = ConcurrentHashMap<String, Active>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()
    private val connections = ConcurrentHashMap<String, HttpURLConnection>()
    private val executor = Executors.newCachedThreadPool()

    @Volatile private var pending: Pending? = null

    lateinit var appContext: Context
        private set

    /** Set by MainActivity: receives each event as a JSON string. */
    var eventSink: ((String) -> Unit)? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        Notifier.createChannel(appContext)
    }

    private fun emit(id: String, type: String, extra: (JSONObject) -> Unit = {}) {
        val json = JSONObject()
        json.put("id", id)
        json.put("type", type)
        extra(json)
        eventSink?.invoke(json.toString())
    }

    fun activeJson(): String {
        val root = JSONObject()
        for ((id, a) in active) {
            val item = JSONObject()
            item.put("pc", a.pc)
            item.put("state", a.state)
            root.put(id, item)
        }
        return root.toString()
    }

    fun install(activity: Activity, url: String, id: String, title: String, sha256: String) {
        if (active.containsKey(id)) return
        // Android 8+ requires the "install from this source" grant first.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            emit(id, "permission")
            try {
                val settings = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.packageName)
                )
                activity.startActivity(settings)
            } catch (_: Exception) {
            }
            return
        }
        cancelledIds.remove(id)
        active[id] = Active(0, "download")
        executor.execute { download(activity, url, id, title, sha256) }
    }

    fun cancel(id: String) {
        cancelledIds.add(id)
        connections[id]?.disconnect()
        if (!active.containsKey(id)) {
            // Nothing downloading (e.g. the installer prompt is open): close the flow.
            if (pending?.id == id) pending = null
            emit(id, "cancelled")
        }
        // If a download is running, its loop sees the flag and emits "cancelled".
    }

    /** Called from MainActivity.onPause so an installer result is not read too early. */
    fun noteHostPaused() {
        pending?.sawPause = true
    }

    /** Called from MainActivity.onResume: did the pending install actually happen? */
    fun onHostResume() {
        val p = pending ?: return
        if (!p.sawPause) return
        pending = null
        if (isPackageInstalled(p.pkg)) {
            emit(p.id, "done")
            emit("", "pkgchanged")
        } else {
            emit(p.id, "cancelled")
        }
    }

    private fun isPackageInstalled(pkg: String): Boolean {
        if (pkg.isBlank()) return false
        return try {
            @Suppress("DEPRECATION")
            appContext.packageManager.getPackageInfo(pkg, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun download(activity: Activity, url: String, id: String, title: String, sha256: String) {
        val safeId = id.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val dir = File(appContext.cacheDir, "apks").apply { mkdirs() }
        val file = File(dir, "$safeId.apk")
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 20000
            conn.readTimeout = 30000
            connections[id] = conn
            conn.connect()
            if (conn.responseCode !in 200..299) throw Exception("HTTP " + conn.responseCode)
            val total = conn.contentLengthLong
            var done = 0L
            var lastPc = -1
            conn.inputStream.use { input ->
                FileOutputStream(file).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelledIds.contains(id)) throw InterruptedException("cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pc = (done * 100 / total).toInt()
                            if (pc != lastPc) {
                                lastPc = pc
                                active[id]?.pc = pc
                                emit(id, "progress") { it.put("pc", pc) }
                                Notifier.progress(appContext, id, title, pc)
                            }
                        }
                    }
                }
            }
            connections.remove(id)
            if (cancelledIds.contains(id)) throw InterruptedException("cancelled")

            if (sha256.isNotBlank() && !sha256Of(file).equals(sha256.trim(), ignoreCase = true)) {
                active.remove(id)
                Notifier.clear(appContext, id)
                emit(id, "error") { it.put("msg", "بصمة الملف غير مطابقة") }
                file.delete()
                return
            }

            val pkg = try {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageArchiveInfo(file.absolutePath, 0)?.packageName ?: ""
            } catch (_: Exception) {
                ""
            }
            active[id]?.state = "install"
            active[id]?.pc = 100
            pending = Pending(id, pkg, System.currentTimeMillis(), false)
            emit(id, "installing") { it.put("pkg", pkg) }
            Notifier.clear(appContext, id)

            val uri = FileProvider.getUriForFile(appContext, "com.mas.store.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.runOnUiThread {
                try {
                    activity.startActivity(intent)
                    emit(id, "confirm")
                } catch (e: Exception) {
                    pending = null
                    active.remove(id)
                    emit(id, "error") { it.put("msg", e.message ?: "") }
                }
            }
        } catch (e: InterruptedException) {
            connections.remove(id)
            active.remove(id)
            Notifier.clear(appContext, id)
            file.delete()
            emit(id, "cancelled")
        } catch (e: Exception) {
            connections.remove(id)
            active.remove(id)
            Notifier.clear(appContext, id)
            emit(id, "error") { it.put("msg", e.message ?: "") }
        }
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/** Small local-notification helper (download progress + store notifications). */
object Notifier {
    private const val CHANNEL_ID = "mas_installs"

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "MAS STORE", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }

    fun progress(context: Context, id: String, title: String, pc: Int) {
        show(context, id.hashCode(), title, "جاري التنزيل $pc%", pc)
    }

    fun show(context: Context, title: String, body: String) {
        show(context, (title + body).hashCode(), title, body, null)
    }

    fun clear(context: Context, id: String) {
        context.getSystemService(NotificationManager::class.java).cancel(id.hashCode())
    }

    private fun show(context: Context, notifId: Int, title: String, body: String, pc: Int?) {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.app.Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            android.app.Notification.Builder(context)
        }
        builder.setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(body)
            .setOnlyAlertOnce(true)
        if (pc != null) builder.setProgress(100, pc, false)
        try {
            context.getSystemService(NotificationManager::class.java).notify(notifId, builder.build())
        } catch (_: SecurityException) {
            // Notifications are optional; the in-page progress still works.
        }
    }
}
