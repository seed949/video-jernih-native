package com.dorry.videojernih

import android.Manifest
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.webkit.DownloadListener
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * Video Jernih — aplikasi Android native (Kotlin + WebView).
 *
 * Halaman pemroses video (video-jernih.html) dibundel sebagai aset lokal
 * dan dimuat dari file:///android_asset/ sehingga aplikasi jalan OFFLINE.
 *
 * Inti perbaikan dibanding versi web: WebView di sini PUNYA handler
 * unduhan yang benar, dan semua tombol simpan di halaman dialihkan ke
 * [SaveBridge] — jadi "Simpan hasil ke HP" benar-benar menulis file
 * MP4 ke folder Movies/Video Jernih lewat MediaStore, bukan membuka pemutar video.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null

    private val pickFile = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        fileChooserCallback?.onReceiveValue(uri?.let { arrayOf(it) })
        fileChooserCallback = null
    }

    private val requestMediaPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { /* Pemilih file (SAF) tetap jalan walau izin ditolak. */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestMediaPermissionIfNeeded()

        webView = WebView(this)
        setContentView(webView)
        configureWebView()
        webView.loadUrl("file:///android_asset/video-jernih.html")
    }

    private fun requestMediaPermissionIfNeeded() {
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_IMAGES,
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestMediaPermission.launch(missing.toTypedArray())
        }
    }

    private fun configureWebView() {
        val settings: WebSettings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = true
        // Export memutar video secara programatik; jangan minta gestur.
        settings.mediaPlaybackRequiresUserGesture = false

        webView.addJavascriptInterface(SaveBridge(this, webView), "AndroidSave")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                // Pasang pengalih tombol simpan ke bridge native.
                view.evaluateJavascript(BRIDGE_JS, null)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean {
                // Semua URL (termasuk blob:) tetap di dalam WebView.
                return false
            }
        }

        webView.setDownloadListener(
            DownloadListener { url, _userAgent, contentDisposition, mimeType, _contentLength ->
                handleDownload(url, contentDisposition, mimeType)
            },
        )

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams,
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                // Input halaman menerima video/* dan image/*.
                pickFile.launch(arrayOf("video/*", "image/*"))
                return true
            }
        }
    }

    /**
     * DownloadListener — jaring pengaman untuk unduhan apa pun yang
     * lolos dari pengalih tombol simpan (mis. unduhan dari menu
     * tekan-lama). Blob URL TIDAK bisa diunduh DownloadManager,
     * jadi blob dialirkan lewat bridge yang sama; URL http(s) biasa
     * baru memakai DownloadManager.
     */
    private fun handleDownload(url: String?, contentDisposition: String?, mimeType: String?) {
        if (url.isNullOrBlank()) return
        if (url.startsWith("blob:")) {
            val fileName = parseFileName(contentDisposition)
                ?: guessFileNameFromMime(mimeType)
            // Pastikan skrip bridge terpasang, lalu alirkan blob-nya.
            webView.evaluateJavascript(BRIDGE_JS, null)
            webView.postDelayed({
                val js = "window.__vjDownloadBlob && window.__vjDownloadBlob(" +
                    "'${url.replace("'", "\\'")}', '${fileName.replace("'", "\\'")}')"
                webView.evaluateJavascript(js, null)
            }, 300)
            return
        }
        if (url.startsWith("http://") || url.startsWith("https://")) {
            val fileName = parseFileName(contentDisposition)
                ?: guessFileNameFromMime(mimeType)
            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle(fileName)
                .setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED,
                )
                .setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS,
                    fileName,
                )
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            Toast.makeText(this, "Mengunduh $fileName…", Toast.LENGTH_SHORT).show()
        }
    }

    private fun parseFileName(contentDisposition: String?): String? {
        if (contentDisposition.isNullOrBlank()) return null
        val match = Regex("filename\\s*=\\s*\"?([^\";]+)\"?")
            .find(contentDisposition) ?: return null
        return match.groupValues[1].trim().takeIf { it.isNotEmpty() }
    }

    private fun guessFileNameFromMime(mimeType: String?): String {
        val ext = when {
            mimeType?.contains("mp4") == true -> "mp4"
            mimeType?.contains("webm") == true -> "webm"
            mimeType?.contains("png") == true -> "png"
            mimeType?.contains("jpeg") == true || mimeType?.contains("jpg") == true -> "jpg"
            else -> "mp4"
        }
        return "video-jernih.$ext"
    }

    override fun onBackPressed() {
        // Biarkan guard riwayat halaman menangani Back dulu (popstate);
        // kalau tidak ada riwayat WebView, keluar seperti biasa.
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        if (::webView.isInitialized) {
            webView.destroy()
        }
        super.onDestroy()
    }

    companion object {
        /**
         * Skrip yang diinjeksikan ke halaman setelah dimuat. Tugasnya:
         * 1. Mengalihkan SEMUA tombol simpan halaman (Simpan ke HP,
         *    Unduh langsung, Buka di tab baru) ke bridge native —
         *    ketukan simpan tidak pernah lagi membuka pemutar video.
         * 2. Membaca blob hasil lewat fetch, mengirim isinya ke
         *    AndroidSave dalam potongan base64, lalu menutup dengan
         *    finishSave(namaFile, mimeType).
         * 3. Menerima kabar balik dari native lewat __vjOnSaved dan
         *    menampilkannya di baris status halaman.
         *
         * Skrip ini TIDAK mengubah file HTML yang dibundel; halaman
         * tetap apa adanya, pengalihnya dipasang dari sisi native.
         */
        private const val BRIDGE_JS = """(function(){
  if (window.__vjBridgeInstalled) return;
  window.__vjBridgeInstalled = true;
  var CHUNK = 512 * 1024;
  function mimeFor(name){
    if (/\.mp4$/i.test(name)) return 'video/mp4';
    if (/\.webm$/i.test(name)) return 'video/webm';
    if (/\.png$/i.test(name)) return 'image/png';
    return 'image/jpeg';
  }
  function setStatus(msg){
    var el = document.getElementById('status');
    if (el) el.textContent = msg;
  }
  function saveBlob(blobUrl, fileName){
    if (!blobUrl || blobUrl === '#') { setStatus('Belum ada hasil. Proses dulu videonya ya.'); return; }
    setStatus('Menyimpan ke HP… jangan tutup aplikasi ini.');
    fetch(blobUrl).then(function(r){ return r.arrayBuffer(); }).then(function(buf){
      var bytes = new Uint8Array(buf);
      var total = Math.max(1, Math.ceil(bytes.length / CHUNK));
      var i = 0;
      function sendNext(){
        if (i >= total) { AndroidSave.finishSave(fileName, mimeFor(fileName)); return; }
        var start = i * CHUNK, end = Math.min(bytes.length, start + CHUNK);
        var slice = bytes.subarray(start, end);
        var s = '';
        for (var j = 0; j < slice.length; j += 8192) {
          s += String.fromCharCode.apply(null, slice.subarray(j, Math.min(slice.length, j + 8192)));
        }
        AndroidSave.receiveChunk(i, total, btoa(s));
        i++;
        setTimeout(sendNext, 0);
      }
      sendNext();
    }).catch(function(){
      setStatus('Gagal membaca hasil. Coba proses ulang videonya.');
    });
  }
  window.__vjDownloadBlob = function(url, fileName){
    saveBlob(url, fileName || 'video-jernih.mp4');
  };
  window.__vjOnSaved = function(ok, info){
    var el = document.getElementById('status');
    if (ok) {
      if (el) el.textContent = 'Tersimpan di Galeri (Movies/Video Jernih): ' + info + ' — cek aplikasi Files atau Galeri.';
      var sm = document.getElementById('saveMethod');
      if (sm) sm.textContent = 'Tersimpan di Galeri (Movies/Video Jernih): ' + info;
    } else {
      if (el) el.textContent = 'Gagal menyimpan: ' + info;
    }
  };
  function routeSave(e){
    e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation();
    var link = document.getElementById('downloadLink');
    var href = link ? link.href : null;
    var name = (link && link.getAttribute('download')) || 'video-jernih.mp4';
    saveBlob(href, name);
  }
  ['saveBtn','barSaveBtn','downloadLink','barDownloadLink','openTabLink'].forEach(function(id){
    var el = document.getElementById(id);
    if (el) el.addEventListener('click', routeSave, true);
  });
  var sm = document.getElementById('saveMethod');
  if (sm) sm.textContent = 'Aplikasi Video Jernih: tombol simpan menyimpan file langsung ke folder Movies/Video Jernih di HP ini (muncul di Galeri).';
})();"""
    }
}
