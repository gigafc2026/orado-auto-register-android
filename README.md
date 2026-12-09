# Orado Metro (Android)

Aplikasi Android pendamping untuk **pendaftaran turnamen otomatis** di aplikasi
**ORADO — Domino Nasional** (`id.co.orado`), dengan banyak akun dan jadwal waktu per akun.

Login **tidak** diotomasi. Sesi ORADO tetap tersimpan di ponsel setelah Anda pernah login sendiri,
jadi aplikasi ini hanya mengklik daftar turnamen tepat pada jam jadwal.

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

Buka aplikasi → kartu **Layanan aksesibilitas** → **Buka Setelan** → pilih *Orado Metro* →
aktifkan. Tanpa ini, tidak ada ketukan yang bisa dijalankan.

### 2. Tambah akun

Kartu **Akun** → **+ Tambah akun** → isi label, username, password.

Password disimpan hanya di penyimpanan privat aplikasi (`/data/data/com.gigafc2026.oradohelper/`)
dan tidak dikirim ke mana pun.

### 3. Rekam skenario daftar turnamen

Kartu **Skenario** punya satu slot: **Daftar turnamen**. Tekan **Rekam**. Login manual di ORADO
sekali di awal; langkah login tidak perlu dan tidak akan direkam.

Panel rekam muncul mengambang di layar dan **bisa digeser**: seret judul panel (atau ikon `≡`) ke tempat lain, sehingga panel tidak menutupi tombol ORADO yang akan diklik. Tombol panel tetap bisa diketuk seperti biasa, dan posisi panel bertahan selama perekaman.

| Tombol | Fungsi |
| --- | --- |
| **≡ / judul** | Pegangan geser — seret untuk memindahkan panel ke mana pun di layar. |
| **Klik** | Memasang lapisan transparan sekali. Ketuk posisi tombol di ORADO → posisi itu dicatat sebagai langkah klik. ORADO tidak ikut tertekan saat merekam, itu normal. |
| **Ketik** | Membuka kartu isian teks. Ketuk kolomnya lalu ketik dengan keyboard, atau tekan tombol cepat `{{username}}` / `{{password}}` / **Tempel** bila keyboard tidak muncul. Tekan **Tambah** untuk menyimpan langkah. |
| **Tunggu** | Menambah jeda 1,5 detik (untuk menunggu layar termuat). |
| **Kembali** | Mencatat penekanan tombol kembali. |
| **Simpan** | Menyimpan rekaman ke skenario (menggantikan isi sebelumnya). |
| **Batal** | Membuang rekaman. |

Alur yang disarankan:

1. Login sendiri sekali di ORADO secara manual, lalu biarkan sesinya tersimpan.
2. Buka halaman turnamen, perhatikan posisi tombolnya, lalu kembali ke aplikasi ini.
3. Rekam **Daftar turnamen**: `Klik` menu turnamen → `Klik` tombol daftar → `Tunggu` bila layar perlu termuat.

### 4. Buat jadwal

Kartu **Jadwal** → **+ Tambah jadwal** → nama, akun, jam:menit, **detik**, hari. Detik ikut diatur
karena turnamen penuh dalam hitungan detik; tanpa presisi detik, klik bisa mendarat terlalu awal
(tombol belum aktif) atau terlalu lambat (kuota habis). Satu jadwal terikat satu akun, jadi
"akun A 19:55:00, akun B 20:10:00" cukup dibuat dua jadwal.

### 5. Nyalakan penjadwal

Kartu **Penjadwal** → **Mulai penjadwal**. Layanan latar depan hanya **aktif pukul 08.30–21.30 WIB**;
di luar jam itu aplikasi masuk **mode tidur otomatis** — wakelock CPU/layar dilepas, pemeriksaan
jadwal berhenti, dan alarm kecil membangunkan penjadwal 10 menit sebelum 08.30. Di dalam jam aktif
layanan memantau jadwal **tiap 100 ms**:

| Waktu | Yang terjadi |
| --- | --- |
| jadwal − 5 menit | Layar **dibangunkan** (wakelock), kunci layar **ditutup**, lalu ORADO dibuka/dipanaskan agar tidak ada waktu terpakai saat jadwal tiba |
| tepat jam:menit:detik jadwal | Flow **Daftar turnamen** dijalankan (pemeriksaan tiap 100 ms) |
| jadwal + 0…2 detik | Masih dianggap tepat waktu, klik tetap dikirim |
| lewat 2 detik | Pendaftaran **dibatalkan**, tidak ada klik dikirim, riwayat mencatat “dilewati” |
| +15 detik setelah daftar | ORADO **ditutup**: tombol HOME lalu `killBackgroundProcesses` menghentikan proses latarnya |
| setelah ditutup | **Layar dikunci kembali** lewat `GLOBAL_ACTION_LOCK_SCREEN` (Android 9+) |

Jam yang Anda isi adalah jam **pendaftaran turnamen**. Batas 2 detik dipilih karena turnamen ORADO
biasanya penuh sekitar 15 detik setelah pendaftaran dibuka; nilainya bisa diubah lewat
`registerToleranceSeconds` di `config.json`, tetapi memperbesarnya hampir pasti membuat pendaftaran
gagal karena kuota sudah habis.

Tombol **Jalankan** pada jadwal menjalankan pendaftaran segera untuk uji coba. Hasil dan log langkah
muncul di kartu **Riwayat**.

### 6. (Opsional) Buka kunci PIN otomatis

Android tidak menyediakan API resmi untuk membuka kunci aman, jadi ini **eksperimental**. Aktifkan di
kartu **Setelan** → centang *Buka kunci PIN otomatis* → isi PIN kunci layar. Saat jadwal tiba, setelah
layar dinyalakan dan bantalan PIN muncul, aplikasi mengetuk tombol digit keypad bawaan sistem satu
per satu.

- **Berhasil** bila keypad keyguard terekspos ke aksesibilitas — umumnya ya di Android stok dan
  banyak OEM.
- **Gagal** bila produsen memblokir interaksi aksesibilitas dengan layar kunci, atau bila tombol
  konfirmasi memakai label yang tidak dikenali. Hasil percobaan terakhir tampil di kartu **Setelan**,
  dan tidak ada percobaan berulang otomatis supaya PIN tidak salah ketik sampai perangkat terkunci.
- PIN disimpan tanpa enkripsi tambahan di `config.json` (penyimpanan privat aplikasi). Bila itu tidak
  nyaman, pakai kunci **Geser** dan biarkan opsi ini nonaktif.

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

### Rilis bertanda tangan

Kunci rilis **tidak** disertakan di repo: `release.keystore`, `keystore.properties`, dan berkas
`*.jks`/`*.keystore` masuk `.gitignore`. Buat kuncinya sekali, lalu **simpan cadangannya** — tanpa
berkas itu Anda tidak bisa menerbitkan pembaruan yang bisa dipasang menimpa versi lama.

```bash
keytool -genkeypair -keystore release.keystore -alias orado-helper \
  -keyalg RSA -keysize 2048 -validity 10950
printf 'storeFile=release.keystore\nstorePassword=<sandi>\nkeyAlias=orado-helper\nkeyPassword=<sandi>\n' \
  > keystore.properties
./gradlew assembleRelease     # app/build/outputs/apk/release/app-release.apk
```

Bila `keystore.properties` tidak ada, `assembleRelease` tetap berjalan tetapi menghasilkan APK tanpa
tanda tangan. Verifikasi hasilnya:

```bash
$ANDROID_HOME/build-tools/34.0.0/apksigner verify --print-certs \
  app/build/outputs/apk/release/app-release.apk
```

APK rilis ditandatangani dengan kunci berbeda dari build debug, jadi memasangnya di ponsel yang
sudah punya versi debug akan ditolak (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Uninstall versi lama
dulu — jadwal dan akun di `config.json` ikut terhapus, jadi catat dulu isinya.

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
- **Sesi login harus tetap hidup.** Aplikasi tidak pernah mengisi username/password. Bila sesi ORADO
  keluar sendiri (logout, ganti perangkat, pembaruan aplikasi), halaman yang direkam tidak muncul dan
  pendaftaran gagal — login manual dulu sebelum jadwal.
- **Layar terkunci menahan ORADO.** Inilah sebab paling sering pendaftaran “tidak terjadi”: ketukan
  aksesibilitas hanya sampai ke jendela yang benar-benar di depan, sedangkan saat keyguard aktif
  ORADO berada di belakangnya. Sejak versi 1.6 aplikasi menyalakan layar dan meminta keyguard dibuka
  sendiri, tetapi **kunci aman (PIN, pola, sandi, sidik jari) tidak bisa dibuka oleh aplikasi mana
  pun** — itu memang pengaman Android. Untuk otomasi penuh pakai kunci **Geser/None**, atau matikan
  kunci sementara lewat **Smart Lock** (mis. *Trusted place* di rumah) selama jam turnamen. Bila
  perangkat tetap terkunci, kartu Riwayat mencatat peringatan “perangkat masih terkunci”.
- **PIN tidak dijamin bisa diketik.** Lihat bagian 6: ketukan pada keypad keyguard bergantung pada
  kebijakan OEM dan versi Android. Bila gagal, satu-satunya jalan adalah kunci Geser/None atau Smart
  Lock — tidak ada aplikasi biasa yang bisa melewati kunci aman Android.
- **Satu perangkat, satu akun per jadwal.** Eksekusi dijalankan bergantian. Dua akun pada detik yang
  sama tidak mungkin dua-duanya selesai dalam 2 detik, jadi beri jarak minimal satu menit antar akun.
- **Ketikan di aplikasi non-native** (Flutter/Unity/WebView) bisa ditolak `ACTION_SET_TEXT`; aplikasi
  otomatis mencoba jalur tempel papan klip.
- **Baterai & izin.** Di luar **08.30–21.30 WIB** penjadwal otomatis tidur: wakelock CPU/layar dilepas
  dan putaran 100 ms berhenti, jadi ponsel boleh masuk Doze seperti biasa. Alarm `setExactAndAllowWhileIdle`
  membangunkan aplikasi 10 menit sebelum jendela aktif (butuh izin alarm presisi di Android 12+; tanpa
  izin itu alarm tetap dikirim tetapi bisa tertunda beberapa menit). Sebagian ponsel (Xiaomi, Oppo, Vivo)
  tetap mematikan aplikasi latar belakang kecuali Anda mengecualikannya dari penghemat baterai.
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

- **2.8** — Prewarm dinaikkan dari 3 menit menjadi **5 menit**: layar dibangunkan dan ORADO dibuka
  300 detik sebelum jadwal, jadi aplikasi target benar-benar siap saat jam daftar tiba. Wakelock layar
  ikut diperpanjang ke 8 menit supaya layar tidak mati di tengah pendaftaran, dan koreksi jam selalu
  dimulai paling lambat 1 menit sebelum prewarm.
- **2.6** — Hemat baterai: aplikasi hanya aktif **08.30–21.30 WIB**. Di luar jendela itu penjadwal
  masuk **mode tidur otomatis** — wakelock CPU (yang dulu dipegang 24 jam sehingga ponsel tidak pernah
  benar-benar tidur), wakelock layar, dan putaran pemeriksaan 100 ms semuanya dilepas; notifikasi
  menampilkan kapan aplikasi bangun lagi. Alarm exact/allow-while-idle memasang kebangunan 10 menit
  sebelum 08.30 supaya keterlambatan Doze tidak memotong jadwal pagi, dan alarm dibatalkan lagi begitu
  jendela aktif dimulai. Pendaftaran manual lewat tombol **Jalankan** tetap bisa kapan saja.
- **2.5** — Pendaftaran sering gagal karena Android menampilkan "ponsel Anda sedang dilindungi dari
  sentuhan tidak sengaja": selama sensor di atas layar tertutup, semua ketukan dibuang sistem. Sensor
  kedekatan kini dipantau terus-menerus: aplikasi menunggu bagian atas ponsel bebas sebelum menyalakan
  layar, memeriksa ulang sebelum ketukan pertama, dan memeriksa sebelum setiap langkah ketuk. Bila sensor
  tetap tertutup, sebabnya dicatat di Riwayat. Sensor yang kotor/rusak tidak memblokir pendaftaran.
- **2.4** — Nama aplikasi diganti menjadi **Orado Metro** (label launcher, nama layanan aksesibilitas,
  judul notifikasi penjadwal, dan judul README). Package ID tetap `com.gigafc2026.oradohelper`, jadi
  pembaruan menimpa versi lama tanpa perlu uninstall dan tanpa kehilangan setelan, akun, maupun jadwal.
- **2.3** — Peringatan "jam perangkat tidak bisa dikoreksi (NTP dan HTTPS tidak terjangkau)" ternyata
  bukan soal jaringan: manifest v2.2 belum memuat izin **`android.permission.INTERNET`**, sehingga
  socket UDP (NTP) dan HTTPS ditolak sistem sebelum sempat keluar. Izinnya kini ditambahkan, dan pesan
  kegagalan menyebut alasan sebenarnya per sumber (mis. `NTP time.google.com: Permission denied`) supaya
  penyebab seperti ini tidak lagi tersamar sebagai "tidak terjangkau".
- **2.2** — Koreksi jam dan WIB. Sebagian ponsel keluaran 2020 menyimpang belasan detik karena
  sinkronisasi waktu Android tidak berjalan, sehingga seluruh ketukan ikut bergeser. Sekarang jam
  dikoreksi dari **NTP** (`time.google.com`, `pool.ntp.org`, `time.cloudflare.com`) dengan cadangan
  **header `Date` lewat HTTPS** bila UDP 123 diblokir operator — keduanya tanpa biaya. Setelah selisih
  diketahui, waktu berjalan di atas **jam monoton** (`elapsedRealtime`), jadi jam perangkat yang bergeser
  sendiri tidak lagi menggeser jadwal. Koreksi berjalan otomatis **5 menit sebelum jadwal** (bisa diubah
  10–3600 detik di Setelan, ada juga tombol "Sinkronkan jam sekarang"), selisihnya dicatat di Riwayat,
  dan **semua jadwal, log, serta riwayat memakai WIB (GMT+7)** — tidak lagi mengikuti zona waktu perangkat.
- **2.1** — Alur pendaftaran tidak lagi tampak "keluar sendiri" di tengah jalan. Penutupan ORADO
  dan kunci layar dulu dijalankan tanpa memandang hasil langkah, jadi begitu alur dihentikan (mis. satu
  jendela lain tampil di depan), Recent Apps langsung membuang ORADO padahal pendaftaran belum selesai.
  Sekarang keduanya hanya berjalan bila seluruh langkah selesai; bila dihentikan, ORADO dibiarkan
  terbuka, layar tidak dikunci, dan Riwayat menyarankan menyelesaikan manual sekali. Pemeriksaan
  "aplikasi lain di depan" juga tidak lagi membatalkan pada jendela yang hanya muncul sesaat: ia
  menunggu sampai 1,6 detik dan mencatat bila jendela ORADO kembali, plus tangkapan layar saat batal.
- **2.0** — Penutupan ORADO dan kunci layar diverifikasi, bukan diasumsikan. Di Galaxy S20+
  (One UI 5.1, Android 13) penutupan dilaporkan berhasil padahal kartu ORADO masih ada di Recent Apps
  dan layar tidak terkunci. Dua sebabnya: keberhasilan disimpulkan dari "ORADO tidak lagi di depan"
  (padahal layar hanya kembali ke HOME saat tombol tutup semua meleset), dan wakelock layar-terang dari
  buka PIN masih dipegang sehingga layar menyala lagi sesudah dikunci. Sekarang kartu ORADO diperiksa
  langsung di Recent Apps, kartunya digeser keluar bila masih ada, kegagalan dilaporkan apa adanya di
  riwayat, dan kunci layar diulang sambil menunggu `KeyguardManager` benar-benar melaporkan terkunci.
- **1.17** — Pembukaan ORADO diverifikasi, bukan diasumsikan. Dulu, bila jendela ORADO tidak pernah
  muncul (perangkat masih terkunci atau pembukaan latar ditahan sistem), aplikasi hanya memberi jeda
  pendek lalu tetap mengirim semua langkah terekam — karena langkahnya berbasis koordinat, ketukan
  mendarat di aplikasi lain yang kebetulan terbuka. Sekarang pembukaan diulang dari layanan
  aksesibilitas sampai paket ORADO benar-benar menjadi jendela aktif, skenario tidak pernah dijalankan
  bila ORADO tidak di depan, dan tiap langkah diperiksa lagi agar berhenti begitu layar berpindah
  aplikasi. Sensor kedekatan juga dibaca dan dicatat, karena "Perlindungan dari sentuhan tidak sengaja"
  membuat semua sentuhan dibuang sistem tanpa pesan apa pun.
- **1.16** — Perbaikan regresi **PIN salah ketik** yang muncul sejak 1.14: gestur pembangun sentuhan
  (`primeTouch`) dikirim di tengah layar, tepat di atas baris tombol angka keypad, sehingga satu atau dua
  digit palsu ikut masuk sebelum PIN diketik. Gestur itu kini hanya dikirim bila bantalan PIN belum tampil
  dan hanya pada strip status bar (gerakan horizontal tanpa aksi). Pemeriksaan "bantalan sudah diam"
  dipindah ke luar loop dan penghapusan digit hanya mengeklik node kecil bergaya tombol hapus, sehingga
  tidak menyentuh tombol angka lain.
- **1.15** — Pengetikan PIN diperlambat dan dirapikan agar tidak salah masuk: sisa digit dibersihkan lebih
  dulu, tiap ketukan diberi jeda **400 ms**, tombol tidak lagi diketuk ulang buta (penyebab digit ganda),
  dan PIN baru diketik setelah tata letak bantalan berhenti bergeser. Tangkapan layar kini bisa **dihapus**:
  tekan lama satu foto untuk menghapusnya, tombol "Hapus semua" pada dialog foto untuk satu eksekusi,
  atau "Hapus semua foto" di kartu Riwayat untuk membersihkan seluruh sesi sekaligus — ukuran foto
  ditampilkan supaya jelas ruang yang dibebaskan.
- **1.14** — Buka kunci PIN dibuat tahan terhadap **panel media di layar kunci** (Spotify yang diputar di
  latar belakang): bantalan PIN dibuka dengan geseran dari bawah layar, panel media ditutup lebih dulu bila
  perlu, percobaan dinaikkan menjadi 5 dan diulang dari Runner saat jadwal tiba, digit diberi jeda 200 ms,
  dan penekanan tombol berulang dihentikan begitu keyguard menampilkan pesan "PIN salah" agar perangkat
  tidak terkunci sementara. Geseran pembangun sentuhan dipindah dari pojok kiri bawah (zona gestur
  "kembali") ke tengah layar. Ditambahkan **tangkapan layar otomatis** (Android 11+, butuh
  `canTakeScreenshot`) pada tiap tahap: sebelum layar dibangunkan, setelah ORADO terbuka, saat kunci gagal
  dibuka, tiap langkah pendaftaran, dan hasil 15 detik setelah daftar — bisa dibuka dari tombol "Foto" di
  kartu Riwayat. Jika layar tetap terkunci, status eksekusi kini dilaporkan **gagal**, bukan "berhasil".
- **1.13** — Toleransi keterlambatan dinaikkan dari **2 detik menjadi 1 menit** (bawaan baru, dan
  nilai lama di `config.json` otomatis dimigrasi ke 60 detik). Penyebab klik tidak tepat jadwal juga
  diperbaiki: penjadwal kini menahan **wakelock CPU** selama berjalan sehingga thread pemeriksa jadwal
  tidak ikut tidur saat layar mati/Doze — sebelumnya prewarm 1 menit sebelum jadwal bisa terlewat sama
  sekali, dan Runner lalu jatuh ke jalur "belum dipanaskan" yang menunggu 2 detik tetap plus buka
  kunci, sehingga klik selalu >2 detik. Jeda tetap itu diganti dengan menunggu jendela ORADO benar-benar
  di depan. Tidak ada koneksi internet yang dipakai penjadwal; hanya ORADO sendiri yang butuh jaringan.
- **1.12** — ORADO kini benar-benar **ditutup**, bukan hanya di-minimize. Cara lama (HOME +
  `killBackgroundProcesses`) meninggalkan kartu ORADO di daftar aplikasi terakhir dan sebagian OEM
  mengembalikannya dari cache, jadi hasilnya terlihat seperti “hanya di-back”. Sekarang setelah jeda 15
  detik, aplikasi membuka **Recent Apps** (`GLOBAL_ACTION_RECENTS`) dan menekan tombol **"Hapus semua"**
  (label dicari dalam beberapa bahasa/OEM: Hapus semua, Tutup semua, Clear all, Close all, termasuk
  lewat `viewId` `clear_all`), lalu menghentikan sisa proses yang masih di-cache. Bila Recent Apps atau
  tombolnya tidak ada, jalur HOME + `killBackgroundProcesses` tetap dipakai dan alasannya dicatat di
  Riwayat. Catatan: "Hapus semua" menutup **semua** kartu di Recent Apps, bukan hanya ORADO.
- **1.11** — Memperbaiki **buka PIN yang gagal sejak 1.9**. Sejak 1.9 aplikasi mengunci layar
  sendiri setelah pendaftaran; akibatnya saat jadwal berikutnya tiba perangkat sedang **tidur**, dan
  gestur yang dikirim ke display yang belum menyala dibuang sistem tanpa error. Kini `WakeActivity`
  menunggu `PowerManager.isInteractive` sebelum menyentuh apa pun, permintaan buka keyguard diulang
  setelah layar hidup (permintaan pertama saat display masih tidur biasanya dibatalkan), dan
  `AutoService` mengambil wakelock layar sendiri bila display masih mati. Target juga tidak lagi
  dibuka dari callback `requestDismissKeyguard` yang gagal, karena itu menutup WakeActivity sebelum
  PIN selesai diketik. Node milik aplikasi ini (panel rekam) kini tidak ikut dicari saat mencari
  tombol keypad, dan pesan gagal menyebut layanan aksesibilitas yang mati setelah pembaruan.
- **1.10** — Panel rekam kini **bisa digeser**. Seret judul panel (atau ikon `≡`) untuk memindahkannya
  karena panel mengambang sering menutupi bidang yang akan diklik di ORADO. Posisi dihitung dari
  selisih gerakan jari sehingga panel tidak meloncat, dibatasi agar tetap di dalam layar, dan bertahan
  selama perekaman. Tombol panel tidak terpengaruh karena anak view menelan sentuhannya lebih dulu.
- **1.9** — Alur dirapikan sampai selesai: setelah pendaftaran, aplikasi menunggu **15 detik** agar
  pendaftaran terekam server, lalu **menutup ORADO** (HOME + `killBackgroundProcesses`, izin
  `KILL_BACKGROUND_PROCESSES`) dan **mengunci layar kembali** (`GLOBAL_ACTION_LOCK_SCREEN`, Android 9+;
  di Android 8 layar dibiarkan mati sesuai timeout). Kedua langkah dicatat di kartu Riwayat, dan tidak
  dijalankan bila pendaftaran dilewati karena terlambat.
- **1.8** — Memperbaiki buka PIN yang gagal walau layar sudah menyala: jendela transparan
  `WakeActivity` ternyata menutupi layar kunci dan **menyerap semua ketukan**, sehingga keypad PIN
  tidak pernah menerima sentuhan. Jendela itu kini `FLAG_NOT_TOUCHABLE` sehingga gestur aksesibilitas
  tembus ke keyguard. Urutan diperbaiki menjadi: bangunkan layar → tunggu `isInteractive` → buang satu
  gestur kecil (sentuhan pertama sesudah bangun sering tertelan) → **geser ke atas** bila keypad belum
  tampil → ketik PIN, dengan **3 percobaan**. Setiap tombol dicoba lewat `ACTION_CLICK` lebih dulu,
  baru diketuk. Alasan kegagalan kini tertulis di Setelan (mis. “keypad PIN tidak tampil setelah
  geseran”, “sentuhan ditolak”).
- **1.7** — Menambahkan opsi eksperimental **buka kunci PIN otomatis**: keypad PIN keyguard ditekan
  lewat aksesibilitas (digit dicari di pohon aksesibilitas seluruh jendela, node SystemUI
  diprioritaskan; bila tombol tidak klikabel, ketukan dikirim ke tengah kotaknya) sebelum ORADO
  dibuka. Hasil percobaan terakhir tampil di kartu Setelan, dan tidak ada percobaan berulang otomatis.
  PIN disimpan di `config.json` aplikasi.
- **1.6** — Pendaftaran kini tetap berjalan saat **layar mati atau terkunci**. Penjadwal mengambil
  wakelock layar (`SCREEN_BRIGHT_WAKE_LOCK` + `ACQUIRE_CAUSES_WAKEUP`) lalu membuka `WakeActivity`,
  activity transparan yang menyatakan `showWhenLocked`/`turnScreenOn`, meminta keyguard ditutup, dan
  baru setelah itu membuka ORADO. Kegagalan karena perangkat masih terkunci kini tercatat jelas di
  Riwayat, bukan gagal tanpa pesan. Kunci aman (PIN/pola/sidik jari) tetap tidak bisa dilewati.
- **1.5** — Menambahkan **logo/ikon peluncur** adaptif (kartu domino putih dengan lima pip di atas
  latar gelap dan lingkaran ketuk biru) dalam bentuk vektor, sehingga tetap tajam di semua kepadatan
  layar tanpa satu pun berkas PNG. Build rilis kini **ditandatangani** memakai `release.keystore`
  yang dibaca dari `keystore.properties`; keduanya tidak di-commit.
- **1.4** — Waktu pendaftaran kini berpresisi **detik** (HH:mm:ss) dan bisa diisi saat membuat jadwal.
  ORADO dibuka **1 menit** sebelum jadwal (sebelumnya 20 detik), pemeriksaan jadwal dirapatkan ke
  **100 ms**, dan toleransi keterlambatan dipersempit menjadi **2 detik** karena turnamen penuh
  sekitar 15 detik setelah pendaftaran dibuka.
- **1.3** — Alur diubah: **login tidak lagi dijalankan** karena sesi ORADO tetap tersimpan. Yang
  dijadwalkan hanya klik **Daftar turnamen**, dikirim tepat pada jam jadwal dengan toleransi maksimal
  5 detik; lewat dari itu pendaftaran dibatalkan dan dicatat “dilewati”. Pemeriksaan jadwal diperketat
  dari 20 detik menjadi 200 ms, dan ORADO dibuka 20 detik sebelum jadwal. Konfigurasi lama
  (`flow_login`, `catchUpMinutes`) diabaikan otomatis.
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
  RecorderOverlay.kt    panel mengambang (bisa digeser) untuk merekam langkah
  Runner.kt             menjalankan flow daftar turnamen + mencatat log
  WakeActivity.kt       membangunkan layar + membuka keyguard sebelum ORADO dibuka
  SchedulerService.kt   penjadwal 100 ms: prewarm 1 mnt, klik tepat jadwal, batas 2 dtk
  BootReceiver.kt       menyalakan penjadwal setelah ponsel dinyalakan
  Config.kt             model data + penyimpanan JSON di penyimpanan privat
```
