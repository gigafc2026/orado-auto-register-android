# Orado Auto Helper (Android)

Aplikasi Android pendamping untuk **login otomatis dan pendaftaran turnamen otomatis** di aplikasi
**ORADO — Domino Nasional** (`id.co.orado`), dengan banyak akun dan jadwal waktu per akun.

Ini repo terpisah dari versi web/desktop (`orado-auto-register`). Versi web mengotomasi
`https://orado.game` lewat browser; versi Android ini mengotomasi **aplikasi ORADO yang terpasang
di ponsel** lewat **AccessibilityService** — mengetuk layar dan mengetik ke kolom teks, sama seperti
tangan Anda.

---

## Cara kerja

Aplikasi ORADO adalah aplikasi native, bukan halaman web. Karena itu tidak ada selector HTML untuk
diklik. Aplikasi ini memakai `AccessibilityService` Android untuk:

- **mengetuk koordinat** layar (`dispatchGesture`),
- **mengetik** ke kolom yang sedang fokus (`ACTION_SET_TEXT`, dengan fallback tempel papan klip),
- **membuka** aplikasi ORADO, menekan kembali/home,
- **menggeser** layar (swipe).

Koordinat direkam sebagai pecahan **0–1** dari lebar dan tinggi layar, sehingga tetap tepat di
ponsel dengan resolusi berbeda.

---

## Alur pakai

### 1. Aktifkan layanan aksesibilitas

Buka aplikasi → kartu **Layanan aksesibilitas** → **Buka Setelan** → pilih *Orado Auto Helper* →
aktifkan. Tanpa ini, tidak ada ketukan yang bisa dijalankan.

### 2. Tambah akun

Kartu **Akun** → **+ Tambah akun** → isi label, username, password.

Password disimpan hanya di penyimpanan privat aplikasi (`/data/data/com.gigafc2026.oradohelper/`)
dan tidak dikirim ke mana pun.

### 3. Rekam skenario

Kartu **Skenario** punya dua slot: **Login** dan **Daftar turnamen**. Tekan **Rekam** pada salah satu.

Panel rekam muncul mengambang di layar:

| Tombol | Fungsi |
| --- | --- |
| **Klik** | Memasang lapisan transparan sekali. Ketuk posisi tombol di ORADO → posisi itu dicatat sebagai langkah klik. ORADO tidak ikut tertekan saat merekam, itu normal. |
| **Ketik** | Membuka kartu isian teks. Ketuk kolomnya lalu ketik dengan keyboard, atau tekan tombol cepat `{{username}}` / `{{password}}` / **Tempel** bila keyboard tidak muncul. Tekan **Tambah** untuk menyimpan langkah. |
| **Tunggu** | Menambah jeda 1,5 detik (untuk menunggu layar termuat). |
| **Kembali** | Mencatat penekanan tombol kembali. |
| **Simpan** | Menyimpan rekaman ke skenario (menggantikan isi sebelumnya). |
| **Batal** | Membuang rekaman. |

Alur yang disarankan:

1. Buka ORADO secara manual dulu, lihat posisi tombolnya, lalu kembali ke pengaturan akun.
2. Rekam **Login**: `Klik` ikon profil → `Klik` kolom username → `Ketik {{username}}` → `Klik` kolom
   password → `Ketik {{password}}` → `Klik` tombol masuk → `Tunggu`.
3. Rekam **Daftar turnamen** dari keadaan sudah login: `Klik` menu turnamen → `Klik` tombol daftar.

### 4. Buat jadwal

Kartu **Jadwal** → **+ Tambah jadwal** → nama, akun, jam, hari. Satu jadwal terikat satu akun, jadi
"akun A pukul 19:55, akun B pukul 20:10" cukup dibuat dua jadwal.

### 5. Nyalakan penjadwal

Kartu **Penjadwal** → **Mulai penjadwal**. Layanan berjalan di latar depan (ada notifikasi tetap),
memeriksa jadwal tiap 20 detik, dan menjalankan skenario akun yang waktunya tiba. Toleransi
keterlambatan 10 menit membuat jadwal tetap jalan bila ponsel baru dinyalakan.

Tombol **Jalankan** pada jadwal atau akun mengeksekusi segera untuk uji coba. Hasil dan log langkah
muncul di kartu **Riwayat**.

---

## Build

Butuh JDK 17 dan Android SDK (platform 34, build-tools 34).

**Android Studio** — buka folder ini, biarkan Gradle sinkron, lalu *Run*.

**Baris perintah**

```bash
echo "sdk.dir=/path/ke/Android/Sdk" > local.properties
./gradlew assembleDebug        # hasil: app/build/outputs/apk/debug/app-debug.apk
```

Pasang ke ponsel:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Catatan build

- **Tanpa dependensi eksternal** — hanya API framework Android (Activity, LinearLayout, AlertDialog),
  jadi APK kecil dan tidak butuh AndroidX/Compose.
- `minSdk 26` (Android 8), `targetSdk 34`.
- Gradle wrapper sudah disertakan (`gradlew`, `gradlew.bat`, Gradle 8.7), jadi tidak perlu memasang
  Gradle global.

---

## Batasan yang perlu diketahui

- **Koordinat terikat tata letak.** Kalau tampilan ORADO berubah (tombol pindah, pop-up baru) atau
  Anda mengganti orientasi layar, rekam ulang skenario terdampak.
- **Tidak membaca isi layar.** Tidak ada verifikasi apakah pendaftaran berhasil; aplikasi hanya
  menjalankan urutan ketukan. Periksa kartu **Riwayat** dan aplikasi ORADO setelahnya.
- **Login berulang.** Berbeda dari versi web yang menyimpan sesi browser, di sini tidak ada deteksi
  "sudah login". Skenario login akan dijalankan setiap kali; buat langkah login yang aman diulang
  (mis. berhenti di halaman login bila sudah masuk).
- **Ketikan di aplikasi non-native** (Flutter/Unity/WebView) bisa ditolak `ACTION_SET_TEXT`; aplikasi
  otomatis mencoba jalur tempel papan klip.
- **Baterai & izin.** Layanan latar depan dan aksesibilitas memakai daya; sebagian ponsel (Xiaomi,
  Oppo, Vivo) mematikan aplikasi latar belakang kecuali Anda mengecualikannya dari penghemat baterai.
- **Bukan API resmi.** Semua interaksi meniru manusia mengetuk layar. Periksa ketentuan penggunaan
  ORADO; multi-akun dan otomasi bisa dibatasi pihak platform, dan keputusan memakainya ada di tangan
  Anda.

## Keamanan

- Aksesibilitas adalah izin luas: aplikasi ini secara teknis bisa melihat dan menyentuh layar
  aplikasi lain. Kode sumbernya terbuka di repo ini — periksa, dan hanya aktifkan bila Anda paham.
- Password tersimpan tanpa enkripsi tambahan di penyimpanan privat aplikasi (terlindungi sandbox
  Android). Jangan pasang APK ini di perangkat bersama.
- Tidak ada koneksi jaringan keluar sama sekali: tidak ada telemetri, tidak ada unggahan data.

## Riwayat versi

- **1.2** — Memperbaiki rekaman skenario yang tidak tersimpan. Tombol **Simpan** hanya menulis langkah
  ke objek di memori, sedangkan kartu Skenario memuat ulang konfigurasi dari berkas sehingga hasil
  rekaman hilang; kini hasil rekaman ditulis ke `config.json` lebih dulu. Karena Runner dan penjadwal
  juga membaca dari berkas, skenario yang direkam baru sekarang benar-benar ikut dijalankan.
- **1.1** — Memperbaiki crash saat menekan tombol **Ketik** di panel rekam. Dialog bawaan Android tidak
  bisa ditampilkan dari layanan aksesibilitas (konteks Service tanpa window token → `BadTokenException`),
  sehingga isian teks kini berupa kartu overlay yang mampu menerima fokus, dengan tombol cepat
  `{{username}}`, `{{password}}`, dan **Tempel** sebagai jalan bila keyboard tidak muncul.
- **1.0** — Rilis pertama.

## Struktur

```
app/src/main/java/com/gigafc2026/oradohelper/
  MainActivity.kt       layar utama: akun, skenario, jadwal, riwayat, setelan
  AutoService.kt        AccessibilityService: ketuk, ketik, swipe, jalankan langkah
  RecorderOverlay.kt    panel mengambang untuk merekam langkah
  Runner.kt             menjalankan satu akun + mencatat log
  SchedulerService.kt   layanan latar depan pemeriksa jadwal
  BootReceiver.kt       menyalakan penjadwal setelah ponsel dinyalakan
  Config.kt             model data + penyimpanan JSON di penyimpanan privat
```
