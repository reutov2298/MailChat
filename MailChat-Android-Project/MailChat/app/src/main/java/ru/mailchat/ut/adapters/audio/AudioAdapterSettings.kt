package ru.mailchat.ut.adapters.audio

import android.content.Context
import ru.mailchat.app.ProfileContext

/**
 * User-owned defaults for the Audio adapter. Negotiated session values are kept
 * separately by the adapter and never overwrite these preferences.
 */
data class AudioAdapterSettings(
    val enabled: Boolean = false,
    val automaticTuning: Boolean = false,
    val frequencyHz: Int = DEFAULT_FREQUENCY_HZ,
    val dotDurationMs: Int = DEFAULT_DOT_DURATION_MS,
    val transmitVolumePercent: Int = DEFAULT_TRANSMIT_VOLUME_PERCENT,
    val receiveThreshold: Int = DEFAULT_RECEIVE_THRESHOLD,
    val interPulseGapUnits: Int = DEFAULT_INTER_PULSE_GAP_UNITS,
    val interByteGapUnits: Int = DEFAULT_INTER_BYTE_GAP_UNITS,
    val endOfFrameGapUnits: Int = DEFAULT_END_OF_FRAME_GAP_UNITS,
    val beaconIntervalFromSeconds: Double = DEFAULT_BEACON_INTERVAL_FROM_SECONDS,
    val beaconIntervalToSeconds: Double = DEFAULT_BEACON_INTERVAL_TO_SECONDS,
    val rogerBeepEnabled: Boolean = false
) {
    fun normalized(): AudioAdapterSettings = copy(
        frequencyHz = frequencyHz.coerceIn(MIN_FREQUENCY_HZ, MAX_FREQUENCY_HZ),
        dotDurationMs = dotDurationMs.coerceIn(MIN_DOT_DURATION_MS, MAX_DOT_DURATION_MS),
        transmitVolumePercent = transmitVolumePercent.coerceIn(MIN_VOLUME_PERCENT, MAX_VOLUME_PERCENT),
        receiveThreshold = receiveThreshold.coerceIn(MIN_RECEIVE_THRESHOLD, MAX_RECEIVE_THRESHOLD),
        interPulseGapUnits = interPulseGapUnits.coerceIn(MIN_INTER_PULSE_GAP_UNITS, MAX_INTER_PULSE_GAP_UNITS),
        interByteGapUnits = interByteGapUnits.coerceIn(MIN_INTER_BYTE_GAP_UNITS, MAX_INTER_BYTE_GAP_UNITS),
        endOfFrameGapUnits = endOfFrameGapUnits.coerceIn(
            maxOf(MIN_END_OF_FRAME_GAP_UNITS, interByteGapUnits.coerceIn(MIN_INTER_BYTE_GAP_UNITS, MAX_INTER_BYTE_GAP_UNITS) + 2),
            MAX_END_OF_FRAME_GAP_UNITS
        ),
        beaconIntervalFromSeconds = beaconIntervalFromSeconds.coerceIn(MIN_BEACON_INTERVAL_SECONDS, MAX_BEACON_INTERVAL_SECONDS),
        beaconIntervalToSeconds = beaconIntervalToSeconds.coerceIn(
            beaconIntervalFromSeconds.coerceIn(MIN_BEACON_INTERVAL_SECONDS, MAX_BEACON_INTERVAL_SECONDS),
            MAX_BEACON_INTERVAL_SECONDS
        )
    )

    companion object {
        const val DEFAULT_FREQUENCY_HZ = 1_200
        const val MIN_FREQUENCY_HZ = 500
        const val MAX_FREQUENCY_HZ = 3_500
        const val DEFAULT_DOT_DURATION_MS = 60
        const val MIN_DOT_DURATION_MS = 30
        const val MAX_DOT_DURATION_MS = 300
        const val DEFAULT_TRANSMIT_VOLUME_PERCENT = 65
        const val MIN_VOLUME_PERCENT = 10
        const val MAX_VOLUME_PERCENT = 100
        const val DEFAULT_RECEIVE_THRESHOLD = 8
        const val MIN_RECEIVE_THRESHOLD = 1
        const val MAX_RECEIVE_THRESHOLD = 30
        const val DEFAULT_INTER_PULSE_GAP_UNITS = 1
        const val MIN_INTER_PULSE_GAP_UNITS = 1
        const val MAX_INTER_PULSE_GAP_UNITS = 3
        const val DEFAULT_INTER_BYTE_GAP_UNITS = 3
        const val MIN_INTER_BYTE_GAP_UNITS = 2
        const val MAX_INTER_BYTE_GAP_UNITS = 6
        const val DEFAULT_END_OF_FRAME_GAP_UNITS = 8
        const val MIN_END_OF_FRAME_GAP_UNITS = 5
        const val MAX_END_OF_FRAME_GAP_UNITS = 15
        const val DEFAULT_BEACON_INTERVAL_FROM_SECONDS = 0.25
        const val DEFAULT_BEACON_INTERVAL_TO_SECONDS = 0.65
        const val MIN_BEACON_INTERVAL_SECONDS = 0.1
        const val MAX_BEACON_INTERVAL_SECONDS = 60.0
    }
}

/** Settings are isolated by MC profile; the legacy owner retains its own stable store. */
class AudioAdapterSettingsStore(
    context: Context,
    profileContext: ProfileContext
) {
    private val preferences = context.applicationContext.getSharedPreferences(
        if (profileContext.usesLegacyIdentityStorage) {
            LEGACY_PREFERENCES
        } else {
            "${PROFILE_PREFERENCES_PREFIX}${profileContext.profileId.value}"
        },
        Context.MODE_PRIVATE
    )

    @Synchronized
    fun load(): AudioAdapterSettings = AudioAdapterSettings(
        enabled = preferences.getBoolean(KEY_ENABLED, false),
        automaticTuning = if (preferences.getBoolean(KEY_AUTOMATIC_TUNING_CHOICE_V2, false)) {
            preferences.getBoolean(KEY_AUTOMATIC_TUNING, true)
        } else true,
        frequencyHz = preferences.getInt(KEY_FREQUENCY_HZ, AudioAdapterSettings.DEFAULT_FREQUENCY_HZ),
        dotDurationMs = preferences.getInt(KEY_DOT_DURATION_MS, AudioAdapterSettings.DEFAULT_DOT_DURATION_MS),
        transmitVolumePercent = preferences.getInt(
            KEY_TRANSMIT_VOLUME,
            AudioAdapterSettings.DEFAULT_TRANSMIT_VOLUME_PERCENT
        ),
        receiveThreshold = preferences.getInt(
            KEY_RECEIVE_THRESHOLD,
            AudioAdapterSettings.DEFAULT_RECEIVE_THRESHOLD
        ),
        interPulseGapUnits = preferences.getInt(
            KEY_INTER_PULSE_GAP_UNITS,
            AudioAdapterSettings.DEFAULT_INTER_PULSE_GAP_UNITS
        ),
        interByteGapUnits = preferences.getInt(
            KEY_INTER_BYTE_GAP_UNITS,
            AudioAdapterSettings.DEFAULT_INTER_BYTE_GAP_UNITS
        ),
        endOfFrameGapUnits = preferences.getInt(
            KEY_END_OF_FRAME_GAP_UNITS,
            AudioAdapterSettings.DEFAULT_END_OF_FRAME_GAP_UNITS
        ),
        beaconIntervalFromSeconds = preferences.getString(KEY_BEACON_INTERVAL_FROM_SECONDS, AudioAdapterSettings.DEFAULT_BEACON_INTERVAL_FROM_SECONDS.toString())?.toDoubleOrNull() ?: AudioAdapterSettings.DEFAULT_BEACON_INTERVAL_FROM_SECONDS,
        beaconIntervalToSeconds = preferences.getString(KEY_BEACON_INTERVAL_TO_SECONDS, AudioAdapterSettings.DEFAULT_BEACON_INTERVAL_TO_SECONDS.toString())?.toDoubleOrNull() ?: AudioAdapterSettings.DEFAULT_BEACON_INTERVAL_TO_SECONDS,
        rogerBeepEnabled = preferences.getBoolean(KEY_ROGER_BEEP_ENABLED, false)
    ).normalized()

    @Synchronized
    fun save(settings: AudioAdapterSettings): Boolean {
        val value = settings.normalized()
        return preferences.edit()
            .putBoolean(KEY_ENABLED, value.enabled)
            .putBoolean(KEY_AUTOMATIC_TUNING, value.automaticTuning)
            .putBoolean(KEY_AUTOMATIC_TUNING_CHOICE_V2, true)
            .putInt(KEY_FREQUENCY_HZ, value.frequencyHz)
            .putInt(KEY_DOT_DURATION_MS, value.dotDurationMs)
            .putInt(KEY_TRANSMIT_VOLUME, value.transmitVolumePercent)
            .putInt(KEY_RECEIVE_THRESHOLD, value.receiveThreshold)
            .putInt(KEY_INTER_PULSE_GAP_UNITS, value.interPulseGapUnits)
            .putInt(KEY_INTER_BYTE_GAP_UNITS, value.interByteGapUnits)
            .putInt(KEY_END_OF_FRAME_GAP_UNITS, value.endOfFrameGapUnits)
            .putString(KEY_BEACON_INTERVAL_FROM_SECONDS, value.beaconIntervalFromSeconds.toString())
            .putString(KEY_BEACON_INTERVAL_TO_SECONDS, value.beaconIntervalToSeconds.toString())
            .putBoolean(KEY_ROGER_BEEP_ENABLED, value.rogerBeepEnabled)
            .commit()
    }

    companion object {
        private const val LEGACY_PREFERENCES = "ut_audio_adapter_settings"
        private const val PROFILE_PREFERENCES_PREFIX = "ut_audio_adapter_settings_profile_"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_AUTOMATIC_TUNING = "automatic_tuning"
        private const val KEY_AUTOMATIC_TUNING_CHOICE_V2 = "automatic_tuning_choice_v2"
        private const val KEY_FREQUENCY_HZ = "frequency_hz"
        private const val KEY_DOT_DURATION_MS = "dot_duration_ms"
        private const val KEY_TRANSMIT_VOLUME = "transmit_volume_percent"
        private const val KEY_RECEIVE_THRESHOLD = "receive_threshold"
        private const val KEY_INTER_PULSE_GAP_UNITS = "inter_pulse_gap_units"
        private const val KEY_INTER_BYTE_GAP_UNITS = "inter_byte_gap_units"
        private const val KEY_END_OF_FRAME_GAP_UNITS = "end_of_frame_gap_units"
        private const val KEY_BEACON_INTERVAL_FROM_SECONDS = "beacon_interval_from_seconds"
        private const val KEY_BEACON_INTERVAL_TO_SECONDS = "beacon_interval_to_seconds"
        private const val KEY_ROGER_BEEP_ENABLED = "roger_beep_enabled"
    }
}
