# UT-ACOUSTIC-20 — автоматический CHANNEL SURVEY перед CHANNEL TRAINING

**Статус:** реализация в отдельной feature-ветке; физическая приёмка на двух телефонах обязательна.

## Цель

Встроить существующий двухсторонний тест канала в штатный автомат акустического подключения и убрать ручную кнопку запуска из монитора.

## Новый порядок

`DISCOVERY/CALLSIGN → RENDEZVOUS → CHANNEL_SURVEY → CHANNEL_TRAINING → IDENTIFICATION → KEY_ESTABLISHMENT → CHANNEL_VALIDATION → CONNECTED`

## Поведение

1. CALLSIGN и rendezvous работают по существующему протоколу без изменений.
2. После успешного CONNECT_CONFIRM обе стороны переходят в CHANNEL_SURVEY и автоматически запускают survey.
3. Существующий READY/READY_ACK синхронизирует два экземпляра survey; далее выполняются START/START_ACK, пять окон PROBE/PROBE_ACK в двух направлениях, SWITCH_DIRECTION и DONE/DONE_ACK.
4. На время survey сохраняется UT19 exclusive ownership: CALLSIGN и обычные кадры не передаются; активная передача дренируется до начала survey; survey использует общий TDD-turn mutex и TX mutex.
5. Только после полного успешного survey обе стороны переходят в CHANNEL_TRAINING и запускают существующий stop-and-wait PROBE/REPORT/ACK без изменения его PHY и критериев.
6. Ошибка/таймаут survey переводит сессию в RECOVERY и возвращает оба устройства к discovery. CHANNEL_TRAINING при неполном survey запрещён.
7. Удаляются кнопка «ТЕСТ КАНАЛА», кнопка остановки и ручные подсказки запуска на втором телефоне. Монитор не управляет запуском survey.

## Границы

- Survey остаётся диагностическим pre-authentication этапом без Ed25519/X25519 и без пользовательских сообщений.
- Текущие пять измерительных окон и их метрики сохраняются.
- Survey не меняет рабочую частотную полосу автоматически; текущий выбор активных поднесущих остаётся в существующем CHANNEL_TRAINING.
- После CHANNEL_TRAINING не меняются IDENTIFICATION, KEY_ESTABLISHMENT, CHANNEL_VALIDATION, криптография, TDD и правила ROGER.
- Не добавлять fallback на Gmail, IP-P2P или relay.

## Проверки

- State-machine tests: rendezvous → CHANNEL_SURVEY; training до survey completion отклоняется; после completion разрешён CHANNEL_TRAINING.
- Проверить полный unit suite, DMT modem tests и акустические protocol tests.
- На двух телефонах проверить автоматический запуск без кнопок, единый testId, все пять окон в двух направлениях, отсутствие CALLSIGN/обычных TX во время survey, запуск training только после DONE/DONE_ACK, и recovery при отмене/потере кадра.
- После теста проверить свежие логи обоих телефонов с одинаковыми peer/session IDs.

## Версия

MC 1.2.47 / build180.
