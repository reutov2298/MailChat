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
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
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
    onGmailClick: () -> Unit,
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
            Column(Modifier.weight(1f).clickable(onClick = onGmailClick)) {
                Text("Адаптер Gmail", fontWeight = FontWeight.Medium)
                Text("Почтовый канал · настройки", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Checkbox(checked = gmailEnabled, onCheckedChange = onGmailEnabledChange)
            androidx.compose.material3.IconButton(onClick = onGmailClick) {
                androidx.compose.material3.Icon(Icons.Default.ChevronRight, contentDescription = "Настройки адаптера Gmail")
            }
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
    val beaconFromTextState = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(String.format(java.util.Locale.US, "%.2f", settings.beaconIntervalFromSeconds)) }
    val beaconToTextState = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(String.format(java.util.Locale.US, "%.2f", settings.beaconIntervalToSeconds)) }
    Column(
        modifier = modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Акустический канал: динамик → микрофон", fontWeight = FontWeight.SemiBold)
        Text(
            "Используется цифровой DMT/OFDM-модем: 32 параллельные QPSK-поднесущие, FFT 512, циклический префикс 64 отсчёта, PCM mono 48 кГц.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            "Перед каждым кадром передаётся известная обучающая преамбула. Приёмник оценивает отклик канала и использует его для демодуляции. Параметры Морзе и частота одной несущей больше не применяются.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
        HorizontalDivider()
        Text("Интервал маяка", fontWeight = FontWeight.Medium)
        Text("Случайная пауза между позывными. Значения указываются в секундах.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = beaconFromTextState.value,
                onValueChange = { raw: String ->
                    beaconFromTextState.value = raw.filter { it.isDigit() || it == '.' || it == ',' }.replace(',', '.').take(5)
                    beaconFromTextState.value.toDoubleOrNull()?.takeIf { it in AudioAdapterSettings.MIN_BEACON_INTERVAL_SECONDS..AudioAdapterSettings.MAX_BEACON_INTERVAL_SECONDS }?.let { value ->
                        val adjustedTo = maxOf(settings.beaconIntervalToSeconds, value)
                        if (adjustedTo != settings.beaconIntervalToSeconds) {
                            beaconToTextState.value = String.format(java.util.Locale.US, "%.2f", adjustedTo)
                        }
                        onSettingsChange(settings.copy(beaconIntervalFromSeconds = value, beaconIntervalToSeconds = adjustedTo))
                    }
                },
                label = { Text("От, сек.") }, modifier = Modifier.weight(1f), singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
            )
            OutlinedTextField(
                value = beaconToTextState.value,
                onValueChange = { raw: String ->
                    beaconToTextState.value = raw.filter { it.isDigit() || it == '.' || it == ',' }.replace(',', '.').take(5)
                    beaconToTextState.value.toDoubleOrNull()?.takeIf { it in AudioAdapterSettings.MIN_BEACON_INTERVAL_SECONDS..AudioAdapterSettings.MAX_BEACON_INTERVAL_SECONDS }?.let { value ->
                        val adjustedTo = maxOf(settings.beaconIntervalFromSeconds, value)
                        if (adjustedTo != value) {
                            beaconToTextState.value = String.format(java.util.Locale.US, "%.2f", adjustedTo)
                        }
                        onSettingsChange(settings.copy(beaconIntervalToSeconds = adjustedTo))
                    }
                },
                label = { Text("До, сек.") }, modifier = Modifier.weight(1f), singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
            )
        }
        Text("По умолчанию: от 15 до 20 секунд. Допустимый диапазон: 0,1–60 секунд; поддерживаются доли секунды. «До» не может быть меньше «От».", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = settings.rogerBeepEnabled, onCheckedChange = { onSettingsChange(settings.copy(rogerBeepEnabled = it)) })
            Column(Modifier.weight(1f)) {
                Text("Передавать Roger Beep", fontWeight = FontWeight.Medium)
                Text("После каждого кадра, кроме маяка. При выключении используется пауза 300 мс.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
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


@Composable
internal fun GmailAdapterSettingsScreen(
    openSeconds: String, minimizedSeconds: String, closedSeconds: String,
    showTechnicalInfo: Boolean, showMailCheckIndicator: Boolean, diagnosticClick: Boolean,
    onOpenSecondsChange: (String) -> Unit, onMinimizedSecondsChange: (String) -> Unit, onClosedSecondsChange: (String) -> Unit,
    onShowTechnicalInfoChange: (Boolean) -> Unit, onShowMailCheckIndicatorChange: (Boolean) -> Unit, onDiagnosticClickChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Настройки почтового канала Gmail", fontWeight = FontWeight.SemiBold)
        Text("Параметры ниже управляют отправкой и проверкой почты через Gmail-адаптер UT.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider()
        Text("Отправка сообщений", fontWeight = FontWeight.Bold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = showTechnicalInfo, onCheckedChange = onShowTechnicalInfoChange)
            Text("Показывать техническую информацию в теле письма", style = MaterialTheme.typography.bodyMedium)
        }
        Text("Если флажок снят, в теле письма будет только текст сообщения. Служебные данные MC всё равно передаются в MIME-заголовках и используются для проверки и синхронизации.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("Автоматическая проверка почты", fontWeight = FontWeight.Bold)
        OutlinedTextField(value = openSeconds, onValueChange = { onOpenSecondsChange(it.filter(Char::isDigit).take(6)) }, label = { Text("Открытое приложение — полная синхронизация, секунд (минимум 60)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = minimizedSeconds, onValueChange = { onMinimizedSecondsChange(it.filter(Char::isDigit).take(6)) }, label = { Text("Приложение свёрнуто — фоновая проверка, секунд") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = closedSeconds, onValueChange = { onClosedSecondsChange(it.filter(Char::isDigit).take(6)) }, label = { Text("Экран выключен — фоновая проверка, секунд (минимум 60)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("В открытом приложении выполняется полная синхронизация. В фоне проверяются Gmail History и заголовки: при включённом экране используется интервал свёрнутого приложения, при выключенном — отдельный интервал. Android может задерживать запуск из-за Doze, энергосбережения и ограничений производителя; точное выполнение по секундам не гарантируется.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = showMailCheckIndicator, onCheckedChange = onShowMailCheckIndicatorChange)
            Text("Показывать индикатор проверки почты", style = MaterialTheme.typography.bodyMedium)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = diagnosticClick, onCheckedChange = onDiagnosticClickChange)
            Text("Звук при каждом обращении к серверу", style = MaterialTheme.typography.bodyMedium)
        }
    }
}
