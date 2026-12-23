# Архив реализации UT Acoustic

**Статус документа:** историческая запись. Не является нормативной спецификацией и не задаёт поведение текущего протокола.

**Актуальные документы:**
- [Память проекта MC / UT](../PAMYAT.md)
- [UT Acoustic Protocol v2](../UT_ACOUSTIC_PROTOCOL_V2.md)

Все исторические описания ниже сохранены для трассировки решений и изменений. При любом расхождении приоритет имеют текущая спецификация Acoustic v2 и последние согласованные решения пользователя.

---

## 1. Устаревшие правила build145

Следующие разделы перенесены из `PAMYAT.md` без изменения содержания. Они описывают прежнюю модель bootstrap/discovery и не должны использоваться как руководство по реализации Acoustic v2.

### 4.1.1. Первичное знакомство по акустическому каналу
**Статус: Заменено Acoustic v2 (2026-12-21). Историческое описание build145; не является действующей спецификацией.**

- Новый контакт может быть добавлен на устройстве-получателе без существующего диалога, истории сообщений или заранее сохранённых ключей удалённого абонента.
- Первичное знакомство и обмен ключами выполняются служебными UT control transfers исключительно через DMT/OFDM аудиоадаптер; служебные пакеты не создают сообщений в чате.
- Обмен включает адреса абонентов, открытые Ed25519 identity keys и X25519 encryption keys. Оба пакета подписываются соответствующим локальным Ed25519 ключом.
- Протокол должен поддерживать bootstrap до знания удалённого node ID: адрес контакта используется для маршрутизации первого служебного пакета, после проверки ключа дальнейшая сессия использует node ID, полученный из Ed25519 identity key. UT может нормализовать разрешённый broadcast alias в локальный node ID до аутентификации; проверка обязана учитывать эту нормализацию только для подписанного KEY_OFFER с recipientEmail="*" и зарезервированным BROADCAST_NODE_ID. Все адресные KEY_OFFER/KEY_ACK/KEY_CONFIRM продолжают требовать точного получателя.
- Применяется TOFU (trust on first use): первый корректный `KEY_OFFER` с валидной Ed25519-подписью, соответствующим sender node ID, правильным адресатом и валидным X25519 ключом автоматически принимается; Ed25519 и X25519 ключи атомарно закрепляются сразу. Первый корректный `KEY_ACK` аналогично закрепляет ключи инициатора.
- После успешного закрепления ключей обычный чат MC автоматически создаётся, если его ещё нет. Предварительный диалог, список адресов, Gmail, ручное подтверждение и обязательная сверка кода не требуются.
- Короткий verification code может вычисляться и показываться как диагностика, но не блокирует доверие и запуск чата.
- Акустический канал подтверждает владение соответствующим private key, но сам по себе не доказывает право отправителя на заявленный email. В TOFU адрес является self-asserted идентификатором; пользователь осознанно принимает риск первого знакомства с подменённым адресом.
- После закрепления ключа любой последующий `KEY_OFFER`/`KEY_ACK` с другим Ed25519 или X25519 ключом отклоняется. Автоматическая замена закреплённой идентичности запрещена.
- После успешного обмена ключами обе стороны запускают акустический handshake и начинают передачу сообщений через существующий UT акустический P2P-сеанс.
- Обычный HELLO/HELLO_ACK разрешён только при наличии уже закреплённого Ed25519-ключа собеседника. Неподтверждённый candidate key, полученный через Gmail, IP-P2P или другой источник, не является доверием и не может использоваться для запуска handshake; при отсутствии pinned key обязателен акустический KEY_OFFER/KEY_ACK TOFU.
- Не использовать Gmail, IP-P2P, relay или иной скрытый fallback для bootstrap или пользовательских сообщений в рамках явно выбранной акустической сессии.
- Существующие чаты, Gmail, IP-P2P, формат MC сообщений, E2E и DMT PHY остаются без изменений вне необходимой интеграции.


### 4.1.2. Автоматическое обнаружение и сопровождение акустического соединения
**Статус: Заменено Acoustic v2 (2026-12-21). Историческое описание build145; не является действующей спецификацией.**

- При включённом аудиоадаптере UT автоматически запускает приём и периодическую передачу короткого подписанного DMT/OFDM discovery-маяка; ручной запуск тестового HELLO не требуется.
- Маяк содержит адрес абонента, node ID, открытые Ed25519/X25519 ключи, идентификатор сеанса и nonce; адрес назначения — зарезервированный broadcast node ID. Маяк подписан Ed25519.
- Маяк только обнаруживает соседнее устройство и не закрепляет его ключи. Для исключения одновременного открытия двух сеансов инициатор выбирается детерминированно по нормализованным адресам; затем выполняется адресный KEY_OFFER/KEY_ACK и применяется утверждённый TOFU.
- Discovery-маяк отправляется коротким burst с интервалом примерно 25–35 секунд и случайным начальным сдвигом; срок актуальности кадра — 60 секунд. Маяки прекращаются после начала адресного handshake. Между передачами телефон слушает канал. Передача полудуплексная: на время TX приёмник микрофона приостанавливается и автоматически запускается снова.
- После обмена ключами выполняются HELLO/HELLO_ACK и обучение DMT-канала. Физический PHY использует известную OFDM-преамбулу и оценивает комплексный отклик каждой поднесущей; фиксируются число активных поднесущих, SNR и median gain.
- После успешного рукопожатия соединение переходит в SHOWTIME только при пригодной оценке канала: не менее 16 активных поднесущих и SNR не ниже 6 dB. Если оценка слабая или отсутствует, соединение остаётся в TRAINING/RETRAINING; HELLO_ACK сам по себе не объявляет физический канал готовым. Обе стороны периодически отправляют подписанные KEEPALIVE/KEEPALIVE_ACK без постоянного звукового потока; для полудуплексного TDD используются разнесённые временные слоты (инициатор — около 8 секунд, ответная сторона — около 18 секунд, затем период 20 секунд).
- При потере подтверждений keepalive или нескольких последовательных плохих оценках канала запускается повторное рукопожатие и повторное обучение. Инициатор выбирается детерминированно по email; вторая сторона сначала ожидает его повторного HELLO и использует отложенный fallback только при отсутствии ответа. Закреплённые ключи и чат при потере акустического сигнала не удаляются.
- Транспортная сессия не переключается на Gmail, IP-P2P или relay. Если акустический канал недоступен, это остаётся явным состоянием/ошибкой.
- Текущий прототип использует фиксированный профиль 32 поднесущих/QPSK. Измерение качества и retraining реализуются сейчас; динамический bit loading, изменение модуляции/FEC и адаптация полезной скорости остаются следующим этапом и не должны считаться уже реализованными.
- Реальная дальность и устойчивость зависят от динамика, микрофона, акустики помещения и расстояния между телефонами; акустический канал не гарантирует связь через стены или на произвольной дистанции.

---

## 2. История реализации Acoustic v2

Ниже перенесён журнал завершённых этапов реализации, ранее находившийся в `PAMYAT.md`. Исторические результаты CI и сборок относятся к соответствующим коммитам и не являются подтверждением текущего HEAD или физической связи двух телефонов.

**Первоначальная реализация rendezvous (2026-12-21, историческая запись):** добавлен wire envelope `MCRV` с адресными `CONNECT_REQUEST/CONNECT_ACCEPT/CONNECT_CONFIRM`. На текущем HEAD live adapter integration завершена; актуальная полная спецификация и состояние реализации описаны в `docs/UT_ACOUSTIC_PROTOCOL_V2.md` и следующих записях этого раздела.


**Реализация rendezvous (2026-12-21):** интегрированы адресные session-bound CONNECT_REQUEST/ACCEPT/CONFIRM, ограниченные повторы и responder expiry. Последующие записи фиксируют завершение bilateral training, identity exchange, channel validation и data plane. Физическое соединение двух телефонов по-прежнему не подтверждено.


**CI rendezvous integration (2026-12-21):** commit `c22c2279` прошёл полный `testDebugUnitTest`, DMT modem tests, acoustic first-contact tests, сборку подписанного APK и проверку его идентичности/подписи. В workflow artifact создан `MC-1.2.24-build157-signed-apk`; это проверочный артефакт feature-ветки, не Test Release и не подтверждение физического соединения. Исправлена компиляционная ошибка отсутствовавшего responder expiry helper. Последний этап остаётся черновым PR; main не изменён.


**Реализация раннего двустороннего DMT training (2026-12-21):** добавлен `AcousticTrainingCodec` с адресными session-bound кадрами PROBE/REPORT/ACK и live scheduler в `DmtOfdmAudioAdapter`. Sequence 1 измеряет инициатор→ответчик, sequence 2 — ответчик→инициатор; оба конца сохраняют две независимые оценки, включая active subcarriers, SNR, median gain. Потерянные кадры повторяются ограниченно, финальный ACK подтверждает получение второго отчёта. Training выполняется до IDENTIFICATION; слабые результаты не допускают перехода к криптографии и возвращают устройства в discovery. Полный training round retry при слабом канале ещё не реализован.

CI для коммита `45b62d40` прошёл: полный unit suite, DMT modem tests, acoustic tests, signed APK build и signature verification. После него внесены guard interval/расширенная диагностика на коммите `b8ac87aa`; его CI ещё должен подтвердить. Test Release не создавался, main не изменён.


**Выбор и применение DMT-поднесущих (2026-12-21):** расширен training REPORT до 159 байт: кроме aggregate metrics он передаёт все 32 per-carrier gains в quantized формате. Локальные и удалённые измерения канонизируются одинаково; codec проверяет соответствие median/active count вектору gains. Добавлен детерминированный selector: остаются только поднесущие, проходящие существующий PHY active-carrier threshold в обоих направлениях; требуется минимум 16. Оба телефона вычисляют одинаковый sorted profile. После финального ACK профиль применяется к data-символам DMT, pilot-символы остаются на всех 32 поднесущих; stream decoder временно принимает active/candidate/default profiles. Добавлены unit tests для выбора, симметрии, отсутствия общего набора и переходного декодирования. CI для этого последнего изменения ещё не подтверждён.


**CI profile-selection validation (2026-12-21):** коммит `e4d3b465a91e660a023c215f1c039b2d971ba751` прошёл workflow `50687239812`: полный unit suite, DMT modem tests, acoustic first-contact tests, signed APK build и identity/signature verification. Test Release не создавался; шаг upload artifact был skipped для push workflow. PR #75 обновлён по фактическому объёму работ, остаётся draft; base `fix/acoustic-tdd-handshake-build157`, main не изменён.


**Актуализация Acoustic v2 — identity, channel validation и TDD (2026-12-21):**
- После успешного двустороннего training live DMT adapter выполняет подписанный MCI2 identity exchange: KEY_OFFER → KEY_ACK → KEY_CONFIRM → KEY_CONFIRM_ACK. Полный Ed25519 public key сверяется с Node ID callsign; X25519 public key проверяется отдельно.
- Session key выводится из X25519 через HKDF-SHA256 с каноническим transcript, двумя nonce и domain separation. All-zero shared secret запрещён. Подтверждения владения ключом — HMAC-SHA256 proofs; CHANNEL_PROBE/ACK/FINAL/FINAL_ACK используют AES-GCM encrypted payload и AAD, связанный с label/transcript.
- TOFU pin Ed25519/X25519 выполняется только после проверки ключевых подтверждений. Уже закреплённая идентичность разрешается по Node ID, независимо от строки чата; несовпадающий email/key отклоняется. Чат восстанавливается/создаётся только после успешной channel validation.
- TDD peer не закрепляется до криптографической идентификации. Инициатор начинает TDD polling после проверки KEY_CONFIRM_ACK; ответчик привязывает TDD peer при получении первого CHANNEL_PROBE. Ответные TX после привязки запускаются асинхронно, чтобы receive loop мог принять TDD grant.
- Повторные финальные training ACK дедуплицируются; завершение training не должно повторно создавать identity session. Для identity/validation введён общий timeout и ограниченные повторы.
- Предыдущий подтверждённый CI коммита ddd5dc5d прошёл полный unit suite, DMT modem tests, acoustic tests, signed APK build и signature verification. Это не физический тест двух телефонов. Следующий коммит добавляет AES-GCM validation, тест negotiated-profile decoder и дополнительные duplicate/timing guards; его CI должен быть подтверждён отдельно.
- PR #75 остаётся draft, base fix/acoustic-tdd-handshake-build157; main не изменён. Test Release не создавался.


**CI подтверждение полного Acoustic v2 identity/validation этапа (2026-12-21):** commit 29bf30c13dc966e7d1e33bbe3273e0c4971b66ad прошёл оба GitHub Actions workflow: PR run 50689857075 и push run 50689850706. Успешны полный unit suite (включая AES-GCM и negotiated-profile stream decoder tests), DMT modem tests, acoustic first-contact tests, signed APK build, APK identity/signature verification и upload PR validation artifact. Шаги Test Release/update manifest пропущены для feature-ветки. Это не физическая проверка двух телефонов и не end-to-end проверка обычного MC сообщения.


**Cutover Acoustic v2 — удалён старый acoustic bootstrap (2026-12-21):** live adapter и inbound authenticator больше не принимают/отправляют broadcast/email KEY_OFFER first-contact кадры build157. Email/bootstrap alias и broadcast recipient alias удалены; adapter принимает только локальный Ed25519 Node ID. Удалён melodic greeting-tone path, discovery использует только DMT public-key callsign. Post-authentication MASTER/SLAVE handoff выделен в AcousticTddTurnPolicy; старый bootstrap-grant policy не используется в runtime v2. Совместимость с build157 не требуется.


**UI cutover Acoustic v2 (2026-12-21):** действие подключения в MainActivity переведено с KEY_OFFER/HELLO на старт callsign discovery и наблюдение state адаптера. После локального CONNECTED UI получает активный session ID и запускает подписанный KEEPALIVE. Слоты KEEPALIVE детерминированы Node ID; потеря канала вызывает recovery и повторный v2 discovery. Старые HELLO/HELLO_ACK в inbound authenticator и UI sender отключены; остаются только KEEPALIVE/KEEPALIVE_ACK для поддержания уже аутентифицированной сессии.


**Acoustic v2 data plane (2026-12-21):** inbound authenticator после CONNECTED принимает обычный McUtApplicationCodec envelope только если sender email, pinned Ed25519 public key и SHA-256 Node ID совпадают с доверенной идентичностью для UT frame sender. Затем проверяет Ed25519 signature, адресата и при E2E — X25519/AES-GCM расшифрование текущего профиля. KEEPALIVE/KEEPALIVE_ACK остаются отдельными подписанными control messages; старые KEY_OFFER/HELLO кадры отклоняются.


**Acoustic v2 pinned X25519 enforcement (2026-12-21):** при приёме обычного MC application envelope sender X25519 public key (если присутствует) сверяется с отдельно закреплённым X25519 ключом trusted peer. Автоматическая ротация X25519 ключа через подписанный application envelope запрещена.


**Acoustic v2 CONNECTED gate (2026-12-21):** outbound UT data/receipts и inbound MC application envelopes/KEEPALIVE разрешены только при активной локальной сессии из AcousticV2SessionRegistry. Registry устанавливается после локального CHANNEL_VALIDATION и очищается при retraining, disconnect, shutdown или смене сессии. KEEPALIVE привязан к session ID. До этого этапа payload не попадает в UT Inbox и не отправляется из приложения.


**Acoustic v2 build159 (2026-12-21):** добавлен live authenticated retraining. При деградации локальная сторона закрывает UT data gate и отправляет RETRAIN_REQUEST с Ed25519 signature + AES-GCM proof на текущем session key. Peer отвечает RETRAIN_ACCEPT и обе стороны повторяют двустороннее DMT обучение, сохраняя доверенные ключи и session ID. Повторы ограничены; при отсутствии ACCEPT выполняется recovery/discovery. Data gate открывается только после финального ACK обучения и применения общего профиля. Test Release: MC 1.2.26 build159; физический двухтелефонный тест остаётся обязательным.


**Acoustic v2 build160 (2026-12-21):** TDD turn control переведён на аутентифицированные POLL/ACK. Каждый кадр содержит sender/recipient Node ID, активный session ID, sequence и HMAC-SHA256 под текущим 256-битным session key. Проверка MAC выполняется до выдачи TDD grant или завершения poll; stale sequence и cross-session replay отклоняются. MASTER/SLAVE остаётся отдельной политикой от acoustic initiator/responder. Test Release: MC 1.2.27 build160; физический двухтелефонный тест остаётся обязательным.


**UT Acoustic fast rendezvous (2026-12-21, реализация):** discovery переведён с длинных 15–20-секундных интервалов на короткие независимые burst-попытки с рандомизированными паузами; после обнаружения позывного маячный job отменяется. Первый обнаруживший становится INITIATOR; получатель REQUEST отвечает даже без предварительного обнаружения встречного позывного. При встречных REQUEST меньший Node ID сохраняет инициативу, больший уступает. Восстановление повторно запускает discovery job. Требуется CI и физическая проверка двух телефонов.

---

## 3. Очистка старых экспериментов и консолидация состояния (PR #101)

**Ветка:** `cleanup/ut-acoustic-legacy-experiments-20261223`  
**Целевая ветка PR:** `feature/ut-acoustic-23-rendezvous-confirm-ack-20261223`  
**Статус:** изменения внесены в ветку; до успешного CI и физической проверки не считать релизом.

### 3.1. Удалённые реализации

- Удалён старый Morse-адаптер `AcousticMorseAudioAdapter` и кодеки `MorseTextCodec`, `MorsePulseCodec`, `MorseAudioSignalCodec`, включая их тесты.
- Удалён устаревший first-contact codec `AcousticFirstContactMessageCodec`, его старые ветви обработки и тесты. Общий криптографический transcript не удалён: он переименован в `AcousticIdentityTranscript`, а его тесты сохранены.
- Удалён `AcousticGreetingCodec` и тесты четырёхнотного мелодического приветствия. В текущем DMT runtime этот код не вызывался; discovery выполняется DMT callsign.
- Удалён `AcousticHandshakeProfileNegotiator` и тесты согласования Morse-параметров. Из настроек и MC-интеграции удалены частота одиночного тона, длительность точки и межимпульсные интервалы.
- Удалён отдельный HELLO test mode и 1 kHz speaker-output test path.
- Удалены старые ветви `HELLO/HELLO_ACK` из session keepalive-пути. Существующий keepalive codec переименован в `AcousticKeepaliveCodec`; он содержит только `KEEPALIVE/KEEPALIVE_ACK`. Wire codec использует версию 3.
- Удалены неиспользуемые UI callbacks и diagnostic mappings, оставшиеся от Morse/HELLO экспериментов.

### 3.2. Единый источник состояния

До очистки одновременно существовали `AcousticConnectionManager` и `AcousticProtocolV2StateMachine`. Это были две модели жизненного цикла с разными наборами состояний. При этом legacy manager влиял не только на диагностику: его состояние участвовало в запуске маяка, UI monitor и реакции на ухудшение качества.

В PR #101:
- `AcousticProtocolV2StateMachine` становится единственным источником состояния соединения.
- UI monitor читает состояния непосредственно из Acoustic v2: DISCOVERY, RENDEZVOUS, CHANNEL_SURVEY, CHANNEL_TRAINING, IDENTIFICATION, KEY_ESTABLISHMENT, CHANNEL_VALIDATION, CONNECTED, RETRAINING, RECOVERY, DISCONNECTED.
- Beacon discovery разрешён только при состоянии DISCOVERY.
- Добавлен явный переход `disconnect()`, очищающий peer, session ID, результаты обучения и флаги identity/keys.
- Удалены `AcousticConnectionManager` и его отдельный набор тестов.

### 3.3. Контроль качества канала

Пассивная оценка качества отделена от управления жизненным циклом. Добавлен `AcousticChannelHealthPolicy` с общими минимальными условиями: число активных поднесущих, SNR и валидность median gain. При ухудшении уже установленного канала используется Acoustic v2 retraining path; второй менеджер состояний не создаётся.

Локальный retraining переводит Acoustic v2 в RETRAINING, закрывает session data gate, отправляет аутентифицированный RETRAIN_REQUEST и продолжает ограниченные повторы только в рамках того же peer/session. После RETRAIN_ACCEPT запускается существующее двустороннее обучение. При истечении попыток выполняется recovery.

### 3.4. Что намеренно сохранено

- DMT/OFDM PHY: sample rate 48 kHz, FFT/CP, набор поднесущих, QPSK, FEC/CRC и кодирование кадров.
- Callsign discovery, rendezvous, channel survey, двустороннее training, identity exchange, key establishment и channel validation.
- Аутентифицированный TDD POLL/ACK, Roger Beep Baofeng и отдельные управляющие тоны.
- UT data gate и криптографическая проверка MC payload.
- Профильные настройки акустического адаптера, автоматическая регулировка усиления и монитор сигнала.

### 3.5. Проверки и ограничения

- Добавлены unit tests для `AcousticChannelHealthPolicy` и явного disconnect в `AcousticProtocolV2StateMachine`.
- CI-фильтры обновлены: удалены ссылки на старые/несуществующие тесты, добавлены тесты Acoustic v2 state machine, keepalive codec, identity transcript и channel health policy.
- Полный CI должен подтвердить компиляцию, полный unit suite, DMT modem tests и подписанную APK сборку.
- Сборка APK и CI не заменяют физический двусторонний тест на двух телефонах.
- До завершения CI и физического теста изменения не считать готовым Test Release.

