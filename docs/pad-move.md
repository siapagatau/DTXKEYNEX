# Mode Edit — Pindah Suara Pad (v1.11.0)

Berlaku di tampilan pad **klasik** dan **skin**. Tidak aktif di mode **kit** (kit punya mode edit sendiri; tombolnya disembunyikan saat kit nyala, dan mode edit otomatis keluar kalau kit dinyalakan).

## Cara pakai
1. Tekan tombol **pensil** di tab kanan (tepat di atas tombol Kit).
2. Semua pad menyala warna tema (tanpa tulisan). Sentuhan tidak membunyikan pad.
3. Tahan sebuah pad → pad terangkat (membesar, bayangan, ikut jari). Di tempat asalnya tersisa bayangan putus-putus.
4. Geser ke pad lain → pad itu diberi tanda khusus (putih terang, garis tegas, lencana ikon tukar, berdenyut).
5. Lepas jari → pad meluncur turun ke pad tujuan, lalu **suaranya ditukar** (pad 1 ↔ pad 12). Dilepas di tempat lain → pad kembali, tidak ada perubahan.
6. Keluar mode edit: tekan tombol pensil lagi.

## Yang ikut berpindah bersama suara
File sample (.wav), flag bass (GLER), volume, tune, choke, loop, tempo loop, cross-choke (aktif/tidak + daftar pad yang memotong; bit pad a/b di semua mask ikut ditukar sehingga hubungan antar-suara tetap sama).
Tidak ikut: binding keyboard/MIDI (milik tombol fisik, bukan milik suara).
Pad yang sedang loop dihentikan dulu (fade-out) sebelum ditukar. Pad tanpa suara juga bisa dipindah (suara pindah, pad asal jadi kosong).

## Berkas
- `PadMoveOverlay.kt` — overlay + gestur (dipakai klasik & skin; menerima peta nomor pad → Rect lokal).
- `PadMoveState.kt` — `PadMoveState.editing`, `PadSoundMover.swap`.
- `PresetStorage.swapPads` — tukar file di disk + muat ulang ke native engine.
- `PadGrid` (MainActivity.kt) — param `editMode`, `onSwapPads`.
- `skin/SkinHost.kt` — param `padEditing`, `onSwapPads`.
- `skin/SkinToggleTab.kt` — `EditPadsSegment`.

## Set key keyboard / MIDI di mode edit (v1.18)
Di mode edit, **ketuk** pad (tanpa digeser) = pilih pad itu untuk di-set key. Geser/tahan = tukar suara seperti biasa
(mulai digeser otomatis membatalkan pilihan).

- Pad hanya **menyala** (putih berdenyut + garis tebal) — TANPA tulisan di dalam pad, jadi tampilannya sama di pad kecil maupun besar.
- Semua keterangan ada di **bilah set key** (atas/bawah, menghindari pad terpilih). Gayanya sama dengan tombol strip APK
  (persegi sudut 4dp, latar `CtrlPanelColor`/`PanelColor`, teks 12sp SemiBold, terpilih = warna aksen **tema**):
  `PAD n` | `KEYBOARD` | `MIDI` | status | ikon hapus (bila sudah diset) | ikon batal.
- Status: `BELUM DISET` / centang + nama key (sudah diset). Setelah key tertangkap: pad berkilat warna aksen + centang, status
  berubah warna aksen sebentar (~1,5 dtk) lalu bilah hilang.
- Tombol keyboard fisik (atau note MIDI) berikutnya otomatis jadi key pad itu. Tombol sistem (Back/Home/Volume/Power) tidak bisa direkam.
- Selama pad terpilih, key/note yang masuk dikonsumsi (tidak membunyikan pad). Keluar mode edit / app ke background = pilihan dibatalkan.
- Data disimpan lewat `PadKeyBindingStorage` / `MidiBindingStorage` yang sama dengan dialog Pengaturan (tetap sinkron; 1 key = 1 pad).

Berkas: `PadKeyAssign.kt` (state + logika), `PadMoveOverlay.kt` (UI/gestur/animasi), hook di `MainActivity.dispatchKeyEvent`
dan `MidiInputManager.handleNoteOn`, `PadMoveState.toggle/exit` (membatalkan pilihan).
