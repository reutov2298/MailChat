# UT-ACOUSTIC-21 — ожидание готовности AudioRecord перед CHANNEL SURVEY

**Статус:** реализация в отдельной feature-ветке; физическая приёмка на двух телефонах обязательна.

## Причина

В build180 после успешного RENDEZVOUS/CONFIRM переход в CHANNEL_SURVEY запускался сразу. Передача CONFIRM приостанавливает AudioRecord, а восстановление RX выполняется асинхронно с guard delay. Поэтому проверка isReceiverRunning() могла сработать в коротком TX→RX интервале и ошибочно завершить сессию с receiver_unavailable. Второй телефон в это время уже начинал READY/PROBE и не находил preamble.

## Исправление

1. Начальная проверка отделяет постоянные причины отказа (адаптер выключен, нет RECORD_AUDIO, приёмник не запрошен) от временного переходного состояния AudioRecord.
2. После отмены discovery и drain общего TDD-turn mutex адаптер проверяет фактическую готовность приёмника.
3. Готовность означает одновременно: receiverRequested=true, receive job активен и AudioRecord находится в RECORDSTATE_RECORDING.
4. Если приёмник запрошен, но ещё не готов, под lifecycleMutex выполняется последовательный restart receiver loop. Параллельный AudioRecord не создаётся.
5. Ожидание ограничено 5 секундами с опросом каждые 25 мс. До готовности приёмника не отправляются READY/PROBE.
6. При timeout или постоянной причине отказа процедура завершает текущую сессию через RECOVERY/DISCOVERY. CHANNEL_TRAINING не запускается.
7. Диагностика фиксирует исходное состояние, запрос restart, итог готовности и причину timeout.

## Не меняется

- Порядок протокола: CALLSIGN/DISCOVERY → RENDEZVOUS → CHANNEL_SURVEY → CHANNEL_TRAINING → IDENTIFICATION → KEY_ESTABLISHMENT → CHANNEL_VALIDATION → CONNECTED.
- Пять измерительных окон, частоты, firstBin, 48 kHz, 32 поднесущих, QPSK, амплитуда и алгоритм декодирования.
- READY/READY_ACK, START/START_ACK, PROBE/PROBE_ACK, SWITCH_DIRECTION, DONE/DONE_ACK.
- Выбор рабочего частотного профиля, обучение DMT/OFDM, криптография и этапы после survey.
- UT19 эксклюзивное владение каналом и общий TX/TDD mutex.

## Автоматические проверки

- Чистая readiness policy: AudioRecord готов только при запрошенном приёмнике, активном receive job и RECORDSTATE_RECORDING.
- Restart запрашивается только при receiverRequested=true и неготовом приёмнике.
- Полный unit suite, DMT modem tests и acoustic protocol tests.

## Физическая проверка

На обоих телефонах установить MC 1.2.48 build181. Выполнить несколько обычных попыток акустического подключения. В логах должны появляться audio_dmt_channel_survey_receiver_ready после TX drain, затем единый testId и обмен READY/START/PROBE. Не должно быть немедленного receiver_unavailable; если AudioRecord не стартует за 5 секунд, причина должна быть явно зафиксирована и сессия должна корректно вернуться в discovery.

## Версия

MC 1.2.48 / build181.
