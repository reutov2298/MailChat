package ru.mailchat.ut.adapters.audio

import android.content.Context
import ru.mailchat.app.ProfileContext

/** Profile-scoped user preferences for the DMT/OFDM audio adapter. */
data class AudioAdapterSettings(
    val enabled: Boolean = false,
    val automaticTuning: Boolean = false,
    val transmitVolumePercent: Int = DEFAULT_TRANSMIT_VOLUME_PERCENT,
    val beaconIntervalFromSeconds: Double = DEFAULT_BEACON_INTERVAL_FROM_SECONDS,
    val beaconIntervalToSeconds: Double = DEFAULT_BEACON_INTERVAL_TO_SECONDS,
    val rogerBeepEnabled: Boolean = false
) {
    fun normalized(): AudioAdapterSettings = copy(
        transmitVolumePercent = transmitVolumePercent.coerceIn(MIN_VOLUME_PERCENT, MAX_VOLUME_PERCENT),
        beaconIntervalFromSeconds = beaconIntervalFromSeconds.coerceIn(MIN_BEACON_INTERVAL_SECONDS, MAX_BEACON_INTERVAL_SECONDS),
        beaconIntervalToSeconds = beaconIntervalToSeconds.coerceIn(
            beaconIntervalFromSeconds.coerceIn(MIN_BEACON_INTERVAL_SECONDS, MAX_BEACON_INTERVAL_SECONDS),
            MAX_BEACON_INTERVAL_SECONDS
        )
    )

    companion object {
        const val DEFAULT_TRANSMIT_VOLUME_PERCENT = 65
        const val MIN_VOLUME_PERCENT = 10
        const val MAX_VOLUME_PERCENT = 100
        const val DEFAULT_BEACON_INTERVAL_FROM_SECONDS = 15.0
        const val DEFAULT_BEACON_INTERVAL_TO_SECONDS = 20.0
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
        transmitVolumePercent = preferences.getInt(
            KEY_TRANSMIT_VOLUME, AudioAdapterSettings.DEFAULT_TRANSMIT_VOLUME_PERCENT
        ),
        beaconIntervalFromSeconds = preferences.getString(
            KEY_BEACON_INTERVAL_FROM_SECONDS, AudioAdapterSettings.DEFAULT_BEACON_INTERVAL_FROM_SECONDS.toString()
        )?.toDoubleOrNull() ?: AudioAdapterSettings.DEFAULT_BEACON_INTERVAL_FROM_SECONDS,
        beaconIntervalToSeconds = preferences.getString(
            KEY_BEACON_INTERVAL_TO_SECONDS, AudioAdapterSettings.DEFAULT_BEACON_INTERVAL_TO_SECONDS.toString()
        )?.toDoubleOrNull() ?: AudioAdapterSettings.DEFAULT_BEACON_INTERVAL_TO_SECONDS,
        rogerBeepEnabled = preferences.getBoolean(KEY_ROGER_BEEP_ENABLED, false)
    ).normalized()

    @Synchronized
    fun save(settings: AudioAdapterSettings): Boolean {
        val value = settings.normalized()
        return preferences.edit()
            .putBoolean(KEY_ENABLED, value.enabled)
            .putBoolean(KEY_AUTOMATIC_TUNING, value.automaticTuning)
            .putBoolean(KEY_AUTOMATIC_TUNING_CHOICE_V2, true)
            .putInt(KEY_TRANSMIT_VOLUME, value.transmitVolumePercent)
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
        private const val KEY_TRANSMIT_VOLUME = "transmit_volume_percent"
        private const val KEY_BEACON_INTERVAL_FROM_SECONDS = "beacon_interval_from_seconds"
        private const val KEY_BEACON_INTERVAL_TO_SECONDS = "beacon_interval_to_seconds"
        private const val KEY_ROGER_BEEP_ENABLED = "roger_beep_enabled"
    }
}
