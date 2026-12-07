package com.dorry.videojernih

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream

/**
 * Bridge penyimpanan hasil Video Jernih.
 *
 * Masalah yang diselesaikan: di dalam WebView, `navigator.share` dengan
 * file biasanya tidak ada dan anchor `<a download>` ke blob URL justru
 * menavigasi ke blob sehingga video diputar, bukan diunduh. Karena itu
 * halaman tidak lagi mengandalkan browser untuk menyimpan: JavaScript
 * yang diinjeksikan MainActivity membaca blob hasil, mengirim isinya
 * ke sini dalam potongan base64, dan bridge ini menulis file-nya
 * langsung ke MediaStore (folder Download) — jadi file BENAR-BENAR
 * tersimpan di HP dan muncul di Galeri/Files.
 */
class SaveBridge(
    private val context: Context,
    private val webView: WebView,
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    // File sementara tempat potongan-potongan hasil dikumpulkan.
    // Ditulis ke disk (bukan memori) supaya video besar tidak OOM.
    private val tmpFile: File
        get() = File(context.cacheDir, "vj-result.tmp")

    private var expectedChunks = 0
    private var receivedChunks = 0

    @JavascriptInterface
    fun receiveChunk(index: Int, totalChunks: Int, base64: String): Boolean {
        return try {
            synchronized(this) {
                if (index == 0) {
                    // Potongan pertama: mulai file baru.
                    if (tmpFile.exists()) tmpFile.delete()
                    expectedChunks = totalChunks
                    receivedChunks = 0
                }
                val bytes = Base64.decode(base64, Base64.DEFAULT)
                FileOutputStream(tmpFile, true).use { it.write(bytes) }
                receivedChunks++
            }
            true
        } catch (e: Exception) {
            reportError("gagal menerima data (${e.message})")
            false
        }
    }

    @JavascriptInterface
    fun finishSave(fileName: String, mimeType: String) {
        Thread {
            val safeName = fileName.ifBlank { "video-jernih.mp4" }
            try {
                val src = tmpFile
                if (!src.exists() || src.length() == 0L) {
                    reportError("hasil kosong — coba proses ulang videonya")
                    return@Thread
                }
                val isVideo = mimeType.startsWith("video/")
                val isImage = mimeType.startsWith("image/")
                val collection: Uri = when {
                    isVideo -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    isImage -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    // File masuk ke folder Download, tapi tetap terindeks
                    // di tabel media (Video/Images) sehingga muncul di Galeri.
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(collection, values)
                    ?: throw IllegalStateException("MediaStore menolak menyimpan file")
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        src.inputStream().use { input -> input.copyTo(out) }
                    } ?: throw IllegalStateException("tidak bisa membuka tujuan simpan")
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                src.delete()
                reportSaved(safeName)
            } catch (e: Exception) {
                try { tmpFile.delete() } catch (_: Exception) { }
                reportError(e.message ?: "penyimpanan gagal")
            }
        }.start()
    }

    @JavascriptInterface
    fun saveError(message: String) {
        reportError(message)
    }

    private fun reportSaved(displayName: String) {
        mainHandler.post {
            Toast.makeText(
                context,
                "Tersimpan di Download: $displayName",
                Toast.LENGTH_LONG,
            ).show()
            val js = "window.__vjOnSaved && window.__vjOnSaved(true, " +
                "'${displayName.replace("'", "\\'")}')"
            webView.evaluateJavascript(js, null)
        }
    }

    private fun reportError(message: String) {
        mainHandler.post {
            Toast.makeText(context, "Gagal menyimpan: $message", Toast.LENGTH_LONG).show()
            val js = "window.__vjOnSaved && window.__vjOnSaved(false, " +
                "'${message.replace("'", "\\'")}')"
            webView.evaluateJavascript(js, null)
        }
    }
}
