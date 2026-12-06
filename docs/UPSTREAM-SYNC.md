# Sinkronisasi fork dengan upstream

Repo `hematenergi/multi-agent-account-manager` menggabungkan rilis upstream `ldjx7/multi-agent-account-manager` dengan perubahan Muse Talk. Setiap pembaruan upstream direkonsiliasi di branch kandidat sebelum masuk ke `main` fork.

## Tumpukan awal

| Lapisan | Commit | Isi |
| --- | --- | --- |
| Upstream | `34a27696500648456d0a9a76bdfcd9c2db531a1c` | Tag `v0.5.1`. |
| Delta refork | `026a39b72817e6b9a2613af421759a0445dc6598` | Snapshot ID/VPN yang sudah diperiksa, dari `8d5f32f4c87c6f5cc6f39a03aaa09bbbff35edd8`. Commit ini adalah titik masuk delta ke riwayat fork. |
| Isu 1 | `7d3ae52`, `82a5032` | Allowlist HTTPS WebView grup Android dan serialisasi penggunaan proxy. |
| Isu 2 | `1c6a2bf`, `02b4fff` | Penyimpanan WireGuard tersegel dan sumber tempel tidak disimpan dalam JSON. |
| Isu 3 | `f664caa`, `58f9d7b`, `44ddf81`, `896ef41` | Pin arsip dan pemeriksaan core sing-box, signing Android, dan label ABI. |
| Isu 4 | `e01b93c` | Routing broadcast `@semua` dan urutan kamus Indonesia. |
| Isu 5 | `0ed95f9` di lane, `4341582` di main awal | Updater dan README menunjuk rilis fork. Commit di lane mencakup kedua README. |
| PersistentKeepalive | `544a16c7475273df2009b1cdaf6f33fe3e7f40db` | Impor WireGuard memakai endpoint userspace sing-box dan meneruskan interval peer. |
| Merge pertama | `f4701ed6a4b3f51bd43a4a254ad0437d097718dc` | Seluruh lane masuk `main` fork. |

Untuk replay pertama, ambil urutan aktual dari `git log --reverse --format='%h %s' 34a2769..544a16c`. Replay perbaikan updater satu kali memakai versi lane `0ed95f9`. Setelah sinkronisasi berikutnya, catat tag basis dan padanan commit replay terbaru di dokumen ini.

## 1. Ambil tag dan crosscheck perubahan upstream

Pastikan remote `origin` menunjuk fork dan `upstream` menunjuk `https://github.com/ldjx7/multi-agent-account-manager.git`. Ambil tag rilis baru secara eksplisit, misalnya `git fetch --no-tags upstream refs/tags/vX.Y.Z:refs/tags/upstream/vX.Y.Z`. Bandingkan tag baru dengan tag upstream terakhir yang dipakai. Gunakan `git diff --stat` untuk inventaris awal dan baca diff pada lima permukaan berikut.

1. **Endpoint jaringan.** Periksa URL bawaan updater, jalur fallback, relay, OAuth, manifest dan host unduhan. Pastikan latest.json, API fallback dan halaman rilis tetap menunjuk fork setelah replay.
2. **Cookie dan sesi.** Periksa impor, ekspor, penulisan atau pembacaan cookie, ikatan profil, penyimpanan token, batas navigasi WebView, dan pemanggilan JS di halaman akun.
3. **Workflow rilis.** Periksa pemicu rilis, penerbit dan jenis tanda tangan, label serta isi ABI, manifest updater, dan sumber binary yang dikemas.
4. **Dependensi.** Bandingkan manifest dan lockfile npm dan Cargo, versi atau pin Action, serta perubahan binary atau skrip build yang berada di luar lockfile.
5. **Panggilan jaringan baru.** Telusuri klien HTTP, WebSocket, telemetri, bridge native dan WebView baru. Catat tujuannya, kapan dipanggil, dan jenis data yang dibawa.

## 2. Replay perubahan fork

Buat branch kandidat dari tag upstream baru, misalnya `git switch -c sync/upstream-vX.Y.Z refs/tags/upstream/vX.Y.Z`. Putar ulang delta refork dan commit perbaikan dalam urutan historis dengan `git cherry-pick`. Saat ada konflik atau upstream sudah memberi solusi ekuivalen, baca kedua versi dan catat padanannya. Periksa delta akhir kandidat terhadap tag baru dan terhadap `origin/main` agar perubahan upstream dan perilaku fork yang masih dipakai sama-sama tercakup. Selesaikan duplikasi patch saat menyiapkan merge ke `main`.

## 3. Uji kandidat

Dari checkout kandidat, jalankan `cargo test --locked --manifest-path src-tauri/Cargo.toml`. Sertakan binary sing-box yang hash-nya sudah diverifikasi agar tes konfigurasi menjalankan `sing-box check`. Gunakan `-- --nocapture` bila ingin membuktikan cek binary benar dijalankan.

Folder `checks/` di workdir `maam-fix/` adalah harness eksternal repo. Checkout yang diuji sebelumnya berada di `maam-fix/fork/`, bersebelahan dengan `maam-fix/checks/`. Jalankan harness terhadap kandidat yang sama. Bila memakai checkout lain, arahkan harness ke lokasi kandidat sebelum menjalankannya.

| Pemeriksaan | Perintah dari workdir `maam-fix/` |
| --- | --- |
| Endpoint updater | `(cd fork && python3 ../checks/check-updater.py)` |
| Kotlin WebView dan core sing-box dengan fixture JVM | `(cd checks/jvm && bash run-tests.sh)` |
| YAML workflow dan signing dengan APK fixture | `checks/bin/actionlint fork/.github/workflows/release.yml` dan `(cd checks/apk && bash test-signing.sh)` |
| TypeScript | `(cd fork && node ../checks/tsc/bin/tsc --noEmit)`, dengan compiler dan deklarasi Tauri sesuai lockfile kandidat. |

Catat commit kandidat, perintah, hasil, dan pengujian yang terhalang. Lengkapi kompilasi Android atau pemeriksaan kemasan ABI dari harness bila perubahan menyentuh jalur native dan packaging.

## 4. Merge dan siapkan rilis fork

Merge kandidat yang sudah lulus ke `main` fork dan jalankan ulang suite Cargo pada pohon hasil merge. Push `main` ke `origin` dan verifikasi commit dengan `git ls-remote --heads origin main`. Setelah signing siap dan Dany mengotorisasi rilis, potong tag rilis fork yang baru dari `main`. Pakai versi yang lebih tinggi dari build fork yang sudah dipasang pengguna dan jangan gunakan ulang tag bawaan upstream yang menunjuk commit lama. Verifikasi rilis fork menyajikan `latest.json` dan aset sesuai manifest agar updater fork dapat mengambil build yang benar.

## Pekerjaan terpisah

- Keystore rilis dan penerbitan rilis pertama fork berada di tangan Dany.
- Uji perangkat untuk jalur WebView, instalasi APK, dan runtime WireGuard perlu dijadwalkan terpisah.
- Migrasi kunci WireGuard ke keychain sistem operasi bisa dievaluasi sebagai pekerjaan penyimpanan terpisah.
