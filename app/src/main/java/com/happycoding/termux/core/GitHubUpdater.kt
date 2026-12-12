package com.happycoding.termux.core

import android.content.Context
import android.content.Intent
import androidx.activity.result.activityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.happycoding.termux.R
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.net.ssl.SSLContext

class GitHubUpdater {

    private val repoOwner = "termux-learn-crypto"
    private val repoName = "happycoding-termux"
    private val apiUrl = "https://api.github.com/repos/$repoOwner/$repoName/releases/latest"

    // Update state
    private val _state = MutableStateFlow<String>("idle")
    val state: StateFlow<String> = _state.asStateFlow()

    private val _updateAvailable = MutableStateFlow<Boolean>(false)
    val updateAvailable: StateFlow<Boolean> = _updateAvailable.asStateFlow()

    private val _downloadProgress = MutableStateFlow(0.0f)
    val downloadProgress: StateFlow<Float> = _downloadProgress.asStateFlow()

    private val context: Context

    init {
        this.context = TermuxApp.context
    }

    /** Check for updates from GitHub API. */
    fun checkForUpdates() {
        _state.value = "checking"
        launch {
            try {
                val client = OkHttpClient()
                val request = Request.Builder().url(apiUrl).build()
                val response = client.newCall(request).execute()

                if (response.isSuccessful && response.body != null) {
                    val json = JSONObject(response.body!!.string())
                    val tagName = json.getString("tag_name")
                    val latestVersion = tagName.replace("v", "")

                    _state.value = "checking_complete"
                    _updateAvailable.value = isNewVersionAvailable(latestVersion)

                    if (_updateAvailable.value) {
                        _state.value = "update_available"
                    } else {
                        _state.value = "no_update"
                    }
                } else {
                    _state.value = "error: HTTP ${response.code}"
                }
            } catch (e: Exception) {
                _state.value = "error: ${e.message}"
                _updateAvailable.value = false
            }
        }
    }

    /** Check if the given version is newer than the current version. */
    private fun isNewVersionAvailable(latestVersion: String): Boolean {
        val currentVersion = getCurrentVersion()
        try {
            val currentParts = currentVersion.split(".").map { it.toInt() }
            val latestParts = latestVersion.split(".").map { it.toInt() }

            // Compare version numbers
            val maxLength = max(currentParts.size, latestParts.size)
            for (i in 0 until maxLength) {
                val currentPart = if (i < currentParts.size) currentParts[i] else 0
                val latestPart = if (i < latestParts.size) latestParts[i] else 0
                if (latestPart > currentPart) return true
                if (latestPart < currentPart) return false
            }
            return false // Same version
        } catch (e: Exception) {
            return false
        }
    }

    /** Get the current app version. */
    private fun getCurrentVersion(): String {
        return "${TermuxApp.context.packageManager.getPackageName(TermuxApp.context.applicationContext)?.let { pkg ->
            TermuxApp.context.packageManager.getPackageInfo(pkg.packageName, 0).versionName
        } ?: "0.0.0"}"
    }

    /** Download the new APK. */
    fun downloadApk(onProgress: (progress: Float) -> Unit = {}) {
        launch {
            _state.value = "downloading"

            // Get the latest release info
            val client = OkHttpClient()
            val request = Request.Builder().url(apiUrl).build()
            val response = client.newCall(request).execute()

            if (response.isSuccessful && response.body != null) {
                val json = JSONObject(response.body!!.string())
                val assets = json.getJSONArray("assets")

                // Find the debug APK asset
                var apkUrl = ""
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val assetName = asset.getString("name")
                    if (assetName.endsWith(".apk") && !assetName.contains("chroot") && !assetName.contains("x86")) {
                        apkUrl = asset.getString("browser_download_url")
                        break
                    }
                }

                if (apkUrl.isNotEmpty()) {
                    // Download the APK
                    val downloadRequest = Request.Builder().url(apkUrl).build()
                    val downloadResponse = client.newCall(downloadRequest).execute()

                    if (downloadResponse.isSuccessful && downloadResponse.body != null) {
                        val apkFile = File(context.filesDir, "happycoding-termux-update.apk")
                        val inputStream = downloadResponse.body!!.byteStream()
                        val outputStream = java.io.FileOutputStream(apkFile)

                        val buffer = ByteArray(8192)
                        var downloaded = 0L
                        var total = downloadResponse.body!!.contentLength().toLong()
                        var read: Int = 0

                        while (read != -1) {
                            read = inputStream.read(buffer).also { it ->
                                if (it > 0) downloaded += it
                            }
                            outputStream.write(buffer, 0, read)
                            _downloadProgress.value = if (total > 0) downloaded.toFloat() / total.toFloat() else 0f
                        }

                        outputStream.close()
                        inputStream.close()

                        _state.value = "downloaded"
                        installApk(apkFile)
                    }
                }
            }
        }
    }

    /** Install the downloaded APK. */
    private fun installApk(apkFile: File) {
        try {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW)
            intent.setDataAndType(android.net.Uri.fromFile(apkFile),
                "application/vnd.android.package-archive")
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)

            _state.value = "installed"
        } catch (e: Exception) {
            _state.value = "error_install: ${e.message}"
        }
    }

    /** Get the current update state as aFlow for UI observation. */
    fun observeState(): Flow<String> = state
    fun observeUpdateAvailable(): Flow<Boolean> = updateAvailable
    fun observeDownloadProgress(): Flow<Float> = downloadProgress
}