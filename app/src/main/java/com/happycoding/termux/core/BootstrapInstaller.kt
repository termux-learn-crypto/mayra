package com.happycoding.termux.core

import com.happycoding.termux.TermuxApp
import com.happycoding.termux.ui.theme.Theme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class BootstrapInstaller {

    // Bootstrap download URL based on ABI
    private const val BOOTSTRAP_URL_BASE =
        "https://github.com/termux/termux-packages/releases/download/bootstrap-2024.10.12-r1/bootstrap-"

    // Progress tracking
    private val _progress = MutableStateFlow(0.0f)
    val progress: StateFlow<Float> = _progress.asStateFlow()

    // Installation state
    private val _state = MutableStateFlow<String>("idle")
    val state: StateFlow<String> = _state.asStateFlow()

    // Paths - using the application's files directory
    private val bootstrapZip: File
    private val extractedDir: File
    private val doneMarker: File

    init {
        val appContext = TermuxApp.context
        bootstrapZip = File(appContext.filesDir, "bootstrap.zip")
        extractedDir = File(appContext.filesDir, "files")
        doneMarker = File(appContext.filesDir, ".bootstrap_done")
    }

    /** Install Bootstrap on first launch or if not already done. */
    fun install() {
        if (doneMarker.exists()) {
            _state.value = "already_done"
            return
        }

        _state.value = "starting"
        val abi = determineAbi()
        _state.value = "downloading"
        downloadBootstrap(abi) { totalBytes, downloadedBytes ->
            if (totalBytes > 0) {
                _progress.value = (downloadedBytes.toFloat() / totalBytes.toFloat()) * 100.0f
            }
        }
    }

    /** Determine the ABI based on the device architecture. */
    private fun determineAbi(): String {
        val osArch = System.getProperty("os.arch", "arm64").toLowerCase()
        return when (osArch) {
            "aarch64", "arm64" -> "aarch64"
            "arm", "armv7l", "armeabi-v7a" -> "arm"
            "x86_64" -> "x86_64"
            "i686", "x86" -> "x86"
            else -> "aarch64"
        }
    }

    /** Download the Bootstrap ZIP file with progress tracking. */
    private fun downloadBootstrap(abi: String, progressCallback: (total: Long, downloaded: Long) -> Unit) {
        val url = "$BOOTSTRAP_URL_BASE${abi}.zip"
        _state.value = "downloading"

        try {
            val connection = java.net.URL(url).openConnection()
            connection.connectTimeout = 120_000
            connection.readTimeout = 120_000
            if (connection.doInput) {
                val totalSize = connection.contentLength
                val inputStream = connection.inputStream
                val outputStream = java.io.FileOutputStream(bootstrapZip)

                val buffer = ByteArray(8192)
                var downloaded = 0L

                while (true) {
                    val read = inputStream.read(buffer).also { r ->
                        if (r <= 0) break
                    }
                    downloaded += r.toLong()
                    outputStream.write(buffer, 0, r)
                    progressCallback(totalSize, downloaded)
                }

                outputStream.close()
                inputStream.close()
            }
        } catch (e: Exception) {
            _state.value = "error: ${e.message}"
            throw RuntimeException("Failed to download bootstrap: ${e.message}", e)
        }

        _state.value = "extracting"
        extractBootstrap()
    }

    /** Extract the Bootstrap ZIP to the target directory. */
    private fun extractBootstrap() {
        try {
            extractedDir.mkdirs()

            ZipFile(bootstrapZip).use { zipFile ->
                val entries = zipFile.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement() as ZipEntry
                    val entryName = entry.name

                    // Skip directory entries
                    if (entry.name.endsWith("/") || entry.name.isEmpty()) continue

                    // Create the output file path
                    val normalizedName = entryName.startsWith("/") ? entryName.substring(1) : entryName
                    val outputFile = File(extractedDir, normalizedName)

                    // Create parent directories if needed
                    outputFile.parentFile.mkdirs()

                    // Extract the file
                    val inputStream = zipFile.inputStream(entry)
                    val outputStream = java.io.FileOutputStream(outputFile)

                    val buffer = ByteArray(8192)
                    var bytesRead: Int = 0
                    while (inputStream.read(buffer).also { it } != -1) {
                        outputStream.write(buffer, 0, it)
                    }

                    outputStream.close()
                    inputStream.close()
                }
            }

            // Set executable permissions on bin files
            File(extractedDir, "usr/bin").listFiles()?.forEach { File(it.path).execute().chmod("755") }

            // Create .bootstrap_done marker
            doneMarker.createNewFile()

            _state.value = "done"
            Theme.setDarkMode(false)
        } catch (e: Exception) {
            _state.value = "error_extract: ${e.message}"
            throw RuntimeException("Failed to extract bootstrap: ${e.message}", e)
        }
    }
}