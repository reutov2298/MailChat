# UT Acoustic v2 — сквозная последовательность build 186

**Срез исходников:** рабочая ветка `test/ut-acoustic-audio-cues-build185`, build 186.
**Версия приложения:** `1.2.53` / `versionCode 186`.
**Назначение:** описать порядок действий двух телефонов. Текущий тестовый объём ограничен этапами 1–4; последующие этапы описаны справочно и пока не являются критерием этой итерации.
**Версия приложения в этом срезе:** `1.2.53` / `versionCode 186`.
**Назначение:** описать фактический порядок действий двух телефонов от обнаружения до передачи обычного сообщения. Это карта реализации, а не утверждение об успешной физической приёмке.

> **Статус проверки build 186:** обязательный CI gate для текущего объёма (этапы 1–4, остановка до первого READY) прошёл: две повторные двухтелефонные эмуляции, полный unit suite, сборка и проверка подписи APK. Это не является проверкой полного жизненного цикла или физической приёмкой. Физические тесты build186 на двух телефонах не смогли декодировать CALLSIGN; подробности приведены ниже. Полный цикл до `CONNECTED` остаётся вне текущего gate.

## 0. Физическая проверка build 186 и текущая работа

В физических журналах двух устройств от 2026-12-24 (app 1.2.53 / build186) подтверждено обнаружение акустических сигналов, но ни один CALLSIGN не был успешно декодирован. Встречаются `preamble_not_found`, `phy_crc_mismatch` и `header_magic_mismatch`. На одном кадре зафиксированы SNR 43.2 dB, 32 активные поднесущие и `header_magic_mismatch`; высокий расчётный SNR сам по себе не доказывает правильность демодуляции битов.

В следующей итерации декодер сохраняет надёжность каждой QPSK-компоненты и применяет weighted soft-decision combining для уже существующего rate-1/3 repetition FEC. Wire format и количество повторов не меняются. Это экспериментальная коррекция; физическая приёмка остаётся открытой до успешной двусторонней проверки.

## 1. Обозначения и роли

| Обозначение | Значение |
|---|---|
| A / B | Два телефона в одной акустической сессии. Это условные имена, не постоянные роли. |
| INITIATOR / RESPONDER | Роли rendezvous. INITIATOR — сторона, которая инициировала выбранную сессию; RESPONDER — принявшая запрос. |
| MASTER / SLAVE | Независимые роли полудуплексного TDD после криптографической идентификации. В текущей политике они определяются Node ID: меньший Node ID — MASTER, больший — SLAVE. |
| Node ID | Идентификатор `ed25519:<64 hex>`, производный от публичного Ed25519-ключа. |
| Session ID | Случайный 128-битный идентификатор одной попытки соединения; связывает rendezvous и последующие управляющие кадры. |
| TX turn | Единственный разрешённый интервал передачи одного телефона. Одновременная передача запрещена. |
| Roger Beep | Два физических резервных компонента: 1123 Hz / 136 ms и 865 Hz / 202 ms. Каждый компонент может самостоятельно обозначить завершение TX turn; цифровой DMT `PACKET_ROGER_BEEP` необязателен. Это не receipt пользовательского transfer. |
| PEER_UT_RECEIVED | Цифровое подтверждение UT о том, что полный transfer проверен и надёжно сохранён в Inbox получателя. |

INITIATOR/RESPONDER и MASTER/SLAVE нельзя смешивать: первая пара управляет этапами соединения, вторая — выдачей права на TX после аутентификации.

## 2. Сквозная таблица установки соединения

| № | Состояние до → после | Кто передаёт | Кадр / действие | Что делает второй телефон | Условие перехода / отказ |
|---:|---|---|---|---|---|
| 1 | DISCONNECTED → DISCOVERY | Оба | Запускают приём AudioRecord и DMT/OFDM discovery; передают callsign-burst с Node ID | Держит RX готовым, декодирует callsign | TX discovery допускается только при активном receive job и фактическом RECORDSTATE_RECORDING. Потеря RX вызывает ограниченное восстановление. |
| 2 | DISCOVERY → RENDEZVOUS | Телефон, первым обнаруживший корректный callsign | Останавливает discovery beacon, выбирает peer, создаёт Session ID, отправляет CONNECT_REQUEST | Принимает адресованный запрос и становится RESPONDER | Если запросы пересеклись, меньший Node ID сохраняет INITIATOR; больший уступает. Чужой peer/session отклоняется. |
| 3 | RENDEZVOUS → RENDEZVOUS | RESPONDER, затем INITIATOR | RESPONDER отправляет CONNECT_ACCEPT; INITIATOR отвечает CONNECT_CONFIRM; RESPONDER подтверждает CONNECT_CONFIRM_ACK | Проверяет sender/recipient, Node ID, Session ID и тип кадра; повторные кадры обрабатывает идемпотентно | До завершения confirm handshake обе стороны остаются в rendezvous. Ограниченные попытки/тайм-ауты; при отказе возврат в DISCOVERY/RECOVERY. |
| 4 | RENDEZVOUS → CHANNEL_SURVEY | Обе стороны, по очереди | После confirm handshake закрывают discovery и ждут любой один из трёх физических сигналов: END 4100 Hz, Roger 1123 Hz или Roger 865 Hz; затем выдерживают RX guard 500 ms и дожидаются готовности RX В тестовом gate после события `audio_dmt_channel_survey_started` координатор останавливается до первого `READY`-кадра. | Не начинает survey поверх ещё не завершённой передачи партнёра | Первый survey TX запрещён до `awaitPeerTurnBoundary()` и готовности приёмника; цифровой `PACKET_ROGER_BEEP` необязателен. |
| 5 | CHANNEL_SURVEY → CHANNEL_SURVEY | INITIATOR координирует; RESPONDER отвечает | READY / READY_ACK, START / START_ACK, пять окон PROBE / PROBE_ACK в направлении INITIATOR→RESPONDER, SWITCH_DIRECTION, пять окон в обратном направлении, DONE / DONE_ACK | Принимает только ожидаемые сообщения survey и измеряет соответствующее направление | Требуются все пять окон в обоих направлениях и финальный DONE_ACK. Survey не создаёт UT Inbox/MC сообщений. Ошибка — RECOVERY/DISCOVERY, не переход к training. |
| 6 | CHANNEL_SURVEY → CHANNEL_TRAINING | INITIATOR начинает | Сбрасывается устаревшая граница Roger/END от survey; далее запускается stop-and-wait training | RESPONDER ждёт PROBE и отвечает строго по текущему шагу | Старый Roger marker от rendezvous не должен блокировать первый PROBE. Одновременно не более одного ожидаемого ответа. |
| 7 | CHANNEL_TRAINING → CHANNEL_TRAINING | По очереди обе стороны | INITIATOR: PROBE(1) → REPORT(1) → ACK(1) → ожидание PROBE(2) → REPORT(2) → ACK(2). RESPONDER исполняет зеркальные ожидаемые шаги | Измеряет комплексный канал, SNR/gain и передаёт REPORT с метриками | Каждый конкретный ответ ожидается до 5 s после полного TX turn; максимум 3 передачи текущего кадра; общий предел обучения 90 s. |
| 8 | CHANNEL_TRAINING → IDENTIFICATION | Обе, после обоих направлений | Сохраняют результаты LOCAL_TO_PEER и PEER_TO_LOCAL; применяют критерии пригодности канала | Проверяет, что оба направления пригодны | Минимум 16 пригодных поднесущих и SNR не ниже 6 dB, плюс валидные метрики. Один успешный direction не заменяет второй. |
| 9 | IDENTIFICATION → KEY_ESTABLISHMENT | INITIATOR, затем RESPONDER | KEY_OFFER → KEY_ACK; далее KEY_CONFIRM / KEY_CONFIRM_ACK | Проверяет Ed25519-подпись, Node ID из callsign, адреса, Session ID, nonce и доказательство владения ключом | TOFU/pinning выполняется только после подтверждения ключевого transcript. Несовпадение существующей закреплённой идентичности — отказ. |
| 10 | KEY_ESTABLISHMENT → CHANNEL_VALIDATION | Обе | X25519 shared secret → HKDF-SHA256; получают общий 256-битный session key | Проверяет proofs, transcript и nonce | All-zero shared secret запрещён. Ключи UT не подменяют решение MC о прикладном E2E-шифровании. |
| 11 | CHANNEL_VALIDATION → CHANNEL_VALIDATION | INITIATOR, затем RESPONDER | CHANNEL_PROBE → CHANNEL_ACK → CHANNEL_FINAL → CHANNEL_FINAL_ACK | Проверяет подпись и AES-GCM proof с AAD, привязанным к transcript | Каждый кадр связан с peer/session/transcript. Повторы не должны создавать новую сессию. |
| 12 | CHANNEL_VALIDATION → CONNECTED | INITIATOR и RESPONDER | После подтверждения CHANNEL_FINAL_ACK инициатор отправляет CHANNEL_READY; ответчик проверяет и отвечает CHANNEL_READY_ACK | Каждая сторона открывает локальный data gate только после собственного успешного завершения validation | Локальный TX последнего ACK сам по себе не доказывает, что peer его получил. UI/чат/обычный UT data разрешены только при локальном CONNECTED и активной session registry. |
| 13 | CONNECTED → CONNECTED | MASTER / SLAVE | Привязывается аутентифицированный TDD. MASTER выдаёт POLL; SLAVE отвечает ACK либо использует предоставленный grant для разрешённого кадра | Проверяет HMAC, session ID, sender/recipient, sequence и роль | POLL/ACK защищены HMAC-SHA256 на текущем session key. TDD не переносит пользовательские данные и не попадает в Inbox. Один TX в эфире. |
| 14 | CONNECTED → CONNECTED | Любая сторона | Keepalive/KEEPALIVE_ACK поддерживают живость сессии | Проверяет подпись, session, монотонный sequence и Transfer ID | Keepalive не является первичным handshake и не открывает соединение заново. Потеря живости переводит сессию в recovery/discovery. |

### 2.1 Training stop-and-wait: точная последовательность по ролям

| Шаг | INITIATOR передаёт | INITIATOR ждёт | RESPONDER передаёт | RESPONDER ждёт |
|---:|---|---|---|---|
| 1 | PROBE seq=1 | REPORT seq=1 | — | PROBE seq=1 |
| 2 | ACK seq=1 | PROBE seq=2 | REPORT seq=1 | ACK seq=1 |
| 3 | — | — | PROBE seq=2 | REPORT seq=2 |
| 4 | REPORT seq=2 | ACK seq=2 | ACK seq=2 | Финальный ACK seq=2 |
| 5 | Финальный ACK seq=2 | Завершение локального обучения после response window | — | Фактический приём финального ACK |

Финальный ACK инициатора не имеет отдельного подтверждающего типа в training wire format. Поэтому INITIATOR не должен утверждать, что RESPONDER получил ACK, только по факту локальной передачи. RESPONDER считает обучение завершённым после фактического приёма финального ACK. Дубли точного предыдущего кадра обрабатываются идемпотентно.

## 3. Таблица полудуплексного TDD после аутентификации

| Ситуация | MASTER | SLAVE | Гарантия |
|---|---|---|---|
| Нет ожидающего ответа | Может открыть следующий POLL/turn по внутреннему расписанию | Не начинает самовольный TX | Один владелец TX turn |
| MASTER отправил POLL | Завершает полный TX, возвращается в RX и ждёт ответ | Проверяет POLL, ждёт peer guard, затем отправляет ACK или получает право на зарезервированный ответный кадр | POLL привязан к session key и sequence |
| SLAVE получил grant | Остаётся в RX и принимает кадр | Передаёт только после валидного grant и guard | Одновременный TX запрещён |
| MASTER получил ACK | Закрывает ожидающий POLL sequence | Возвращается в RX | Нельзя считать один лишь локальный TX доказательством приёма |
| MASTER получил допустимый DATA/ROGER/identity response | Закрывает POLL после проверки ответа и обнаружения END либо одной из двух частот Roger с завершением RX guard; цифровой Roger marker необязателен | Завершает TX turn | Ответ не должен быть признан завершённым до drain границы |
| Тайм-аут grant/response | Не выдаёт второй параллельный turn; ограниченная ошибка/recovery | Не передаёт без grant | Нет fallback к одновременному TX |

Параметры, зафиксированные в исходниках этого среза:

| Параметр | Значение |
|---|---:|
| PEER_TURN_GUARD_MS | 1500 ms |
| ROGER_MARKER_COPIES | 2 |
| ROGER_MARKER_INTER_COPY_GAP_MS | 180 ms |
| POLL_INTERVAL_MS | 250 ms |
| RESPONSE_TIMEOUT_MS | 7000 ms |
| GRANT_TIMEOUT_MS | 6000 ms |
| Ожидание цифрового Roger marker | до 5000 ms |
| RX guard после END/control tone | см. AcousticControlToneCodec; проверяется до выдачи следующего turn |

Параметры — значения кода, не доказательство, что физический тракт всегда укладывается в эти окна. При изменении констант таблица должна обновляться в том же commit.

## 4. Сквозная таблица передачи обычного сообщения

| № | Этап | Отправитель | Получатель | Условие / результат |
|---:|---|---|---|---|
| 1 | Создание transfer | MC передаёт прикладной payload в UT; UT создаёт Outbox transfer с Transfer ID | — | Акустический адаптер принимает отправку только при локальном CONNECTED, совпадающем peer и активном session registry. |
| 2 | Запрос TX | Отправляющая сторона | TDD arbiter | Отправка ставится в очередь/ожидает законного TDD turn. До grant не запускается AudioTrack. |
| 3 | Передача данных | Владелец turn | Peer | DMT/OFDM кадр содержит UT frame; receiver декодирует и проверяет frame/адреса. Для кадра требуется хотя бы один физический сигнал END/Roger и последующий RX guard; цифровой marker необязателен. |
| 4 | Приём и сохранение | — | Получатель | UT проверяет аутентичность и целостность, затем сохраняет полный transfer в durable UT Inbox. Ключ дедупликации — (senderNodeId, transferId); тот же ID с другим payload отклоняется. |
| 5 | Receipt | Получатель после durable commit | Отправитель | Отправляется `PEER_UT_RECEIVED` receipt. До сохранения полного transfer подтверждать доставку запрещено. |
| 6 | Завершение Outbox | Отправитель | — | При валидном receipt Outbox transfer завершается, повторы отменяются. |
| 7 | Доставка в MC | UT | MC | MC получает сохранённый payload и выполняет прикладную обработку/отображение. Receipt означает durable commit в UT Inbox, не прочтение пользователем. |
| 8 | Повтор при отсутствии receipt | Исходный отправитель | Peer | Тайм-аут подтверждения UT — 15 s по умолчанию. Максимум 3 передачи одного transfer: первая + не более двух повторов; Transfer ID/frame ID неизменен. После третьего безуспешного окна transfer становится FAILED; четвёртая передача запрещена. |

### 4.1 Одновременная инициатива двух сторон

Обе стороны могут независимо поставить пользовательские transfers в Outbox в любой момент CONNECTED. Это не означает одновременную передачу по радио: оба запроса проходят через один TDD arbiter и ждут своего разрешённого turn. Протокол не требует чередовать сообщения A/B, но физический эфир остаётся строго полудуплексным.

Если обе стороны одновременно получили входящие transfers и должны отправить receipts, текущая реализация использует детерминированную задержку перед receipt: 400 ms для стороны с меньшим Node ID и 1200 ms для стороны с большим Node ID. Это вспомогательное разнесение, а не замена TDD grant.

## 5. Roger Beep, END и receipt — три разных события

| Механизм | Что означает | Чего НЕ означает |
|---|---|---|
| END/control tone | Физическая граница PCM/DMT сегмента и начало RX guard | Не подтверждает доставку сообщения |
| END 4100 Hz или любая частота Roger 1123/865 Hz | Передатчик завершил физический TX turn; после любого одного корректно распознанного компонента и 500-ms guard приёмник может завершить физическую границу | Не означает, что пользовательский transfer сохранён |
| PEER_UT_RECEIVED / цифровой UT ROGER | Получатель аутентифицировал и durable-сохранил полный transfer в UT Inbox | Не означает прочтение/просмотр в MC |

При включённом Roger Beep физический сигнал воспроизводится до дополнительного цифрового маркера. END — основной путь; любая из двух частот Roger — резервный путь. Потеря цифрового `PACKET_ROGER_BEEP` не блокирует следующий turn, если распознан хотя бы один физический компонент. Если не распознаны все три, выполняется ограниченный recovery.

## 6. Восстановление и границы доверия

- Ошибка до CONNECTED не должна создавать чат, закреплять неизвестный ключ или помещать control frames в UT Inbox.
- После CONNECTED потеря качества может вызвать authenticated RETRAINING; при неудаче сессия закрывается и начинается recovery/discovery.
- Retraining сохраняет уже закреплённые Node ID/ключи и session identity; новый TOFU handshake не выполняется.
- KEEPALIVE/KEEPALIVE_ACK поддерживают существующую сессию и не заменяют первоначальное соединение.
- Ни успешный unit test, ни CI, ни локальный переход одного телефона в CONNECTED не доказывает, что второй телефон также CONNECTED.

## 7. Что означает статус build 186

Ветка содержит `versionCode=186`, `versionName=1.2.53`, и описанные выше изменения TDD timing/двойного цифрового Roger marker. Однако зафиксированный обязательный двухтелефонный эмуляционный прогон не прошёл: ожидание A CONNECTED завершилось тайм-аутом, в диагностике присутствовали неполные DMT payload/FEC кадры. Поэтому:

- build 186 не считается прошедшим gate готовности;
- APK для физического теста по этой ветке не публиковался;
- таблица описывает source-level последовательность и действующие контракты;
- фактический дефект текущего прогона следует расследовать в RX/TX handoff и PCM capture/decode, а не объявлять исправленным этой документацией.

## 8. Основные исходники, на которых основана таблица

- `AcousticProtocolV2StateMachine.kt` — состояния и допустимые переходы.
- `AcousticRendezvousPolicy.kt`, `AcousticRendezvousConfirmPolicy.kt` — роли и rendezvous policy.
- `AcousticTrainingStopAndWaitPolicy.kt` — порядок training кадров, sequence и retry budget.
- `AcousticTddTiming.kt`, `AcousticTddPollCodec.kt`, `AcousticTddPollTracker.kt`, `AcousticTddTurnPolicy.kt` — post-auth TDD.
- `DmtOfdmAudioAdapter.kt` — фактический transport dispatch, RX/TX turn, receipts, rendezvous, training и identity exchange.
- `UtInboxStore.kt`, `FileUtInboxStore.kt` — durable Inbox и идемпотентность по sender/Transfer ID.
- `docs/UT_ACOUSTIC_PROTOCOL_V2.md` — нормативная спецификация протокола.

**Правило сопровождения:** при изменении любого wire frame, состояния, тайм-аута, retry budget, Roger marker или delivery semantics обновлять эту таблицу и соответствующие unit/integration tests в том же изменении.
