package ru.mailchat.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.mailchat.ut.adapters.audio.AudioAdapterSettings

@Composable
internal fun UtSettingsScreen(
    runtimeEnabled: Boolean,
    onRuntimeEnabledChange: (Boolean) -> Unit,
    gmailEnabled: Boolean,
    onGmailEnabledChange: (Boolean) -> Unit,
    p2pEnabled: Boolean,
    onP2pEnabledChange: (Boolean) -> Unit,
    audioEnabled: Boolean,
    onAudioEnabledChange: (Boolean) -> Unit,
    onAudioClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Универсальная транспортная подсистема", fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = runtimeEnabled, onCheckedChange = onRuntimeEnabledChange)
            Text("Использовать UT", fontWeight = FontWeight.Medium)
        }
        Text(
            "При отключении UT его адаптеры останавливаются, а незавершённые передачи сохраняются.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
        Text(
            "Все каналы передачи данных относятся к UT. Каждый адаптер имеет собственные параметры.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Icon(Icons.Default.Mail, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Адаптер Gmail", fontWeight = FontWeight.Medium)
                Text("Почтовый канал", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Checkbox(checked = gmailEnabled, onCheckedChange = onGmailEnabledChange)
        }
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Icon(Icons.Default.NetworkCheck, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Адаптер P2P", fontWeight = FontWeight.Medium)
                Text("Прямое IP-соединение", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Checkbox(checked = p2pEnabled, onCheckedChange = onP2pEnabledChange)
        }
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Icon(Icons.Default.AudioFile, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).clickable(onClick = onAudioClick)) {
                Text("Акустический адаптер", fontWeight = FontWeight.Medium)
                Text("Динамик — микрофон · параметры", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Checkbox(checked = audioEnabled, onCheckedChange = onAudioEnabledChange)
            androidx.compose.material3.IconButton(onClick = onAudioClick) {
                androidx.compose.material3.Icon(Icons.Default.ChevronRight, contentDescription = "Настройки аудиоадаптера")
            }
        }
    }
}

@Composable
internal fun AudioAdapterSettingsScreen(
    settings: AudioAdapterSettings,
    hasMicrophonePermission: Boolean,
    onSettingsChange: (AudioAdapterSettings) -> Unit,
    onRequestMicrophonePermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Акустический канал: динамик → микрофон", fontWeight = FontWeight.SemiBold)
        Text(
            "Акустический UT кодирует произвольные байты короткими и длинными импульсами на одной несущей частоте. Это двоичный транспортный кодек, а не передача текста классической азбукой Морзе.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text("Частота несущего сигнала", fontWeight = FontWeight.Medium)
        Text("${settings.frequencyHz} Гц", color = MaterialTheme.colorScheme.primary)
        Slider(
            value = settings.frequencyHz.toFloat(),
            onValueChange = { onSettingsChange(settings.copy(frequencyHz = it.toInt())) },
            valueRange = AudioAdapterSettings.MIN_FREQUENCY_HZ.toFloat()..AudioAdapterSettings.MAX_FREQUENCY_HZ.toFloat(),
            steps = 59
        )
        HorizontalDivider()
        Text("Длительность точки", fontWeight = FontWeight.Medium)
        Text("${settings.dotDurationMs} мс  ·  тире = ${settings.dotDurationMs * 3} мс", color = MaterialTheme.colorScheme.primary)
        Slider(
            value = settings.dotDurationMs.toFloat(),
            onValueChange = { onSettingsChange(settings.copy(dotDurationMs = it.toInt())) },
            valueRange = AudioAdapterSettings.MIN_DOT_DURATION_MS.toFloat()..AudioAdapterSettings.MAX_DOT_DURATION_MS.toFloat(),
            steps = 26
        )
        HorizontalDivider()
        Text("Пауза между импульсами (битами)", fontWeight = FontWeight.Medium)
        Text("${settings.interPulseGapUnits} × длительность точки", color = MaterialTheme.colorScheme.primary)
        Slider(
            value = settings.interPulseGapUnits.toFloat(),
            onValueChange = { onSettingsChange(settings.copy(interPulseGapUnits = it.toInt())) },
            valueRange = AudioAdapterSettings.MIN_INTER_PULSE_GAP_UNITS.toFloat()..AudioAdapterSettings.MAX_INTER_PULSE_GAP_UNITS.toFloat(),
            steps = 1
        )
        HorizontalDivider()
        Text("Пауза на границе байтов (каждые 8 бит)", fontWeight = FontWeight.Medium)
        Text("${settings.interByteGapUnits} × длительность точки", color = MaterialTheme.colorScheme.primary)
        Slider(
            value = settings.interByteGapUnits.toFloat(),
            onValueChange = { onSettingsChange(settings.copy(interByteGapUnits = it.toInt())) },
            valueRange = AudioAdapterSettings.MIN_INTER_BYTE_GAP_UNITS.toFloat()..AudioAdapterSettings.MAX_INTER_BYTE_GAP_UNITS.toFloat(),
            steps = 3
        )
        HorizontalDivider()
        Text("Пауза конца пакета", fontWeight = FontWeight.Medium)
        Text("${settings.endOfFrameGapUnits} × длительность точки", color = MaterialTheme.colorScheme.primary)
        Slider(
            value = settings.endOfFrameGapUnits.toFloat(),
            onValueChange = { onSettingsChange(settings.copy(endOfFrameGapUnits = it.toInt())) },
            valueRange = AudioAdapterSettings.MIN_END_OF_FRAME_GAP_UNITS.toFloat()..AudioAdapterSettings.MAX_END_OF_FRAME_GAP_UNITS.toFloat(),
            steps = 9
        )
        Text(
            "UT передаёт двоичные кадры, а не обычный текст азбукой Морзе: поэтому отдельно задаются паузы между битами, байтами и кадрами.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
        HorizontalDivider()
        Text("Громкость передачи", fontWeight = FontWeight.Medium)
        Text("${settings.transmitVolumePercent}%", color = MaterialTheme.colorScheme.primary)
        Slider(
            value = settings.transmitVolumePercent.toFloat(),
            onValueChange = { onSettingsChange(settings.copy(transmitVolumePercent = it.toInt())) },
            valueRange = AudioAdapterSettings.MIN_VOLUME_PERCENT.toFloat()..AudioAdapterSettings.MAX_VOLUME_PERCENT.toFloat(),
            steps = 17
        )
        HorizontalDivider()
        Text("Порог чувствительности приёма", fontWeight = FontWeight.Medium)
        Text("${settings.receiveThreshold}", color = MaterialTheme.colorScheme.primary)
        Slider(
            value = settings.receiveThreshold.toFloat(),
            onValueChange = { onSettingsChange(settings.copy(receiveThreshold = it.toInt())) },
            valueRange = AudioAdapterSettings.MIN_RECEIVE_THRESHOLD.toFloat()..AudioAdapterSettings.MAX_RECEIVE_THRESHOLD.toFloat(),
            steps = 28
        )
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Автоматический подбор", fontWeight = FontWeight.Medium)
                Text(
                    "Поиск частоты при приёме, адаптивное определение точки/тире и согласование профиля с собеседником. Настройки пользователя не перезаписываются.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Switch(
                checked = settings.automaticTuning,
                onCheckedChange = { onSettingsChange(settings.copy(automaticTuning = it)) }
            )
        }
        HorizontalDivider()
        if (hasMicrophonePermission) {
            Text("Разрешение микрофона предоставлено", color = MaterialTheme.colorScheme.primary)
        } else {
            Text(
                "Для приёма сигналов необходимо разрешить доступ к микрофону.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onRequestMicrophonePermission, modifier = Modifier.fillMaxWidth()) {
                Text("Разрешить доступ к микрофону")
            }
        }
        Text(
            "Настройки сохраняются отдельно для текущего профиля MC.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
    }
}
