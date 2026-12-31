# Контекст чата: акустический UT / DMT-OFDM

**Документ:** `docs/contextchatacustic.md`  
**Дата фиксации:** 2026-12-23  
**Репозиторий:** [reutov2298/MailChat](https://github.com/reutov2298/MailChat)  
**Рабочая ветка:** `test/ut-acoustic-fast-feedback-20261223`  
**Назначение:** перенос подробного рабочего контекста в новый чат. Этот файл — снимок состояния на дату создания, а не замена актуальному коду, CI и `docs/PAMYAT.md`.

---

## 1. Текущая задача

Довести акустический транспорт UT на базе DMT/OFDM до прохождения автоматического двухстороннего эмуляционного теста на двух виртуальных телефонах.

Тест должен:
1. Запустить два экземпляра production-класса `DmtOfdmAudioAdapter`.
2. Пройти полный цикл установления акустического соединения: discovery/beacon, rendezvous, channel survey, channel training, identification, key establishment, channel validation и переход обоих узлов в `CONNECTED`.
3. Передать ровно шесть сообщений в строгой очередности:
   - A → B (сообщение 1)
   - B → A (сообщение 1)
   - A → B (сообщение 2)
   - B → A (сообщение 2)
   - A → B (сообщение 3)
   - B → A (сообщение 3)
4. Для каждого сообщения проверить фактическое получение второй стороной и соответствующее подтверждение доставки.
5. Проверить отсутствие одновременной передачи двух полудуплексных устройств/коллизий.

**Текущий результат: тест не пройден. APK для физического тестирования не публиковать.**

## 2. Обязательные правила работы с проектом

Эти правила пользователь неоднократно и явно устанавливал:

- Перед каждым новым ТЗ и реализацией сверяться с `docs/PAMYAT.md` и последними решениями пользователя.
- Перед каждой новой тестовой APK-сборкой обязательно запускать отдельный двухсторонний эмуляционный тест по сценарию из раздела 1.
- После каждой фактической попытки эмуляции сразу сообщать краткий отдельный отчёт: номер попытки, PASS/FAIL, ключевая причина и метрики.
- Не считать unit-тесты, обычные CI-проверки или сборку APK эмуляционными попытками. Попытка засчитывается только если реально запущен метод двухвиртуального телефона.
- При FAIL анализировать причину, исправлять код и повторять эмуляцию до PASS.
- Не публиковать и не выдавать APK для физических телефонов до PASS полного цикла и всех шести сообщений/подтверждений.
- APK распространять через GitHub **Test Release**, а не через Actions artifacts.
- Перед выдачей APK сверять package/applicationId, подпись/сертификат и versionName/versionCode; версия должна быть выше уже установленной у пользователя.
- Не выполнять merge PR и не закрывать PR без прямого согласия пользователя.
- Сохранять параллельную работу и существующие изменения; работать через ветки/PR, не перетирать чужую работу.
- Пользователь работает с Android + Termux + GitHub, без локального ПК/Gradle. Не предлагать ему локальные сборочные шаги, требующие ПК.
- Давать проверяемые результаты, не утверждать, что что-либо запущено/исправлено/опубликовано, если это не подтверждено инструментами и логами.

## 3. GitHub: текущее состояние веток и PR

Активная ветка:
- `test/ut-acoustic-fast-feedback-20261223`

Открытые draft PR, оба используют одну активную ветку:
- **PR #104** — “UT Acoustic: accelerate two-phone test feedback”  
  https://github.com/reutov2298/MailChat/pull/104  
  Base: `test/ut-acoustic-two-phone-simulation-20261223`
- **PR #105** — “Validation only: UT Acoustic fast-feedback workflow”  
  https://github.com/reutov2298/MailChat/pull/105  
  Base: `validation-base/ut-acoustic-fast-feedback-20261223`

Оба PR намеренно оставлены открытыми и не смержены. Дублирующие PR запускают дублирующие GitHub Actions для одного SHA. Такие дублирующие workflow-запуски не являются отдельными эмуляционными попытками.

Предыдущие PR:
- **PR #101** — cleanup legacy acoustic experiments, ветка `cleanup/ut-acoustic-legacy-experiments-20261223`, base `integration/mc-profiles-on-build111`, открыт и не смержен. Последний известный commit: `1f9c38686da53e7073045925f24ac3415052336d`. CI run `51230567022` прошёл: unit suite, DMT, Acoustic v2 protocol/UT integration tests, signed APK build и identity/signature checks. APK не публиковался.
- **PR #102** — keepalive RX readiness/audit fixes, ветка `fix/ut-acoustic-keepalive-rx-readiness-20261223`, открыт и не смержен. Commit: `c0810579b25274aae4b3539de75b6aab6542eaeb`. CI run `51243058967` прошёл. Собран подписанный APK `ru.mailchat.app`, version `1.2.50`, code `183`, но не публиковался.
- **PR #103** — initial two-phone simulation harness, ветка `test/ut-acoustic-two-phone-simulation-20261223`, draft/open, не смержен.  
  https://github.com/reutov2298/MailChat/pull/103

Необходимо при продолжении проверить фактические текущие head SHA, статусы PR и CI; приведённые сведения — состояние на момент создания этого документа.

## 4. Двухтелефонный эмуляционный стенд

Файл теста:
`MailChat-Android-Project/MailChat/app/src/test/java/ru/mailchat/ut/adapters/audio/AcousticTwoPhoneSimulationTest.kt`

Основной метод:
`twoVirtualPhonesCompleteAcousticV2AndExchangeThreeMessagesEachInStrictTurns`

Стенд использует два production-экземпляра `DmtOfdmAudioAdapter` с внедряемым `AcousticAudioIo` и детерминированным виртуальным PCM point-to-point каналом. Виртуальная шина `VirtualPcmBus` считает PCM-коллизии и максимальное число одновременно передающих узлов.

Критерий прохождения — не просто установление связи: оба телефона должны перейти в `CONNECTED`, после чего пройти все шесть строго чередующихся передач и получить все шесть подтверждений.

## 5. История эмуляционных попыток

Установленный ранее пользовательский счётчик — **попытка №17 последняя на момент этого снимка**. Не увеличивать счётчик за обычные CI, unit tests или дублирующий workflow того же SHA.

Известные результаты:
- **#6** — FAIL. Run `51254027551`, job `158320007368`. Сбой на RENDEZVOUS: A в RECOVERY, B оставался в RENDEZVOUS; 214 PCM-коллизий, одновременная передача.
- **#7** — FAIL. Run `51255824919`, job `158325875753`. Сбой при запуске приёмника B; 3560 PCM-коллизий.
- **#8–#11** — были выполнены на PR #105, но точные результаты/идентификаторы в доступной сводке не сохранились. Не выдумывать детали; при необходимости восстановить по Actions.
- **#12** — FAIL. Run `51262781097`, job `158348604846`. `header_magic_mismatch` на CALLSIGN из-за искусственной тишины между paced PCM-блоками.
- **#13** — FAIL. Rendezvous прошёл, оба телефона дошли до CHANNEL_SURVEY, затем 391 коллизия и recovery. Точная привязка run/job не установлена.
- **#14** — FAIL. Run `51263903687`, job `158352273864`. Оба телефона прошли CHANNEL_SURVEY и вошли в CHANNEL_TRAINING; A перешёл в RECOVERY из-за `roger_beep_not_detected` (таймаут 2.5 секунды); 440 коллизий.
- **#15** — FAIL. Job `158352311526` (run уточнить по Actions). Оба телефона завершили CHANNEL_SURVEY, измерив пять частотных окон в обоих направлениях, затем повторялись recovery; 294 коллизии, CONNECTED не достигнут.
- **#16** — FAIL. Run `51270449064`, job `158375793102`; дублирующий run `51270450440`, job `158375813763` относится к тому же SHA/попытке и не считается отдельной попыткой. Тест упал на ожидании обоих CONNECTED (строка 461 теста); сообщений 0/6, receipts 0/6. Был обнаружен отдельный дефект SNR.
- **#17** — FAIL, после исправления SNR. Отчёт пользователю уже выдан:
  - `REPORT_1` теперь успешно передаётся и принимается;
  - обучение доходит до `REPORT_2` и `ACK_2`;
  - SNR корректно ограничивается до 300 dB;
  - оба телефона не достигают CONNECTED;
  - зарегистрировано 336 коллизий, одновременно передавали два устройства;
  - сообщения 0/6, подтверждения 0/6.
  
  Важно: предыдущая формулировка о проблеме «управления передачей между обучением и тестированием канала» была предварительной гипотезой. Следующий чат обязан проверить полные хронологические логи и код state machine, прежде чем называть её установленной причиной. Не считать коллизии доказанной первопричиной без анализа временной последовательности и sender IDs.

## 6. Уже найденные и внесённые исправления

### 6.1. Переход CHANNEL_SURVEY → CHANNEL_TRAINING и граница хода

Проблема: `CHANNEL_SURVEY` использует отдельный обмен READY/START/PROBE/DONE. Кастомная PCM-передача survey обходит обычный путь packet/Roger marker. Поэтому состояние границы предыдущего радиообмена могло остаться от rendezvous: `lastPeerPacketReceivedAtMs`, Roger timestamp и `lastPeerPacketRequiresRogerBeep`.

Добавлен сброс после успешного survey и до первого `PROBE_1`:
- `lastPeerPacketReceivedAtMs = 0L`
- `lastPeerRogerBeepReceivedAtMs = 0L`
- `lastPeerEndToneReceivedAtMs = 0L`
- `lastPeerPacketRequiresRogerBeep = false`
- диагностическое событие `audio_dmt_peer_turn_boundary_reset`

Есть тестовая проверка, что reset происходит до первого training event. Инвариант также записан в `docs/PAMYAT.md`.

Этот фикс сам по себе не привёл к успешной эмуляции.

### 6.2. SNR в AcousticTrainingCodec

Причина, подтверждённая исходным кодом и логами попытки #16:
- `DmtOfdmAudioAdapter.toTrainingMetrics()` передавал `estimate.estimatedSnrDb` напрямую в `AcousticTrainingCodec.quantize`.
- В безшумном детерминированном виртуальном PCM-канале корректно получался `+Infinity` dB.
- Codec требует конечный SNR, поэтому REPORT encode падал с `IllegalArgumentException: Failed requirement.`
- Из-за этого A принимал `PROBE_1`, но не отправлял `REPORT_1`, после чего B истекал по таймауту.

Исправление уже закоммичено в активную ветку:
- Commit: `4a540494ef4ff1a0c66fd4eb894663214da2899f`
- `AcousticTrainingCodec.kt`: добавлена функция `boundedSnrDb(value: Double)`; NaN → 0, +Infinity → +300, -Infinity → -300, конечное значение ограничивается диапазоном [-300, 300].
- `DmtOfdmAudioAdapter.kt`: `toTrainingMetrics` перед quantize вызывает `boundedSnrDb`.
- `AcousticTrainingCodecTest.kt`: тест `boundsInfiniteAndOutOfRangeSnrForWireEncoding`, проверяющий бесконечности, NaN, значения за пределами диапазона и обычное значение.

Попытка #17 подтвердила, что REPORT_1 проходит и обучение продвигается дальше. Следующая проблема после этого фикса остаётся неустановленной.

## 7. Последний известный CI / workflow

- `.github/workflows/acoustic-fast-check.yml`: `cancel-in-progress: false`, чтобы дублирующий запуск не отменял предыдущий.
- `.github/workflows/android-build.yml`: на активной fast-feedback ветке полный unit suite пропускается до прохождения focused emulation. Добавлен `workflow_dispatch` input `run_full_validation` (по умолчанию false); полный suite на активной ветке запускается только вручную при true. Для остальных веток обычное поведение сохранено.
- Не запускать full validation или APK build до PASS focused two-phone emulation.

Для текущего статуса Actions можно использовать GitHub API:
`https://api.github.com/repos/reutov2298/MailChat/actions/runs?branch=test%2Fut-acoustic-fast-feedback-20261223&per_page=8`

Для расследования нужны инструменты GitHub connector:
- `mcp__GitHub__fetch`
- `mcp__GitHub__fetch_file`
- `mcp__GitHub__fetch_workflow_run_jobs`
- `mcp__GitHub__fetch_workflow_job_logs`
- `mcp__GitHub__fetch_commit_workflow_runs`

При необходимости найти точные имена/схемы функций через `ALL_TOOLS`.

## 8. Следующий конкретный план расследования

1. Проверить актуальный head активной ветки, PR #104/#105 и последние workflow runs. Не полагаться только на снимок из этого документа.
2. Получить полный job log именно focused emulation attempt #17. Не ограничиваться хвостом или усечённым диагностическим массивом.
3. Извлечь события в хронологическом порядке для обоих виртуальных телефонов:
   - все `TRAINING_PROBE_TX`, `TRAINING_REPORT_RX`, `TRAINING_ACK_TX`, `REPORT_2`, `ACK_2`;
   - все state transitions;
   - `audio_dmt_channel_survey_*`;
   - `audio_dmt_peer_turn_boundary_reset`;
   - `RECOVERY`, timeout, Roger Beep, collision и ошибки декодирования;
   - sender/receiver/node IDs и время TX/RX.
4. Прочитать актуальную реализацию training orchestration в `DmtOfdmAudioAdapter.kt` и семантику `AcousticTrainingCodec`. Установить, кто является инициатором/ответчиком и кто обязан продолжать после ACK_2.
5. Проверить, что обе стороны согласованно завершают обучение и начинают IDENTIFICATION / KEY_ESTABLISHMENT. Не предполагать, что получение ACK_2 означает завершение обучения обеими сторонами.
6. Сопоставить логи с кодом, определить точную первопричину, внести минимальный фикс и регрессионный тест. Если меняется проектный инвариант — обновить `docs/PAMYAT.md`.
7. Запустить focused emulation. Только реальный запуск основного двухтелефонного метода считать следующей попыткой. Сразу выдать пользователю короткий отчёт.
8. Повторять цикл до полного PASS всех шести сообщений и шести подтверждений. Только после PASS переходить к полной проверке и подписанной APK-сборке. Не публиковать Test Release без согласованного следующего шага.

## 9. Архитектурные и акустические требования, которые нельзя потерять

- UT — единственный слой всех транспортов; Gmail, P2P и акустический адаптер находятся внутри UT, транспортной логики вне UT не добавлять.
- Акустический адаптер — DMT/OFDM, а не старый Morse/HELLO эксперимент. Legacy Morse/greeting/HELLO/старый `AcousticConnectionManager` были удалены cleanup PR #101.
- Сохранять современные механизмы: rendezvous, channel survey, channel training, identification, key exchange, channel validation, keepalive, Roger Beep и цифровой ROGER.
- Акустический Roger Beep — аудиосигнал границы хода. Цифровой `ROGER` — peer receipt после durable commit в UT Inbox. Это разные механизмы и не заменяют друг друга.
- Не смешивать управление доступом к передаче, физический Roger Beep и цифровые подтверждения доставки.
- Адаптер полудуплексный: не допускать перекрывающихся передач; внимательно проверять переключение TX→RX и право следующей передачи.
- Не возвращать удалённые старые эксперименты ради обхода текущей ошибки.

## 10. Общий контекст пользователя и проекта

- Репозиторий приложения: `reutov2298/MailChat`.
- Отдельный репозиторий диагностики: `reutov2298/MailChat-Diagnostics`; логи находятся в `logs/<installationId>/...log`.
- Android applicationId: `ru.mailchat.app`.
- SDK: compile/target 35, min 26.
- Пользователь тестирует на Android-телефонах; Termux не-root. Нет локального ПК/Gradle.
- Пользователь требует, чтобы при запросе «смотри свежие логи» тщательно проверялись логи обоих телефонов по одному и тому же актуальному build/install context; не выдавать старые логи за свежие.
- Профили MC изолируют чаты, контакты, настройки и UT.
- Основное направление: MC — приложение, UT — все транспорты/адаптеры. Старый прямой путь MC Gmail send/receive подлежит удалению; Gmail остаётся адаптером UT.
- Для будущих задач проекта не делать вид, что физическая проверка заменена эмуляцией: пользователь отдельно требует физические испытания после корректной сборки, но сначала обязательный двухсторонний эмуляционный PASS.

---

## 11. Точка входа для нового чата

В новом чате пользователь должен дать ссылку на этот файл и попросить продолжить работу. Начинать не с повторного пересказа пользователю, а с проверки актуального GitHub состояния и полного расследования попытки #17.

**Ключевой текущий статус одной строкой:** SNR Infinity исправлен (commit `4a540494...`), обучение теперь доходит до `REPORT_2/ACK_2`, но попытка #17 завершилась FAIL: 336 коллизий, оба узла не достигли CONNECTED, сообщений 0/6 и receipts 0/6. APK не публиковать.


---

## 12. Продолжение работы в чате 2026-12-23

### 12.1. Проверка последней эмуляции после снимка

После попытки #17 выполнена следующая реальная двухтелефонная эмуляция — **попытка #18**. Два PR (#104 и #105) запустили одинаковый workflow на одном SHA; это дублирующие запуски одной попытки, а не две отдельные попытки.

- Workflow runs: #52 (51298341665) и #53 (51298346337); job IDs 158466748758 и 158466762060.
- Оба запуска завершились FAIL на ожидании PHONE A CONNECTED.
- PCM collisions: 88; peak simultaneous transmitters: 2.
- Оба телефона завершили CHANNEL_SURVEY и двустороннее DMT training.
- A отправил IDENTITY-KEY_OFFER; A ожидал KEY_ACK 30 секунд и завершился с key_ack_timeout.
- B перешёл в RECOVERY с roger_beep_not_detected.
- В диагностике B зафиксирован audio_dmt_turn_boundary_timeout на 2500 ms, после чего цифровой PACKET_ROGER_BEEP был обнаружен с waitMs=2509. Это подтверждает опоздание маркера примерно на 9 ms относительно старого окна. Само число коллизий не объявляется первопричиной этого конкретного отказа.

### 12.2. Исправление после попытки #18

В активной ветке test/ut-acoustic-fast-feedback-20261223 внесён минимальный фикс:

- DmtOfdmAudioAdapter.kt: ROGER_BEEP_WAIT_TIMEOUT_MS увеличен с 2500 до 5000 ms.
- audio_dmt_turn_boundary_timeout теперь записывает фактический waitedMs и отдельный timeoutMs, а не выдаёт настроенный предел за измеренное время.
- Сохранено обязательное ожидание цифрового маркера; истечение окна по-прежнему переводит сессию в RECOVERY. При отключённом Roger Beep остаётся отдельная 300-ms пауза.
- Обновлены docs/PAMYAT.md и docs/UT_ACOUSTIC_PROTOCOL_V2.md.

Коммиты:
- Source fix: f11f7a9b3df4db71617a4552e04f2920fb4e4bb2
- PAMYAT: 0b25130e1b435dec4630ba750521ddb0bdbf6dab
- Protocol spec: bc3e85a58fe9f60e3eb59a96564341e237d5562f

### 12.3. Следующая эмуляция

После source fix запущены два дублирующих focused workflow на одном commit:
- Run #54: 51299848361, job 158471827533
- Run #55: 51299850396, job 158471834693

На момент обновления документа оба workflow находятся в процессе выполнения; результат ещё не установлен. Их следует считать одной попыткой, а не двумя. Проверить полные job logs после завершения, особенно:
- дошёл ли B до приёма PACKET_ROGER_BEEP до 5 секунд;
- обработал ли B KEY_OFFER и отправил ли KEY_ACK;
- дальнейший ход KEY_CONFIRM / CHANNEL_VALIDATION / CONNECTED;
- число коллизий и maxConcurrentTransmitters;
- шесть сообщений и шесть peer receipts.

**Не запускать полную проверку/сборку APK до PASS focused двухтелефонной эмуляции. Не публиковать Test Release без отдельного согласованного шага.**


### 12.4. Результат эмуляции после фикса 5 секунд — попытка #19

Дублирующие workflow #54 и #55 завершились FAIL (job IDs 158471827533 и 158471834693). Оба лога показывают одинаковый сценарий:
- CHANNEL_SURVEY и двустороннее DMT training завершаются.
- B передаёт финальный TRAINING ACK и переходит в IDENTIFICATION.
- B ждёт Roger-маркер до 5000 ms, затем получает его около 5013–5014 ms — уже после RECOVERY.
- A не получает KEY_ACK (key_ack_timeout, 30 секунд); обмен сообщениями не начинается. PCM collisions: 90, peak simultaneous transmitters: 2.

### 12.5. Установленная причина и исправление

По коду подтверждена причина задержки, более точная, чем прежняя гипотеза о недостаточном тайм-ауте: `AcousticPacketDispatchQueue` использует одного последовательного worker. В `handlePacket` ветка `PACKET_IDENTITY_EXCHANGE` синхронно вызывала `handleIdentityControl`. При обработке KEY_OFFER responder строит KEY_ACK и вызывает `sendIdentityMessage` → `transmitPacket` → `awaitPeerTurnBoundary`, где ожидает Roger-маркер. Но этот маркер тоже поступает через тот же packet-dispatch worker и стоит в очереди за текущим KEY_OFFER. Получается self-deadlock до тайм-аута; затем маркер обрабатывается уже после RECOVERY. Это согласуется с логом: B получает Roger сразу после `audio_dmt_turn_boundary_timeout`.

Внесён фикс в `DmtOfdmAudioAdapter.kt`:
- добавлен отдельный `identityInboundMutex` для упорядоченной обработки входящих identity сообщений;
- `PACKET_IDENTITY_EXCHANGE` теперь запускает `handleIdentityControl` в отдельной coroutine, не блокируя единственный packet-dispatch worker;
- ошибки асинхронной обработки пишутся в `audio_dmt_identity_dispatch_failed`; отмена coroutine пробрасывается штатно.

Commit: `f4a56d1caad72dc82766df74e9a4d619176b073f`.
PR #104 и #105 остаются открытыми и указывают на этот SHA. Автоматические workflow на новом SHA пока не появились в списке commit runs (ни push, ни pull_request); значит этот фикс ещё не прошёл эмуляцию. Не считать его проверенным. Следующее обязательное действие — запустить focused двухтелефонную эмуляцию именно на SHA f4a56d1caad72dc82766df74e9a4d619176b073f и проверить, что B обрабатывает Roger marker независимо от KEY_OFFER handler, отправляет KEY_ACK, затем оба телефона доходят до CONNECTED и обмениваются 6 сообщениями с 6 receipts. До PASS APK/Test Release не выпускать.
