package ru.mailchat.ut.adapters.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import kotlin.math.max

/**
 * Narrow audio boundary used by the acoustic adapter. Production uses Android
 * microphone/speaker devices; integration tests can provide two virtual phones
 * connected by a deterministic PCM channel while exercising the same adapter.
 */
interface AcousticAudioInput {
    val initialized: Boolean
    val sampleRate: Int
    val isRecording: Boolean
    fun startRecording()
    fun read(buffer: ShortArray, offset: Int, size: Int): Int
    fun stop()
    fun release()
}

interface AcousticAudioOutput {
    val initialized: Boolean
    val sampleRate: Int
    val isPlaying: Boolean
    val playbackHeadPosition: Int
    val routedDeviceName: String?
    fun setVolume(volume: Float)
    fun play()
    fun write(buffer: ShortArray, offset: Int, size: Int): Int
    fun pause()
    fun flush()
    fun stop()
    fun release()
}

interface AcousticAudioIo {
    fun hasRecordPermission(context: Context): Boolean
    fun minInputBufferSize(sampleRate: Int): Int
    fun createInput(context: Context, sampleRate: Int, bufferBytes: Int): AcousticAudioInput
    fun minOutputBufferSize(sampleRate: Int): Int
    fun createOutput(context: Context, sampleRate: Int, bufferBytes: Int): AcousticAudioOutput
    fun outputDiagnostics(context: Context, output: AcousticAudioOutput): Map<String, String>
}

object AndroidAcousticAudioIo : AcousticAudioIo {
    override fun hasRecordPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun minInputBufferSize(sampleRate: Int): Int =
        AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)

    override fun createInput(context: Context, sampleRate: Int, bufferBytes: Int): AcousticAudioInput =
        AndroidAcousticAudioInput(
            AudioRecord(
                MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, bufferBytes
            )
        )

    override fun minOutputBufferSize(sampleRate: Int): Int =
        AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)

    override fun createOutput(context: Context, sampleRate: Int, bufferBytes: Int): AcousticAudioOutput =
        AndroidAcousticAudioOutput(
            AudioTrack(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                AudioFormat.Builder().setSampleRate(sampleRate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                bufferBytes, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE
            )
        )

    override fun outputDiagnostics(context: Context, output: AcousticAudioOutput): Map<String, String> {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .joinToString(";") { device -> "${device.productName}:type=${device.type}:id=${device.id}" }
        val route = output.routedDeviceName ?: "not_yet_routed"
        return mapOf(
            "streamVolume" to audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toString(),
            "streamMaxVolume" to audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).toString(),
            "routedDevice" to route,
            "availableOutputs" to outputs.take(1000)
        )
    }

    private class AndroidAcousticAudioInput(private val record: AudioRecord) : AcousticAudioInput {
        override val initialized: Boolean get() = record.state == AudioRecord.STATE_INITIALIZED
        override val sampleRate: Int get() = record.sampleRate
        override val isRecording: Boolean get() = record.recordingState == AudioRecord.RECORDSTATE_RECORDING
        override fun startRecording() = record.startRecording()
        override fun read(buffer: ShortArray, offset: Int, size: Int): Int =
            record.read(buffer, offset, size, AudioRecord.READ_BLOCKING)
        override fun stop() = record.stop()
        override fun release() = record.release()
    }

    private class AndroidAcousticAudioOutput(private val track: AudioTrack) : AcousticAudioOutput {
        override val initialized: Boolean get() = track.state == AudioTrack.STATE_INITIALIZED
        override val sampleRate: Int get() = track.sampleRate
        override val isPlaying: Boolean get() = track.playState == AudioTrack.PLAYSTATE_PLAYING
        override val playbackHeadPosition: Int get() = track.playbackHeadPosition
        override val routedDeviceName: String? get() = track.routedDevice?.let {
            "${it.productName}:type=${it.type}:id=${it.id}"
        }
        override fun setVolume(volume: Float) { track.setVolume(volume) }
        override fun play() = track.play()
        override fun write(buffer: ShortArray, offset: Int, size: Int): Int =
            track.write(buffer, offset, size, AudioTrack.WRITE_BLOCKING)
        override fun pause() = track.pause()
        override fun flush() = track.flush()
        override fun stop() = track.stop()
        override fun release() = track.release()
    }
}
