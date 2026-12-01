package app.mrai.godseye

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * One-key in-app updater.
 *
 * The Build APK workflow publishes every successful build as a GitHub
 * release (tag vX.Y.Z, asset app-debug.apk). This checker asks the
 * releases API for the latest one, compares its version with the installed
 * app, and — on the user's one tap — downloads the APK and opens the
 * system installer. No store, no extra dependencies: plain
 * HttpURLConnection + org.json, both in the Android framework.
 */
object UpdateChecker {
    private const val REPO = "mrai-tech/mrai-gods-eye"
    private const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private val mainHandler = Handler(Looper.getMainLooper())

    data class Update(val versionName: String, val apkUrl: String, val notes: String)

    /** True when [latest] (e.g. "v1.1.0") is newer than [current] ("1.0.1"). */
    fun isNewer(latest: String, current: String): Boolean {
        val l = latest.trimStart('v').split('.').map { it.toIntOrNull() ?: 0 }
        val c = current.trimStart('v').split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(l.size, c.size)) {
            val lv = l.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (lv != cv) return lv > cv
        }
        return false
    }

    private fun installedVersion(context: Context): String =
        try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0.0.0"
        } catch (_: Exception) {
            "0.0.0"
        }

    /**
     * Ask GitHub for the latest release. Runs on a background thread and
     * calls [onResult] on the main thread with the update, or null when
     * there is none / the check failed (offline, no release yet, rate
     * limited). A failed check is silent — it never nags the user.
     */
    fun check(context: Context, onResult: (Update?) -> Unit) {
        Thread {
            val update = try {
                val conn = (URL(LATEST_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "mrai-gods-eye-updater")
                }
                if (conn.responseCode != 200) null else {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    val tag = json.optString("tag_name", "")
                    val assets = json.optJSONArray("assets")
                    var apkUrl: String? = null
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val a = assets.getJSONObject(i)
                            if (a.optString("name", "").endsWith(".apk")) {
                                apkUrl = a.optString("browser_download_url", "")
                                break
                            }
                        }
                    }
                    val current = installedVersion(context)
                    if (tag.isNotBlank() && !apkUrl.isNullOrBlank() && isNewer(tag, current)) {
                        Update(tag.trimStart('v'), apkUrl, json.optString("body", ""))
                    } else null
                }
            } catch (_: Exception) {
                null
            }
            mainHandler.post { onResult(update) }
        }.start()
    }

    /** Download the APK and open the system installer. One tap from the user. */
    fun downloadAndInstall(activity: Activity, update: Update) {
        Toast.makeText(activity, "Downloading Mrai God’s Eye v${update.versionName}…", Toast.LENGTH_LONG).show()
        Thread {
            try {
                val conn = (URL(update.apkUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    setRequestProperty("User-Agent", "mrai-gods-eye-updater")
                    instanceFollowRedirects = true
                }
                if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
                val outFile = File(activity.getExternalFilesDir(null), "mrai-gods-eye-update.apk")
                conn.inputStream.use { input ->
                    FileOutputStream(outFile).use { out -> input.copyTo(out) }
                }
                val uri: Uri = FileProvider.getUriForFile(
                    activity, "${activity.packageName}.fileprovider", outFile
                )
                val install = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                mainHandler.post { activity.startActivity(install) }
            } catch (_: Exception) {
                mainHandler.post {
                    Toast.makeText(activity, "Update download failed — check your connection and try again", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }
}
