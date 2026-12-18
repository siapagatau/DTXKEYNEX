# Kendang Cam (v1.20)

Kamera asli ikut menyala saat **REC LAYAR**. Hasil akhir video otomatis digabung:

```
+----------------------+
|  KAMERA (atas)       |  depan / belakang, pilihan di dialog
+----------------------+
|  LAYAR KENDANG       |  rekaman layar main kendang (utuh, tidak dipotong)
|  (bawah)             |
+----------------------+
```

## Cara pakai
1. Ketuk ikon **kamera** di tab samping (sejajar YouTube dan Kit). Dialog KENDANG CAM terbuka.
2. Nyalakan switch **Kendang Cam** (izin kamera diminta sekali). Pilih kamera **BELAKANG** atau **DEPAN**.
3. Tutup dialog, tekan **REC LAYAR** seperti biasa. Saat STOP, file sudah jadi (nama `kendang_cam_...mp4`).
4. Switch mati = REC LAYAR seperti sebelumnya (`kendang_layar_...mp4`).

Pengaturan tersimpan dan berlaku di rekaman berikutnya; dikunci saat sedang merekam.

## Posisi kamera
Di dialog ada pilihan **ATAS LAYAR** / **BAWAH LAYAR** (gambar mini di tombolnya menunjukkan susunannya). Default: kamera di atas.
Tersimpan, berlaku di rekaman berikutnya. Kodenya: `KendangCamState.camTop` -> `EXTRA_CAM_TOP` -> `CamComposer(cameraOnTop)`.

## Preview kamera
Di dialog ada preview kamera langsung (muncul saat Kendang Cam nyala dan izin kamera ada). Isinya sama dengan panel atas hasil video:
memakai kamera yang dipilih serta pengaturan PUTAR/CERMIN yang sama, jadi orientasi bisa dicek sebelum REC. Preview mati otomatis saat
dialog ditutup, app di-pause, atau REC dimulai (kamera hanya boleh dipakai satu pihak). Kodenya: `CameraPreviewCard` di
`KendangCamDialog.kt` (TextureView) + `CamComposer(previewOnly = true)`.

## Cara kerja (tanpa edit setelah rekaman)
- `KendangCamState.kt`: pengaturan (nyala, depan/belakang, putar/cermin per kamera) di SharedPreferences `realpads_kendang_cam`.
- `KendangCamDialog.kt`: dialog (AppDialog, warna & komponen sama dengan dialog lain). Ada pratinjau tata letak.
- `CameraFeed.kt`: Camera2, memilih kamera + ukuran (<= 1280x720, utamakan 16:9). Kegagalan kamera tidak membatalkan rekaman.
- `CamComposer.kt`: EGL/GLES2 di thread sendiri. Dua SurfaceTexture (layar dari VirtualDisplay, kamera dari Camera2) digambar
  ke input surface encoder, 30 fps. Keluaran = lebar layar x 2 tinggi layar (maks 1280 lebar, cadangan 960).
  Layar masuk utuh di panel bawah (rasio dijaga), kamera di panel atas dipotong tengah supaya memenuhi panel.
- `ScreenRecordService.kt`: kalau `EXTRA_CAM_ENABLED` dan izin kamera ada, encoder diumpan CamComposer, bukan langsung dari
  VirtualDisplay. Audio (AacPcmPump) tidak berubah. Service bertipe `mediaProjection|camera`.
- Saat STOP: tunggu audio selesai, hentikan kamera + CamComposer, baru EOS video (durasi video tetap menutup audio).

## Cadangan kalau gagal
Kamera tidak ada / izin ditolak / GL gagal / encoder menolak ukuran gabungan -> toast, lalu rekam layar biasa.
Kamera terputus di tengah rekaman -> panel atas berhenti memperbarui (rekaman lanjut).

## Orientasi kamera
Rotasi dihitung dari `SENSOR_ORIENTATION`, rotasi layar saat REC dimulai, dan matriks SurfaceTexture (rotasi/cermin yang
sudah dibawanya dibaca lalu dikoreksi). Hasil video tidak dicermin (pandangan asli kamera). Kalau di HP tertentu masih miring
atau terbalik, pakai **PUTAR** (90 derajat tiap ketuk) dan **CERMIN** di dialog; disimpan terpisah untuk kamera depan dan belakang.

## Pindah slot preset (keyboard / MIDI)
Di **Pengaturan Pad** ada bagian **Pindah Slot Preset**: grup *SLOT BERIKUTNYA* dan *SLOT SEBELUMNYA* (tampilannya sama dengan blok PAD di bawahnya, baris Key dan MIDI selebar penuh), masing-masing punya kotak
rekam **Key** (keyboard fisik) dan **MIDI** (note). Cara pakainya sama dengan tombol pad: tap kotak lalu tekan tombol / pukul pad MIDI.
- Dari slot terakhir lanjut ke slot pertama, dan sebaliknya (wrap-around).
- Versi FREE hanya berputar di slot yang terbuka (tidak membuka halaman upgrade di tengah main).
- Tidak berlaku di mode Kit (kit tidak punya slot preset).
- Satu tombol = satu fungsi: tombol yang sama otomatis dilepas dari pad / fungsi lain. "RESET SEMUA" ikut menghapusnya.
- Teknis: disimpan di `PadKeyBindingStorage` / `MidiBindingStorage` dengan ID negatif (`SLOT_NEXT_ID = -1`, `SLOT_PREV_ID = -2`),
  jalurnya lewat `KeyTriggerBus` lalu ditangani di PadScreen (ubah `currentPreset`).
