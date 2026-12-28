package com.vidyamandir.schoolmanager.util

import android.app.Activity
import android.app.ProgressDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class AppVersionInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val releaseNotes: String = "Bug fixes and improvements.",
    val forceUpdate: Boolean = false
)

object AppUpdateChecker {

    // Replace with your public GitHub raw version.json URL if repo name differs
    const val VERSION_JSON_URL =
        "https://raw.githubusercontent.com/tapasm569/Vivekananda-School/main/version.json"

    fun getCurrentVersionCode(context: Context): Int {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                info.versionCode
            }
        } catch (_: Exception) {
            1
        }
    }

    fun getCurrentVersionName(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }
    }

    fun checkForUpdate(
        activity: Activity,
        scope: CoroutineScope,
        showUpToDateToast: Boolean = false
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val url = URL("$VERSION_JSON_URL?t=${System.currentTimeMillis()}")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                    useCaches = false
                }

                if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                    throw Exception("Server returned HTTP ${conn.responseCode}")
                }

                val jsonText = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val json = JSONObject(jsonText)
                val remoteInfo = AppVersionInfo(
                    versionCode = json.getInt("versionCode"),
                    versionName = json.getString("versionName"),
                    apkUrl = json.getString("apkUrl"),
                    releaseNotes = json.optString("releaseNotes", "Bug fixes and improvements."),
                    forceUpdate = json.optBoolean("forceUpdate", false)
                )

                val currentCode = getCurrentVersionCode(activity)

                withContext(Dispatchers.Main) {
                    if (activity.isFinishing || activity.isDestroyed) return@withContext
                    if (remoteInfo.versionCode > currentCode && remoteInfo.apkUrl.isNotBlank()) {
                        showUpdateDialog(activity, scope, remoteInfo)
                    } else if (showUpToDateToast) {
                        val currentName = getCurrentVersionName(activity)
                        Toast.makeText(
                            activity,
                            "You are on the latest version (v$currentName)",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (e: Exception) {
                if (showUpToDateToast) {
                    withContext(Dispatchers.Main) {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            Toast.makeText(
                                activity,
                                "Update check failed: ${e.message}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
        }
    }

    private fun showUpdateDialog(
        activity: Activity,
        scope: CoroutineScope,
        info: AppVersionInfo
    ) {
        val currentName = getCurrentVersionName(activity)
        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle("Update Available (v${info.versionName})")
            .setMessage(
                "Current version: v$currentName\n" +
                    "New version: v${info.versionName}\n\n" +
                    "What's New:\n${info.releaseNotes}"
            )
            .setCancelable(!info.forceUpdate)
            .setPositiveButton("Update Now") { _, _ ->
                if (canInstallPackages(activity)) {
                    downloadAndInstallApk(activity, scope, info)
                } else {
                    requestInstallPermission(activity)
                }
            }

        if (!info.forceUpdate) {
            builder.setNegativeButton("Later", null)
        }

        builder.show()
    }

    private fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    private fun requestInstallPermission(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Toast.makeText(
                activity,
                "Allow 'Install unknown apps', then tap Update Now again.",
                Toast.LENGTH_LONG
            ).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}")
            )
            activity.startActivity(intent)
        }
    }

    @Suppress("DEPRECATION")
    private fun downloadAndInstallApk(
        activity: Activity,
        scope: CoroutineScope,
        info: AppVersionInfo
    ) {
        val progress = ProgressDialog(activity).apply {
            setTitle("Downloading Update v${info.versionName}")
            setMessage("Please wait...")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            isIndeterminate = false
            max = 100
            setCancelable(false)
            show()
        }

        scope.launch(Dispatchers.IO) {
            try {
                val updatesDir = File(activity.cacheDir, "updates").apply { mkdirs() }
                val apkFile = File(updatesDir, "vivekananda_update_${info.versionName}.apk")
                if (apkFile.exists()) apkFile.delete()

                val conn = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15000
                    readTimeout = 30000
                }
                conn.connect()

                if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                    throw Exception("Download failed (HTTP ${conn.responseCode})")
                }

                val totalBytes = conn.contentLength.toLong()
                var downloadedBytes = 0L

                conn.inputStream.use { input ->
                    FileOutputStream(apkFile).use { output ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            downloadedBytes += count
                            if (totalBytes > 0) {
                                val pct = ((downloadedBytes * 100) / totalBytes).toInt()
                                withContext(Dispatchers.Main) {
                                    if (!activity.isFinishing && !activity.isDestroyed) {
                                        runCatching { progress.progress = pct }
                                    }
                                }
                            }
                        }
                        output.flush()
                    }
                }
                conn.disconnect()

                withContext(Dispatchers.Main) {
                    runCatching { if (progress.isShowing) progress.dismiss() }
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        launchApkInstaller(activity, apkFile)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    runCatching { if (progress.isShowing) progress.dismiss() }
                    if (!activity.isFinishing && !activity.isDestroyed) Toast.makeText(
                        activity,
                        "Update download failed: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun launchApkInstaller(activity: Activity, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(intent)
    }
}
