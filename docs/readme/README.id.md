<div align="center">

<img src="../images/mingji-icon.png" alt="Ikon Mingji" width="80" />

# Mingji 明迹

Lihat apa yang dilakukan aplikasi di latar depan dan latar belakang, lalu putuskan untuk mempertahankan, membatasi, menonaktifkan, atau mencopotnya.
<br>Untuk pengguna Android yang bersedia menyelesaikan pengaturan debug nirkabel sekali: tidak memerlukan akses root atau komputer, catatan tetap tersimpan di ponsel.

**[Unduh APK](https://github.com/libai4hao/Mingji/releases/latest)**

<sub>Android 11 atau lebih baru · ARM64 · APK sekitar 6 MB · <a href="../../LICENSE">Apache 2.0</a></sub>

[简体中文](../../README.md) · [English](README.en.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [Español](README.es.md) · [Deutsch](README.de.md) · [Français](README.fr.md) · [हिन्दी](README.hi.md) · **Bahasa Indonesia** · [Português (Brasil)](README.pt-BR.md) · [Русский](README.ru.md)

<sub>Tautan bahasa di atas adalah terjemahan README; antarmuka aplikasi hanya tersedia dalam bahasa Mandarin dan Inggris.</sub>

</div>

> **Repositori ini adalah build pribadi.** Ini adalah fork pribadi dari [ybblab/Jiumi](https://github.com/ybblab/Jiumi), yang berganti nama menjadi Mingji, dengan nama paket sendiri `com.libai4hao.mingji` dan sertifikat tanda tangan yang dibuat sendiri. Nama paket maupun kunci tanda tangannya berbeda dari Jiumi asli maupun build sebelumnya, sehingga tidak ada yang dapat dipasang menimpa atau diperbarui satu sama lain. Tautan “Unduh APK” di atas mengarah ke [rilis repositori ini](https://github.com/libai4hao/Mingji/releases/latest). Sebelum beralih dari build sebelumnya, ekspor catatan Anda di aplikasi: mencopot pemasangan menghapus data pemantauan lokal dan cadangan berkas pemasangan aplikasi yang dihapus dari Mingji (pulihkan dulu yang masih ingin disimpan di Apps › Uninstalled), sedangkan berkas yang diekspor tetap di tempat Anda menyimpannya.

> Halaman ini terjemahan dari versi Inggris.

> Catatan perubahan terbaru: “Hapus instalasi untuk semua pengguna” hanya muncul dalam mode ahli; pembacaan daftar aplikasi yang berulang dilipat secara default di “Perlu perhatian”; ekspor data sebelum berpindah build.

## Sekilas tentang aplikasi

<p align="center">
  <a href="../images/monitor.en.png"><img src="../images/monitor.en.png" width="196" alt="Aktivitas 30 hari dengan peta panas" /></a>&nbsp;
  <a href="../images/monitor-week.en.png"><img src="../images/monitor-week.en.png" width="196" alt="Tren 7 hari dengan peta panas" /></a>&nbsp;
  <a href="../images/by-app.en.png"><img src="../images/by-app.en.png" width="196" alt="Peringkat aplikasi menurut akses dan aktivitas latar belakang" /></a>&nbsp;
  <a href="../images/app-detail.en.png"><img src="../images/app-detail.en.png" width="196" alt="Kurva aktivitas aplikasi selama 30 hari" /></a>
</p>

<p align="center">
  <a href="../images/timeline.en.png"><img src="../images/timeline.en.png" width="196" alt="Linimasa aktivitas aplikasi" /></a>&nbsp;
  <a href="../images/by-type.en.png"><img src="../images/by-type.en.png" width="196" alt="Aktivitas menurut jenis" /></a>&nbsp;
  <a href="../images/apps.en.png"><img src="../images/apps.en.png" width="196" alt="Aplikasi menurut sumber" /></a>&nbsp;
  <a href="../images/connection.en.png"><img src="../images/connection.en.png" width="196" alt="Empat cara memulai: proses debug nirkabel, proses debug jaringan, Shizuku, dan root" /></a>
</p>

<p align="center"><sub>Layar ini memakai data contoh. Aplikasi dan alamatnya fiktif. Ketuk gambar untuk memperbesar.</sub></p>

## Fitur

### Memahami aktivitas

| Fitur | Yang dapat Anda lakukan |
| --- | --- |
| Ringkasan aktivitas | Lihat total, tren, rata-rata, puncak, dan jumlah akses latar belakang untuk **sesi, hari ini, 7 hari, atau 30 hari**. Ketuk atau geser kurva untuk membaca rentang waktu. Rentang tanpa pemantauan maupun catatan ditandai **No records**. |
| Perlu perhatian | Gunakan **peta panas** untuk melihat hari dan jam yang menonjol, lalu telaah pengiriman data di latar belakang, aktivitas sensitif di latar belakang, pembacaan berulang dalam waktu singkat, dan percobaan berulang setelah ditolak. Pembacaan berulang daftar aplikasi dan data penggunaan dilipat terpisah: tidak memberi notifikasi dan tidak mewarnai peta panas. |
| Peringkat aplikasi | Temukan aplikasi paling aktif menurut semua akses atau akses latar belakang dan bandingkan data yang diakses. Pekerjaan rutin sistem dilipat di bagian tersendiri. |
| Detail aplikasi | Ikuti satu aplikasi dengan kurva yang sama. Ketuk jenis data untuk menampilkan hanya jenis itu pada kurva dan linimasa. Profil aplikasi menampilkan apa yang dilaporkan ponsel tentang aplikasi itu. |
| Catatan aktivitas | Lihat **56 jenis akses dalam 12 kelompok**, termasuk lokasi, papan klip, dan pengenal perangkat. Lihat catatan berdasarkan waktu, aplikasi, atau jenis, serta saring aktivitas latar belakang. |
| Aktivitas jaringan | Lihat alamat koneksi dan pengukuran lalu lintas yang tersedia untuk tiap aplikasi. Jika pencatatan domain diaktifkan, setiap koneksi juga menampilkan domain yang terkait. |
| Riwayat sistem | Buka detail aplikasi untuk melihat catatan dan jumlah akses izin yang disimpan Android, termasuk sebagian aktivitas sebelum pemantauan dimulai. |
| Profil aplikasi | Buka detail aplikasi untuk melihat apa yang dilaporkan ponsel tentang aplikasi itu: versi dan tingkat SDK, ukuran APK dan pemisahannya, HTTP tanpa enkripsi dan dapat di-debug, ID pengguna bersama, sidik sertifikat penanda tangan (ketuk untuk menyalin), aplikasi yang berbagi UID atau penanda tangannya, pustaka native menurut arsitektur, dan komponen yang dideklarasikan dari keempat jenis. Hanya yang dilaporkan ponsel; daftar panjang menampilkan 20 entri pertama. |
| Batas latar belakang | Di detail aplikasi, lihat apakah aplikasi sedang berjalan dan hentikan paksa bila perlu; masukkan ke kelompok siaga “Restricted” milik sistem atau batalkan; batalkan atau pulihkan pengecualian baterainya. Setiap perubahan meminta konfirmasi lalu membaca status kembali dari sistem; di sini hanya batas yang dipasang Mingji sendiri yang dapat dibatalkan. |
| Urutan aplikasi | Di Settings › App management › App order, urutkan menurut nama, atau menurut waktu pemasangan, penonaktifan, atau pencopotan di dalam setiap kelompok, terbaru atau terlama lebih dulu. Aplikasi yang waktunya tidak diketahui ada di urutan terakhir. |
| Ekspor satu aplikasi | Dari detail aplikasi, ekspor catatan aplikasi itu: arsip yang sama seperti di Settings › Logs › Export logs, ditambah `summary.md` (total dalam rentang waktu dalam satu tabel, dengan tabel per jenis data dan tabel alasan proses dijalankan) dan `app/profile.json` (apa yang dilaporkan ponsel tentang aplikasi). |

### Pemantauan dan catatan

| Fitur | Yang dapat Anda lakukan |
| --- | --- |
| Daftar izin pemantauan | Pilih aplikasi yang tidak dipantau di **Settings › Monitoring › Monitoring allowlist**. Mingji tidak membuat catatan baru dan menyembunyikan catatan yang ada. Catatan tampil lagi setelah aplikasi dikeluarkan dari daftar. Aktivitas selama dikecualikan tidak dilengkapi kembali. |
| Notifikasi | Selama pemantauan, notifikasi menampilkan durasi dan tombol berhenti. Notifikasi ini dapat dimatikan di **Settings › Notifications**. Saat berhenti, Mingji menunggu monitor selesai; jika tidak terkonfirmasi dalam 30 detik, kartu menjelaskan alasannya dan menawarkan **End anyway**. Dengan **Show summary**, notifikasi menampilkan **jumlah akses sesi dan akses latar belakang**, tanpa nama aplikasi. Dengan **Attention alerts**, Anda diberi tahu tentang aktivitas baru yang perlu diperhatikan, sekali per aplikasi dan jenis peringatan dalam satu sesi. Saat pencatatan domain aktif, notifikasi pencatatan domain juga tetap tampil, menunjukkan status saat ini (mencatat atau dijeda), dan pencatatan bisa dihentikan dari sana; sakelar di sini tidak memengaruhinya. |
| Ekspor catatan | Di **Settings › Logs › Export logs**, simpan catatan dari rentang waktu yang dipilih sebagai arsip ZIP: catatan satu per satu, tiap sesi pemantauan, tabel mentah, dan `summary.md` berisi total beserta alasan proses dijalankan. |

## Mengelola aplikasi

Aplikasi dikelompokkan menurut sumber pemasangan. Buka detail aplikasi untuk meninjau aktivitasnya dan memutuskan apakah perlu melakukan perubahan. Anda yang memulai tindakan pengelolaan. Setelah setiap perubahan, Mingji membaca kembali status dari Android untuk memastikan perubahan diterapkan. Jika Android menolak, Mingji menampilkan alasannya.

<p align="center">
  <a href="../images/app-disable.en.png"><img src="../images/app-disable.en.png" width="250" alt="Demo situs web yang memperlihatkan konfirmasi penonaktifan aplikasi" /></a>&nbsp;
  <a href="../images/app-delete.en.png"><img src="../images/app-delete.en.png" width="250" alt="Demo situs web yang memperlihatkan konfirmasi pencopotan aplikasi dan pemberitahuan pencadangan" /></a>&nbsp;
  <a href="../images/app-restore.en.png"><img src="../images/app-restore.en.png" width="250" alt="Demo situs web yang memperlihatkan opsi untuk memulihkan aplikasi yang dicopot atau membuang cadangannya" /></a>
</p>

| Tindakan | Hasil |
| --- | --- |
| Izin | Aktifkan atau nonaktifkan izin satu per satu di **Permissions** pada detail aplikasi. Sakelar **Manageable permissions** menonaktifkan semua izin sekaligus. Saat sakelar dinyalakan kembali, hanya izin yang telah dinonaktifkan oleh Mingji yang dipulihkan. Izin yang dikunci sistem ditampilkan sebagai hanya baca. Izin yang diberikan sistem bersama izin lain (memberi lokasi presisi juga memberi lokasi perkiraan) ditandai “Granted through its group”; sakelar di baris itu hanya mengubah pemberian eksplisit. Sakelar di bawah pada System switches menonaktifkan atau mengaktifkan lagi operasi aplikasi satu per satu; sebagian sistem tidak mengizinkan shell mengubah operasi ini, dan sakelar akan memberi tahu bahwa operasi tidak bisa dinonaktifkan. |
| Ringkasan izin | Di Settings › App management › Permission overview, lihat per kelompok izin izin apa yang dideklarasikan aplikasi di ponsel ini dan berapa yang sudah diberikan. Halaman ini hanya baca; buka aplikasi untuk mengubah izin di halamannya sendiri. |
| Akses khusus | Di Settings › App management › Special access tercantum, untuk menampilkan di atas aplikasi lain, mengubah setelan sistem, akses semua file, dan akses penggunaan, aplikasi yang diatur secara eksplisit: yang diizinkan satu per satu, yang ditolak atau diabaikan hanya dihitung. Halaman ini hanya-baca — semuanya diubah di setelan sistem sendiri — dan yang tidak dilaporkan ponsel disebut terpisah. |
| Perubahan di sini | Di Settings › App management › Changes made here tercantum perubahan yang dibuat Mingji dan masih dilaporkan sistem sebagai berlaku, satu baris per perubahan: izin yang dimatikan, akses khusus yang dimatikan, bucket standby Restricted, dan pengecualian baterai yang dicabut; Restore mengembalikan salah satunya. Aturan jaringan dikembalikan di Network access. |
| Akses jaringan | Pada perangkat yang didukung, blokir atau pulihkan akses jaringan satu aplikasi dengan firewall bawaan Android tanpa menggunakan slot VPN. Sakelar dikunci dan alasannya ditampilkan jika aplikasi berbagi UID dengan aplikasi lain, aturan dibuat oleh alat lain, atau Mingji tidak dapat memastikan bahwa hanya aplikasi tersebut yang terdampak. |
| Nonaktifkan atau aktifkan aplikasi | Aplikasi dinonaktifkan hanya untuk pengguna saat ini. Aplikasi dan datanya tetap disimpan. Aktifkan kembali melalui **Apps › Disabled**. Aplikasi yang dinonaktifkan ditandai ikon kepingan salju. |
| Aktif kembali | Jika Mingji menemukan aplikasi yang dinonaktifkannya sudah aktif kembali, status **Re-enabled** muncul di daftar dan detail aplikasi. Linimasa mencatat waktu terdeteksinya perubahan. Aktifkan **Settings › App management › Disable again when re-enabled** agar Mingji menonaktifkannya lagi. |
| Copot aplikasi yang Anda pasang | Masukkan nama paket lengkap untuk konfirmasi. Mingji mencadangkan APK utama beserta APK terpisahnya jika ada, lalu mencopot aplikasi. Anda dapat mencoba memasang ulang aplikasi dari **Apps › Uninstalled**. Setiap cadangan mencatat nama paket, versi, sertifikat penandatanganan, dan SHA-256 setiap APK; pemulihan memeriksa semuanya, dan cadangan dari Mingji versi lama atau yang sudah berubah tidak akan dipasang. **Mencopot aplikasi menghapus datanya. Cadangan hanya berisi berkas pemasangan.** |
| Copot aplikasi bawaan | Aktifkan **Allow uninstalling preinstalled apps** di **Settings › App management** untuk mencopot aplikasi bawaan yang didukung hanya bagi pengguna saat ini; salinan pabrik dan data tetap ada dan dapat dipulihkan dari Apps › Uninstalled. Hanya setelah **Expert mode** aktif, “Copot untuk semua pengguna…” muncul di bagian bawah: paket bersama dihapus, data semua pengguna dan profil kerja ikut terhapus, dan ini tidak dapat dibatalkan di ponsel (cadangan hanya mencakup pengguna saat ini). Konfirmasi menampilkan cakupan dan meminta nama paket. |

Di **Settings › App management**, **Runs as** menunjukkan identitas pengguna yang menjalankan tindakan. Dengan akses root atau Shizuku yang dijalankan sebagai root, tindakan menonaktifkan dan mengaktifkan aplikasi serta mencopot dan memulihkan aplikasi bawaan dijalankan sebagai root. Dengan begitu, Mingji bisa mengubah aplikasi sistem yang tidak dapat diubah oleh pengguna shell. Dengan proses debug nirkabel atau jaringan, tindakan tersebut dijalankan sebagai pengguna shell. Jika ponsel memblokir perubahan pada aplikasi sistem tertentu, Mingji menampilkan alasannya. Shell mencopot dan memulihkan aplikasi yang Anda pasang. Mencopot hanya memengaruhi pengguna saat ini. Salinan di profil kerja atau ruang kedua tetap terpasang.

Komponen inti sistem dilindungi secara bawaan. Mengubah komponen yang dibutuhkan ponsel dapat memengaruhi fungsi sistem. Mingji menampilkan peringatan sebelum melakukan perubahan tersebut.

## Bagaimana Mingji melihat aktivitas latar belakang tanpa root?

Saat aplikasi berjalan, Android menyediakan catatan akses izin, tabel koneksi, rekaman penelusuran sistem, dan log peristiwa. Monitor Mingji membaca sinyal sistem yang tersedia sebagai **pengguna shell**. Aplikasi mengelompokkannya berdasarkan aturan dan menyimpan catatan di basis data pada ponsel. Pemantauan tidak menyuntikkan kode ke aplikasi lain. Anda perlu memulai sendiri tindakan seperti menonaktifkan atau mencopot aplikasi, menonaktifkan izin, atau memblokir akses jaringan melalui pengelolaan aplikasi.

<p align="center"><img src="../images/how-it-works.en.png" alt="Aplikasi menghasilkan sinyal sistem Android. Monitor Mingji membacanya sebagai pengguna shell. Aplikasi Mingji mengelompokkan dan menyimpan catatan di ponsel. Pencatatan domain opsional menerima kueri DNS melalui VPN lokal." width="900" /></p>

| Sumber sinyal | Yang dapat dilihat Mingji |
| --- | --- |
| Catatan akses izin (AppOps) | Aplikasi yang menggunakan izin dan waktu penggunaannya, beserta riwayat yang disimpan Android. |
| Tabel koneksi | Alamat yang dihubungi oleh aplikasi. Secara bawaan, sampel diambil setiap lima detik. |
| Penelusuran sistem (Perfetto) | Panggilan layanan sistem yang dapat dikenali dan lalu lintas per koneksi jika didukung sistem. |
| Log peristiwa | Waktu suatu proses dimulai dan alasan yang dicatat Android. |

### Empat cara terhubung

| Metode | Cocok untuk | Penyiapan pertama | Setelah ponsel dimulai ulang |
| --- | --- | --- | --- |
| **Proses debug nirkabel** (disarankan) | Sebagian besar ponsel, tanpa root atau komputer | Sambungkan Wi-Fi dan masukkan kode sekali di ponsel | Penyambungan tersimpan. Wi-Fi dan proses debug nirkabel harus aktif |
| **Proses debug jaringan** | Ponsel dengan port ADB yang sudah terbuka | Cari atau masukkan port dan izinkan di Android jika diminta. Tanpa kode | Ponsel harus membuka port lagi |
| **Shizuku** | Pengguna Shizuku | Jalankan Shizuku dan izinkan Mingji | Shizuku harus berjalan |
| **Root** | Ponsel yang sudah di-root | Izinkan Mingji di pengelola root | Berfungsi selama izin berlaku |

Keempatnya menjalankan monitor sebagai pengguna shell. Hanya root, atau Shizuku yang dijalankan sebagai root, yang menjalankan tindakan pengelolaan di atas sebagai root.

> **Keamanan proses debug jaringan:** Mingji hanya terhubung ke alamat ponsel itu sendiri dan tidak membuka port untuk Anda. Port yang dibuka dengan `adb tcpip` atau cara serupa biasanya dapat diakses perangkat lain di jaringan yang sama. Gunakan hanya di jaringan tepercaya, jangan izinkan permintaan debug yang tidak dikenal, dan tutup port saat tidak diperlukan.

**Pencatatan domain opsional** menggunakan VPN lokal untuk menerima kueri DNS dan hanya meneruskannya tanpa perubahan ke server DNS jaringan yang sedang digunakan saat Android mengizinkan DNS tanpa enkripsi. Lalu lintas lainnya langsung menuju tujuan. Pencatatan domain memakai slot VPN sistem. Jika Android melaporkan DNS Pribadi sedang mengenkripsi kueri (termasuk saat mode Otomatis telah aktif) atau penyedia sedang diatur (mode Ketat), Mingji melepas VPN DNS-nya dan membiarkan resolver sistem Android menangani kueri, bukan menurunkannya ke DNS teks biasa; pencatatan dilanjutkan otomatis setelah jaringan tidak lagi mewajibkan enkripsi. DNS terenkripsi di dalam aplikasi (seperti DoH) tetap di luar jangkauan pencatatan. Selama aktif, notifikasi menampilkan status saat ini dan tombol berhenti. Pencatatan disiapkan lagi setelah ponsel dimulai ulang atau Mingji diperbarui, bila sistem mengizinkan Mingji berjalan saat boot (di sebagian sistem, misalnya ColorOS, izinnya ada di ‘mulai otomatis’); tidak jika izin VPN dicabut atau aplikasi lain memakai slot VPN.

## Mengunduh dan mulai memantau

1. Pada ponsel ARM64 dengan Android 11 atau lebih baru, unduh dan pasang APK dari [GitHub Releases](https://github.com/libai4hao/Mingji/releases/latest).
2. Saat pertama membuka Mingji, pilih metode untuk memulai. Jika menggunakan proses debug nirkabel, yaitu metode yang disarankan, sambungkan ke Wi-Fi dan ikuti panduan untuk mengizinkan notifikasi dan mengaktifkan opsi developer. Masukkan kode penyambungan enam digit yang ditampilkan sistem ke notifikasi Mingji. Jika notifikasi tidak dapat digunakan, ketuk “Can’t type in the notification?” di langkah 3 lalu masukkan kode lewat layar terpisah, jendela kecil, atau kartu Setelan Cepat. Jika port ADB sudah terbuka, Anda juga dapat memilih proses debug jaringan.
3. Ketuk **Start monitoring** pada halaman **Monitor**. Selama pemantauan berlangsung, notifikasi tetap muncul. Anda dapat menghentikan pemantauan dari notifikasi atau dari aplikasi.

<p align="center">
  <a href="../images/pairing-split.en.png"><img src="../images/pairing-split.en.png" width="196" alt="Cara lain menyambungkan: layar terpisah atau jendela kecil" /></a>&nbsp;
  <a href="../images/pairing-tile.en.png"><img src="../images/pairing-tile.en.png" width="196" alt="Cara lain menyambungkan: kartu Setelan Cepat" /></a>
</p>

Setelah ponsel dimulai ulang, Mingji diperbarui, atau layanan debug terputus, Mingji mencoba melanjutkan sesi yang sama saat koneksi yang dipilih tersedia, dan mencoba lagi saat Anda kembali ke aplikasi. Jika kartu menampilkan **Monitoring interrupted**, pulihkan koneksi lalu ketuk **Resume**. Waktu saat pemantauan terputus tidak dihitung sebagai durasi pemantauan.

Jika monitor berhenti saat memakai proses debug jaringan, Mingji mencoba port terakhir atau mencari kembali port lokal untuk melanjutkan sesi. Kartu memberi tahu jika port tidak ditemukan atau izin diperlukan.

Saat memakai proses debug nirkabel, aktifkan juga proses debug USB: tanpa itu, Android dapat mematikan layanan debug ketika Wi-Fi terputus dan mengakhiri pemantauan. **Settings › Connection › Backup connection** nonaktif secara bawaan dan hanya untuk ponsel yang sistemnya sudah menyediakan port ADB terbatas pada perangkat itu sendiri. Mingji memverifikasi dan memakai kembali port itu tanpa membuka port baru.

**Jika mengalami masalah:** bila pemasangan atau koneksi proses debug nirkabel gagal, ketuk “Copy pairing diagnostics” di halaman pemasangan; ZIP log yang diekspor juga menyertakan `diagnostics/pairing.log` dan `diagnostics/monitor.txt` (tanpa catatan pemantauan). Jika sistem menolak tindakan pengelolaan, halaman menampilkan alasan dari sistem, dan permintaan serta keluaran lengkapnya ada di Settings › App management › Management log dan `raw/user_actions.csv` dalam ekspor. Sertakan diagnostik ini saat melaporkan masalah dan hapus dulu yang tidak ingin Anda bagikan.

## Privasi dan batasan

- **Catatan tetap tersimpan di ponsel.** Mingji tidak menggunakan akun dan tidak mengunggah catatan pemantauan. Aplikasi dapat memeriksa pembaruan di GitHub. Jika Anda memilih untuk memperbarui, Mingji mengunduh APK dan memverifikasi ukuran, hash SHA-256, serta tanda tangannya. Pemeriksaan pembaruan dapat dinonaktifkan.
- **Catatan menunjukkan aktivitas dan koneksi.** Mingji dapat menunjukkan bahwa izin digunakan atau akses ditolak. Mingji tidak dapat melihat pesan, kata sandi, atau isi lalu lintas jaringan.
- **Cakupan bergantung pada sistem.** Koneksi singkat dapat berakhir di antara pengambilan sampel. Tindakan seperti membaca berkas secara langsung mungkin tidak menghasilkan sinyal yang dapat digunakan. Pengukuran lalu lintas per koneksi memerlukan Android 14 atau lebih baru dan dukungan sistem. Untuk mengurangi peringatan keliru, Mingji mengabaikan sebagian aktivitas yang tidak dapat dikonfirmasi.
- **Ringkasan dan peringkat menghitung secara berbeda.** Ringkasan dilengkapi hitungan per rentang waktu yang disimpan Android sehingga dapat mencakup waktu sebelum pemantauan. Peringkat hanya menghitung catatan Mingji satu per satu. Jika sesi melebihi 30 hari, ringkasan **Session** dan ringkasan notifikasi hanya menghitung 30 hari terakhir yang masih disimpan, rentang yang sama dengan **30 days**.
- **Catatan disimpan selama 30 hari.** Data pemantauan yang lebih lama dihapus seiring berjalannya periode bergulir; tindakan Anda pada aplikasi tetap disimpan. Ekspor, ringkasan, dan peringkat mencakup periode ini.
- **Pemantauan menggunakan lebih banyak daya baterai.** Besarnya bergantung pada aktivitas aplikasi. Hentikan pemantauan dari notifikasi jika sudah tidak diperlukan.

## Membangun dari kode sumber

Diperlukan JDK 17 dan Android SDK.

```sh
cd code
./gradlew :app:assembleDebug
```

Kategori pemantauan, aturan peringatan, dan aplikasi yang dilindungi dikonfigurasi di [direktori aturan](../../code/app/src/main/assets/rules/). Lihat [CONTRIBUTING.md](../../CONTRIBUTING.md) untuk struktur kode dan cara berkontribusi.

## Kontribusi dan lisensi

Kami menyambut laporan masalah dan pull request. Laporkan masalah keamanan secara privat sesuai petunjuk di [SECURITY.md](../../SECURITY.md).

Mingji menggunakan [Lisensi Apache 2.0](../../LICENSE). Komponen pihak ketiga beserta lisensinya tercantum di [NOTICE](../../NOTICE). Gunakan Mingji pada perangkat milik Anda atau yang penggunaannya telah diizinkan.

## Riwayat bintang

<a href="https://www.star-history.com/#libai4hao/Mingji&amp;Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=libai4hao/Mingji&amp;type=Date&amp;theme=dark" />
    <img alt="Grafik riwayat bintang Mingji di GitHub" src="https://api.star-history.com/svg?repos=libai4hao/Mingji&amp;type=Date" />
  </picture>
</a>

<div align="center">

**Jika Mingji membantu Anda memahami aktivitas aplikasi, beri proyek ini ⭐ di GitHub.**

</div>
