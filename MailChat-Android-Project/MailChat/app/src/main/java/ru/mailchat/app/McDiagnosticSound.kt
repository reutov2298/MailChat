package ru.mailchat.app

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

/** Shared short diagnostic click for foreground and WorkManager Gmail requests. */
internal object McDiagnosticSound {
    fun play() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 18)
            if (tone.startTone(ToneGenerator.TONE_PROP_BEEP, 55)) {
                Handler(Looper.getMainLooper()).postDelayed({ tone.release() }, 150)
            } else {
                tone.release()
            }
        }
    }
}
