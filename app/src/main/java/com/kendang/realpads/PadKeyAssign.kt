package com.kendang.realpads

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

// SET KEY LANGSUNG DI MODE EDIT PAD (v1.18).
//
// Di mode edit (ikon pensil, tempat pindah suara pad), pad bisa DIKETUK untuk dipilih ("siap diset").
// Setelah itu tombol fisik keyboard (atau note MIDI, tergantung pilihan di bilah kecil) berikutnya yang
// ditekan otomatis jadi key pad tersebut - tanpa perlu buka dialog Pengaturan lalu tombol "Rekam".
//
// Datanya tetap disimpan lewat PadKeyBindingStorage / MidiBindingStorage yang sama dengan dialog Pengaturan,
// jadi kedua cara saling sinkron.
//
// Jalur masuk:
//  - keyboard fisik : MainActivity.dispatchKeyEvent -> onKey()  (main thread)
//  - MIDI           : MidiInputManager.handleNoteOn -> (post ke main) -> onMidi()
// Selama pad terpilih, key/note yang masuk DIKONSUMSI (tidak membunyikan pad), supaya tombol yang
// baru diset tidak ikut memukul pad.
enum class AssignInput { KEYBOARD, MIDI }

// Hasil set key terakhir (objek baru tiap sukses -> animasi "terset" selalu terpicu, walau key & pad sama).
class AssignDone(val pad: Int, val input: AssignInput, val label: String, val replacedPad: Int?)

object PadKeyAssign {
    /** Pad yang sedang menunggu key (null = tidak ada). */
    var armedPad by mutableStateOf<Int?>(null)
        private set

    /** Jenis input yang ditangkap untuk pad terpilih. Pilihan dipertahankan antar pad. */
    var input by mutableStateOf(AssignInput.KEYBOARD)
        private set

    /** Set key yang baru berhasil (dipakai overlay untuk animasi). */
    var done by mutableStateOf<AssignDone?>(null)
        private set

    @Volatile private var ctx: Context? = null

    // Salinan plain untuk dibaca thread MIDI tanpa menyentuh state Compose.
    @Volatile var midiListening = false
        private set
    @Volatile var keyListening = false
        private set

    private fun sync() {
        val on = PadMoveState.editing && armedPad != null
        keyListening = on && input == AssignInput.KEYBOARD
        midiListening = on && input == AssignInput.MIDI
    }

    fun arm(context: Context, pad: Int) {
        ctx = context.applicationContext
        done = null
        armedPad = pad
        sync()
    }

    /** Ketuk pad yang sama dua kali = batal. */
    fun toggle(context: Context, pad: Int) {
        if (armedPad == pad) disarm() else arm(context, pad)
    }

    fun disarm() {
        armedPad = null
        sync()
    }

    fun selectInput(value: AssignInput) {
        input = value
        sync()
    }

    /** Key yang sudah terpasang di pad ini untuk jenis input [which] (teks lengkap), atau null. */
    fun currentLabel(pad: Int, which: AssignInput = input): String? = when (which) {
        AssignInput.KEYBOARD -> PadKeyBindingStorage.bindings[pad]?.let { keyCodeDisplayName(it) }
        AssignInput.MIDI -> MidiBindingStorage.bindings[pad]?.let { midiNoteDisplayName(it) }
    }

    /** Lepas key pad terpilih untuk jenis input yang aktif. */
    fun clearBinding() {
        val pad = armedPad ?: return
        val c = ctx ?: return
        when (input) {
            AssignInput.KEYBOARD -> PadKeyBindingStorage.reset(c, pad)
            AssignInput.MIDI -> MidiBindingStorage.reset(c, pad)
        }
    }

    /** true = key dikonsumsi (jangan diteruskan sebagai pukulan pad). Panggil dari main thread. */
    fun onKey(keyCode: Int): Boolean {
        val pad = armedPad ?: return false
        val c = ctx ?: return false
        if (!PadMoveState.editing || input != AssignInput.KEYBOARD || !isBindableKeyCode(keyCode)) return false
        val replaced = PadKeyBindingStorage.padForKeyCode(keyCode)?.takeIf { it != pad }
        PadKeyBindingStorage.set(c, pad, keyCode)
        finish(AssignDone(pad, AssignInput.KEYBOARD, keyCodeDisplayName(keyCode), replaced))
        return true
    }

    /** Panggil dari main thread. */
    fun onMidi(note: Int): Boolean {
        val pad = armedPad ?: return false
        val c = ctx ?: return false
        if (!PadMoveState.editing || input != AssignInput.MIDI || note !in 0..127) return false
        val replaced = MidiBindingStorage.padForNote(note)?.takeIf { it != pad }
        MidiBindingStorage.set(c, pad, note)
        finish(AssignDone(pad, AssignInput.MIDI, midiNoteDisplayName(note), replaced))
        return true
    }

    private fun finish(result: AssignDone) {
        done = result
        armedPad = null
        sync()
    }
}
