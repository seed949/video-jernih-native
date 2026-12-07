# Video Jernih — aplikasi Android native

Aplikasi Android (Kotlin) untuk menjernihkan video 360p yang burem ke
720p/1080p. Halaman pemrosesnya (`app/src/main/assets/video-jernih.html`,
hasil export artifact web `video-jernih` v5) dibundel sebagai aset lokal
dan dimuat dari `file:///android_asset/` — aplikasi jalan **offline**,
tanpa internet.

## Masalah yang diselesaikan

Versi web Video Jernih diperbaiki 4x tapi tetap TIDAK BISA download saat
dibuka di dalam WebView aplikasi Muse di HP Seed (Motorola G67 Power 5G,
Android 15): tombol simpan malah memutar video, tidak ada file yang
tersimpan di galeri/Download. Penyebabnya: WebView itu tidak punya
download handler dan share sheet file — `navigator.share` dengan file
tidak ada, dan anchor `<a download>` ke blob URL justru menavigasi ke
blob sehingga video diputar.

APK ini memperbaikinya di sisi native:

- **Bridge simpan (`SaveBridge.kt`)** — JavaScript yang diinjeksikan
  `MainActivity` mengalihkan SEMUA tombol simpan halaman (Simpan ke HP,
  Unduh langsung, Buka di tab baru) ke bridge native. Blob hasil dibaca
  lewat `fetch`, dikirim ke native dalam potongan base64, lalu ditulis
  langsung ke **MediaStore folder Download** — file BENAR-BENAR tersimpan
  dan muncul di Galeri/Files. Ketukan simpan tidak pernah lagi membuka
  pemutar video.
- **`DownloadListener`** di WebView sebagai jaring pengaman: unduhan
  blob dialirkan lewat bridge yang sama; URL http(s) biasa memakai
  DownloadManager.
- **Pemilih file (`onShowFileChooser`)** — tombol "Pilih video / gambar"
  di halaman jalan lewat Storage Access Framework (tanpa itu tombolnya
  mati di WebView).
- **Izin media** diminta sekali di awal (Android 13+: `READ_MEDIA_VIDEO`
  / `READ_MEDIA_IMAGES`; Android ≤12: `READ_EXTERNAL_STORAGE`).
- **Tanpa permission INTERNET** untuk fungsi inti.
- Tombol Back memakai guard riwayat halaman supaya hasil render tidak
  hilang saat ditekan (sudah ada di halaman web-nya).
- `configChanges` di manifest supaya rotasi layar tidak me-reset render.

## Build

GitHub Actions (`.github/workflows/build-apk.yml`): JDK 17, Gradle
`assembleDebug` (auto-signed, bisa di-install). Verifikasi di workflow:
`apksigner verify`, package `com.dorry.videojernih` versionCode 1 /
versionName 1.0.0, `DownloadListener` + `SaveBridge` ada di dex, tidak
ada permission INTERNET. APK dirilis sebagai GitHub Release
`v1.0.0-native`.

Build lokal:

```bash
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

## Yang sudah vs belum dites

Sudah (di build CI):
- Build Gradle hijau, APK terverifikasi tanda tangannya, package +
  version benar, `DownloadListener` + `SaveBridge` ada di dex, tidak ada
  permission INTERNET.

Belum (tidak bisa dari sini):
- Tes buka aplikasi di HP, pilih video, proses, lalu ketuk simpan dan
  memeriksa file MP4 benar-benar ada di folder Download / Galeri.
  **Seed harus mencoba ini di HP-nya.** Kalau tombol simpan tetap
  bermasalah, laporkan tulisan di baris status halaman dan isi toast
  yang muncul.
