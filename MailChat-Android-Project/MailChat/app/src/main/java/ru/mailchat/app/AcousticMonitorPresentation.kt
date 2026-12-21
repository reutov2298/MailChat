package ru.mailchat.app
internal enum class AcousticGraphMode(val key: String) {
    WAVEFORM("waveform"), MOVING_SPECTROGRAM("spectrum"), FREQUENCY_SPECTRUM("frequency");
    fun next(): AcousticGraphMode = when (this) {
        WAVEFORM -> MOVING_SPECTROGRAM
        MOVING_SPECTROGRAM -> FREQUENCY_SPECTRUM
        FREQUENCY_SPECTRUM -> WAVEFORM
    }
    companion object {
        fun fromKey(key: String): AcousticGraphMode = entries.firstOrNull { it.key == key } ?: MOVING_SPECTROGRAM
    }
}
internal fun nextAcousticGraphMode(current: String): String = AcousticGraphMode.fromKey(current).next().key

internal fun acousticMonitorSamplingEnabled(monitorVisible: Boolean, adapterEnabled: Boolean): Boolean =
    monitorVisible && adapterEnabled

internal fun acousticSpectrumFrequencyLabel(position: Double): String =
    String.format(
        java.util.Locale.US,
        "%.1f",
        ru.mailchat.ut.adapters.audio.AcousticSpectrumScale.frequencyAtPositionHz(position) / 1_000.0
    ).replace('.', ',') + " кГц"
internal fun acousticMonitorStatusLabel(stage: String, status: String): String = when (stage) {
    "starting_listener" -> "Запуск приёмника"
    "listening" -> "Поиск сигнала"
    "sending_key_offer", "waiting_key_ack" -> "Обмен ключами"
    "waiting_peer_hello" -> "Ожидание рукопожатия"
    "sending_hello", "waiting_hello_ack", "responding", "waiting_peer_ack" -> "Синхронизация"
    "training", "channel_training" -> "Обучение канала"
    "discovery" -> "Поиск позывного"
    "rendezvous" -> "Установление соединения"
    "identification" -> "Проверка личности"
    "key_establishment" -> "Обмен ключами"
    "channel_validation" -> "Проверка канала"
    "connected", "completed" -> "Канал подключён"
    "reconnecting" -> "Восстановление канала"
    "failed" -> "Ошибка канала"
    "cancelled" -> "Остановлено"
    else -> status.take(42).ifBlank { "Ожидание сигнала" }
}

internal const val ACOUSTIC_MONITOR_LOG_LIMIT = 300

internal fun acousticVisibleLogEvents(events: List<String>): List<String> =
    events.takeLast(ACOUSTIC_MONITOR_LOG_LIMIT)

internal fun acousticLogIsAtEnd(lastVisibleIndex: Int?, visibleCount: Int): Boolean =
    visibleCount == 0 || lastVisibleIndex == null || lastVisibleIndex >= visibleCount - 1

internal fun acousticLogFollowAfterInteraction(
    currentFollow: Boolean,
    isUserDragging: Boolean,
    atEnd: Boolean
): Boolean = when {
    isUserDragging -> false
    atEnd -> true
    else -> currentFollow
}
