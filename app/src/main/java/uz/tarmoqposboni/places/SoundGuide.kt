package uz.tarmoqposboni.places

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.delay
import uz.tarmoqposboni.core.Beep
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** Qisqa "bip" tovushi; balandligi va ohangi signal kuchini bildiradi. */
suspend fun playBeep(beep: Beep) {
    val rate = 22050
    val samples = rate * 70 / 1000
    val data = ShortArray(samples) { i ->
        val envelope = min(1.0, min(i, samples - i) / 200.0)
        (sin(2 * PI * beep.hz * i / rate) * envelope * Short.MAX_VALUE * 0.8).toInt().toShort()
    }
    val track = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
        )
        .setTransferMode(AudioTrack.MODE_STATIC)
        .setBufferSizeInBytes(samples * 2)
        .build()
    try {
        track.write(data, 0, samples)
        track.setVolume(beep.volume)
        track.play()
        delay(100)
    } finally {
        track.release()
    }
}
