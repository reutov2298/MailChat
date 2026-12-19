# MC — раздел 9: изоляция профилей

**Базовая ветка интеграции:** `fix/upd-04-release-prefilter`  
**Базовая версия:** MC 1.1.78, build 111  
**Рабочая ветка:** `integration/mc-profiles-on-build111`  
**PR:** #45 (Draft; не сливать до завершения этапов и приёмки)

## Цель

Разрешить нескольким независимым Google-аккаунтам работать в одном приложении MC без смешивания локальных данных, OAuth-токенов, криптографических идентичностей, P2P/UT-состояний и фоновых операций.

Профиль — владелец состояния приложения. Email не является идентификатором профиля: один профиль может перепривязать аккаунт, а два профиля не должны объединяться из-за одинакового или сменившегося email.

## Принципы безопасности и миграции

1. У каждого профиля неизменяемый UUID `ProfileId`.
2. Каждая длительная операция получает неизменяемый `ProfileContext` при старте. Она не должна подменять владельца через повторное чтение текущего активного профиля.
3. Первый профиль существующей установки становится legacy owner и продолжает использовать прежние пространства хранения без копирования или удаления данных.
4. Legacy owner нельзя удалить обычной операцией удаления профиля.
5. Новый профиль получает отдельные пространства хранения, ключи шифрования и identity keys.
6. WorkManager jobs и уведомления должны иметь явный ProfileId; старые jobs без ProfileId относятся только к legacy owner.
7. Удаление профиля сначала отменяет его фоновые операции и runtime, затем удаляет запись каталога. Физическая очистка секретов допускается только отдельной проверенной процедурой.
8. Updater, installation ID и installation diagnostics остаются глобальными, если отдельное решение не изменит это правило.

## Этапы реализации

### 9.1 — доменная модель и менеджер профилей

- [x] `ProfileId`, `ProfileRecord`, `ProfileContext`, snapshot и контракт `ProfileStore`.
- [x] `ProfileManager`: создание, выбор, переименование, деактивация и удаление.
- [x] Запрет удаления legacy owner и проверки целостности каталога.
- [x] Unit tests.

### 9.2 — каталог и миграция

- [x] `SharedPreferencesProfileStore`, схема каталога v2.
- [x] Миграция схемы v1 и детерминированное назначение legacy owner.
- [x] Запись каталога подтверждается синхронным commit.
- [x] Существующие сообщения, OAuth-данные и ключи не копируются и не удаляются.

### 9.3 — OAuth и криптографическая идентичность

- [x] Отдельное зашифрованное OAuth-хранилище и MasterKey alias для каждого дополнительного профиля.
- [x] OAuth callback связывается с ProfileId; чужой/непомеченный callback для дополнительного профиля отвергается.
- [x] Отдельные Ed25519 identity, trust и candidate stores.
- [x] Legacy owner использует старые имена хранилищ и прежний MasterKey alias.
- [x] Запрещена тихая генерация новой пары ключей при наличии только одной половины старой пары.
- [x] Unit tests политик хранения.

### 9.4 — локальные данные MC

- [x] `McRepository` принимает явный `ProfileContext`.
- [x] Legacy owner продолжает использовать ровно `mc_local`; данные существующей установки остаются на месте.
- [x] Дополнительные профили используют отдельный файл `mc_local_profile_<UUID>`.
- [x] Разделяются чаты и сообщения, настройки, Gmail History cursors, processed/dedup ledgers, retry/deferred/notification queues, unread/read markers, last chat, fast-poll state и sync lease.
- [x] Блокировки репозитория разделяются по storage namespace.
- [x] Unit tests выбора namespace.
- [x] Проверить полный CI на итоговом commit этапа 9.4 (после интеграции 9.5 общий CI повторно проверяет всю ветку).

**Ограничение:** на этапе 9.4 `MainActivity` и WorkManager ещё не передают `ProfileContext` в репозиторий. Профильный runtime не включён; существующий вызов `McRepository(context)` продолжает вести в legacy store. Это намеренно: нельзя включать переключение профилей до завершения изоляции и последующего подключения всех владельцев фоновых операций.

### 9.5 — интеграция MainActivity и UI state
- [x] При старте MainActivity создать/восстановить каталог и получить один неизменяемый активный ProfileContext.
- [x] Передать этот context в McRepository, McAuth и McIdentity; OAuth callback и криптографическая identity работают в пространстве выбранного профиля.
- [x] Compose UI обёрнут ключом ProfileId: при пересоздании экрана для другого профиля remember-state (выбранный чат, draft и настройки экранов) не переиспользуется.
- [x] Добавлено безопасное внутреннее переключение: сначала commit активного ProfileId в каталог, отмена foreground loops, затем recreate Activity; новый экземпляр повторно строит зависимости из сохранённого профиля.
- [x] В главном списке отображается имя активного профиля.
- [ ] Проверить полный CI на итоговом commit этапа 9.5.

**Ограничение 9.5:** пользовательский экран управления/переключения профилей пока не добавлен — это этап 9.9. До завершения 9.6–9.7 пользовательское переключение не включать.

#### 9.6 — фоновые операции и уведомления
- [x] Добавить ProfileId в WorkManager input/output и уникальные work names для фоновой Gmail-проверки.
- [x] Старые jobs без ProfileId однозначно привязать к legacy owner; неизвестный/повреждённый ProfileId не переключать на активный профиль.
- [x] Передавать неизменяемый ProfileContext в Worker и scheduler; Worker создаёт McAuth, McRepository и McIdentity только для указанного профиля.
- [x] Изолировать sync locks (через profile-scoped mc_local), notification tags/IDs/channels и retry chains по профилю.
- [x] При удалении профиля до удаления записи каталога отменять только его sync job и уведомление.
- [x] Уведомление содержит ProfileId в PendingIntent; открытие уведомления восстанавливает/активирует именно его профиль.
- [ ] Проверить полный CI на итоговом commit этапа 9.6 и проверить поведение на двух физических профилях.

**Границы:** updater, installation ID и загрузка диагностических логов остаются глобальными согласно архитектурному правилу №8. UT WorkManager dispatch/recovery и P2P session/runtime state ещё не изолированы — это этап 9.7. Старые Gmail sync jobs без ProfileId обслуживаются только legacy owner.

#### 9.7 — P2P и UT runtime
- [ ] Изолировать P2P sessions, peer identity/trust, discovery, handshake и runtime state по профилю.
- [ ] Изолировать UT endpoint directory, inbox/outbox, deduplication и transfer jobs по профилю.
- [ ] Запретить доставку/ACK операции от имени другого профиля.

**Подэтап 9.7.1 — P2P runtime и durable session state (реализация начата):**
- [x] `McP2PRuntime` хранит отдельный `McP2PDiagnostics` engine и monitor jobs по ProfileId.
- [x] `McP2PSessionStore` сохраняет handshake replay guard, request/response claims и monitor state в profile-scoped preferences.
- [x] Legacy owner сохраняет прежний файл `mc_p2p_sessions`; дополнительные профили используют `mc_p2p_sessions_profile_<UUID>`.
- [x] MainActivity передаёт один захваченный ProfileContext во все P2P session operations.
- [x] P2P peer trust lookup и UT P2P bridge используют identity/engine выбранного профиля.
- [x] При удалении дополнительного профиля его P2P monitor jobs и engine останавливаются.
- [ ] Проверить unit tests и полный CI на итоговом commit 9.7.1 (последнее исправление вызова `McIdentity` через `mcIdentityForProfile` внесено; проверка ожидается).
- [ ] Проверить P2P между двумя физическими устройствами для legacy и дополнительного профиля.

**Подэтап 9.7.2 — durable UT storage и endpoint directory (CI success):**
- [x] Добавить единый `UtProfileStoragePolicy` для namespace durable UT данных.
- [x] Legacy owner и вызовы без ProfileContext сохраняют прежний каталог `filesDir/ut` и прежний encrypted preferences file `ut_endpoint_directory`.
- [x] Дополнительные профили получают отдельный каталог `filesDir/ut_profile_<UUID>`; внутри него раздельно размещаются FileUtOutboxStore, FileUtInboxStore и FileDeduplicationStore.
- [x] Endpoint directory использует отдельный EncryptedSharedPreferences file и отдельный MasterKey alias для каждого дополнительного профиля.
- [x] McUtRuntimeComposition передаёт один захваченный ProfileContext в endpoint registration/removal и DefaultUtRuntimeFactory.
- [x] Добавлены unit tests для legacy compatibility, независимости namespace и alias.
- [x] CI run `50497393746` на commit `f62e1a7f6cf099e8b178e595853dc9a9b46298ad`: unit tests, signed Test APK build и identity/signature verification — success; публикация APK пропущена.
- [ ] Отдельно проверить отсутствие перекрёстного чтения/записи между двумя профилями.

**Подэтап 9.7.3 — UT WorkManager dispatch/recovery (CI success):**
- [x] `ProfileId` передаётся в inputData новых dispatch/recovery jobs.
- [x] Дополнительные профили получают отдельные unique work names и profile tags; одинаковые transfer ID в разных профилях не конфликтуют.
- [x] Legacy owner сохраняет прежние имена `ut-dispatch-<transferId>` и `ut-outbox-recovery`; jobs без ProfileId разрешаются только в legacy owner, без fallback на активный профиль.
- [x] Worker отвергает malformed/unknown/deleted ProfileId и получает runtime только для разрешённого владельца.
- [x] `McApplication` хранит отдельные runtime instances по ProfileId; factory и MainActivity используют захваченный ProfileContext.
- [x] Удаление дополнительного профиля отменяет его UT dispatch/recovery jobs и удаляет его runtime; глобальный kill switch отменяет jobs всех профилей.
- [x] Добавлены unit tests на legacy compatibility, уникальность имён/tag и независимость legacy-owner resolution.
- [x] CI run `50498109429` на commit `462984422cfa4b239ce1db1530a585b3d3ccb0f5`: unit tests, signed Test APK build и identity/signature verification — success; публикация APK пропущена.
- [ ] Проверить на двух устройствах параллельные передачи и отсутствие перекрёстного dispatch/recovery.

Не включать пользовательское переключение профилей до завершения всего этапа 9.7 и этапа 9.9.
- [ ] Сохранить совместимость текущих Gmail и direct P2P путей.

#### 9.8 — миграция и совместимость

**Подэтап 9.8.1 — защита legacy ownership и совместимости storage namespaces (CI success):**
- [x] Добавлены regression tests, фиксирующие исторические namespaces `mc_local`, `mc_auth`, `mc_identity`, `mc_p2p_sessions`, `ut` и `ut_endpoint_directory`, а также прежний выбор default MasterKey для legacy owner.
- [x] Проверено, что конструкторы/политики без ProfileContext продолжают обращаться к прежним namespaces.
- [x] Добавлен тест каталога без legacy marker: активный профиль остаётся активным, а legacy ownership детерминированно назначается самому старому профилю.
- [x] Добавлен tie-break по ProfileId при одинаковом `createdAt`.
- [x] Проверить unit tests, signed Test APK build и identity/signature verification на итоговом CI commit `f22402cc2cd9ea13fd62d69242fbdb87b3ab51a8` (run `50499250917`, success).

**Подэтап 9.8.2 — регрессионная проверка обновления старой установки (CI success):**
- [x] Добавлен Robolectric-сценарий, моделирующий установку до появления профилей: исторические SharedPreferences и файлы UT существуют, каталог профилей отсутствует.
- [x] Проверяется, что первый запуск создаёт ровно один активный профиль и назначает его владельцем прежних хранилищ.
- [x] Проверяется сохранность контрольных данных в `mc_local`, `mc_auth`, `mc_identity`, `mc_p2p_sessions`, `ut_endpoint_directory` и файла в `filesDir/ut`.
- [x] Проверяется отсутствие копирования контрольных данных в namespace дополнительного профиля и идемпотентность повторного запуска.
- [x] CI run `50500911788` на commit `f6affec392da805768261dfbfb49efe1f705f636`: unit tests, signed Test APK build и identity/signature verification — success; публикация APK пропущена.
- [ ] Отдельно выполнить обновление поверх реальной установки build 111 без очистки данных; это физическая проверка и не заменяется Robolectric/CI.

- [ ] Проверить обновление существующей установки без очистки данных.
- [ ] Подтвердить сохранность Google account, MC address, chats/messages, Ed25519 identity, settings, installation ID и public key.
- [ ] Проверить восстановление старых незавершённых Gmail/UT jobs без ProfileId и сохранность Gmail History/notification cursor state.

**Подэтап 9.8.3 — восстановление старых фоновых заданий (реализация внесена; CI success):**
- [x] Старые Gmail jobs без ProfileId остаются привязаны только к legacy owner; неизвестный явный ProfileId не получает fallback.
- [x] При старте UT выбирается восстановление и для активного профиля, и отдельно для legacy owner, если это разные профили.
- [x] Legacy UT recovery сохраняет прежнее unique work name `ut-outbox-recovery`; новые recovery requests получают явный ProfileId.
- [x] Добавлены unit tests: legacy owner восстанавливается при активном дополнительном профиле; активный legacy owner не дублируется.
- [x] Проверить unit tests, signed Test APK build и identity/signature verification на CI (run `50501460124`, commit `80efcd01643f295a12d10f05eaeb2ead3dbf2d8e`).
- [ ] Проверить upgrade-переход на устройстве с существующими незавершёнными Gmail/UT jobs и подтвердить восстановление курсоров/Outbox.

**Подэтап 9.8.4 — восстановление повреждённого каталога профилей (CI success):**
- [x] Добавлена независимая резервная копия каталога в SharedPreferences-файле `mc_profile_catalog_backup`.
- [x] Резервная копия фиксируется до записи основного каталога; обе записи используют синхронный commit.
- [x] При повреждении основного JSON или полном отсутствии основной записи каталог восстанавливается из валидной резервной копии с сохранением active ProfileId и legacy owner.
- [x] После восстановления резервная копия нормализуется до актуальной схемы v2.
- [x] При повреждении обеих копий приложение завершается с явной ошибкой; новый профиль и новые ключи автоматически не создаются.
- [x] Неизвестная (в том числе более новая) версия схемы отклоняется без отката к старой копии.
- [x] Добавлены четыре Robolectric tests: восстановление после повреждения primary, восстановление при отсутствии primary, fail-closed при повреждении обеих копий, отказ от rollback неизвестной схемы.
- [x] Проверить unit tests, signed Test APK build и identity/signature verification на CI (run `50503796679`, commit `ffa972bc2f5b78159cfe64e0b2ec1eeee4f7a99e`).
- [ ] Проверить сценарии повреждения каталога на физическом устройстве; тестировать только на отдельной тестовой установке/копии данных.
- [x] При чтении валидного основного каталога создавать отсутствующую резервную копию и обновлять устаревшую/повреждённую копию.
- [x] Добавить Robolectric tests на создание отсутствующей резервной копии и обновление устаревшей копии.

**Подэтап 9.7.4 — регрессионные тесты изоляции P2P/UT и защита replay ledger (CI success):**
- [x] Добавлены Robolectric tests на независимость P2P request claims, monitor state и handshake replay ledger между двумя дополнительными профилями.
- [x] Добавлены проверки, что повреждение `session_states_v2` или `consumed_handshake_offers_v1` приводит к отказу операции только в соответствующем профиле и не затрагивает другой профиль.
- [x] Повреждённый JSON replay ledger больше не трактуется как пустой: операция отклоняется fail-closed, повреждённая запись не перезаписывается пустым состоянием.
- [x] Добавлен тест реальных файловых UT Outbox/Inbox/Dedup stores: одинаковые TransferId и разные payloads не приводят к пересечению данных между legacy owner и дополнительными профилями.
- [x] CI run `50504589748` на commit `873d5399208fc5e559239a49f8c12b88e8382bb9`: unit tests, signed Test APK build и identity/signature verification — success; публикация APK пропущена.
- [ ] Проверить P2P/UT изоляцию между двумя физическими устройствами и разными профилями.

#### 9.9 — управление профилями

**Подэтап 9.9.1 — экран списка профилей (CI success):**
- [x] Добавлен переход из настроек на отдельный экран со списком профилей.
- [x] Для каждого профиля показывается имя; для активного — отметка «Активен» и Google account текущего ProfileContext.
- [x] Legacy owner явно помечается как основной профиль прежней установки.
- [x] Экран не открывает OAuth-хранилища неактивных профилей.
- [x] CI run `50505701204` на commit `721c7fc267bdf1b1fbcd17c5474ddc65fe64a2f5`: unit tests, signed Test APK build и identity/signature verification — success; публикация APK пропущена.
- [ ] Проверить экран на физическом устройстве.

**Подэтап 9.9.2 — создание дополнительного профиля (CI success):**
- [x] Добавлена форма создания с названием профиля (до 64 символов) и проверкой непустого значения.
- [x] Новый профиль получает новый UUID и отдельный UT namespace; его OAuth, identity, локальные данные и durable UT storage создаются только при последующем использовании.
- [x] Создание дополнительного профиля не меняет текущий active ProfileId и не открывает его OAuth-хранилище.
- [x] Если в каталоге временно нет active ProfileId, создание дополнительного профиля не назначает его активным; startup policy восстанавливает legacy owner.
- [x] Добавлены unit tests на сохранение active profile, legacy owner и изолированных namespace.
- [ ] Проверить создание профиля на физическом устройстве.

**Подэтап 9.9.3 — ручное переключение и защита от устаревшего notification Intent (build 114):**
- [x] Ручное действие «Переключить» включено для контролируемой приёмки; полная приёмка изоляции на двух физических устройствах остаётся незавершённой.
- [x] Profile ID из Intent применяется только при явном action `OPEN_FROM_NOTIFICATION_ACTION`; обычный launch/recreate игнорирует профильный extra.
- [x] В `onCreate` и `onNewIntent` Activity сохраняет чистый launch Intent без одноразовых notification extras, поэтому `recreate()` не может повторно применить старую цель уведомления.
- [x] Перед пересозданием Activity проверяется фактически сохранённый active ProfileId; при несовпадении переключение прекращается с диагностикой.
- [x] Добавлены структурированные события запроса, commit, recreate и проверки активного профиля; события содержат from/to и action входящего Intent.
- [x] Добавлены unit tests политики применения notification extra: только явный notification action, игнорирование обычного launch/recreate и пустого extra.
- [ ] Проверить ручное переключение в обоих направлениях на физическом устройстве и приложить свежий журнал.
- [ ] Завершить двухустройственную приёмку этапа 9.10.

**Подэтап 9.9.4 — переименование и безопасное удаление (CI success):**
- [x] Добавлено переименование профиля; ProfileId, UT namespace, legacy ownership и active selection не меняются.
- [x] Удаление доступно только для неактивного дополнительного профиля. Активный профиль и legacy owner защищены на уровне UI и ProfileManager.
- [x] Перед необратимым удалением показывается подтверждение с перечислением удаляемых данных.
- [x] Перед удалением каталожной записи отменяются и ожидаются Gmail WorkManager chain и UT dispatch/recovery jobs, удаляется уведомление и его канал, останавливаются UT runtime и P2P engine/monitor jobs.
- [x] После удаления записи каталога очищаются только namespaces удаляемого ProfileId: `mc_local_profile_<UUID>`, `mc_auth_profile_<UUID>`, `mc_identity_profile_<UUID>`, `mc_p2p_sessions_profile_<UUID>`, `ut_endpoint_directory_profile_<UUID>`, `filesDir/ut_profile_<UUID>` и отдельные Android Keystore aliases.
- [x] Ошибки очистки возвращаются в UI и фиксируются в журнале; удаление legacy/global storage запрещено.
- [x] Добавлены Robolectric tests на избирательную очистку, сохранение данных legacy/соседнего профиля, защиту legacy owner и порядок отмены jobs/очистки.
- [x] CI run `50506759284` на commit `27024a330428747cf70a7ba98cfaa4bea9b0dc08`: unit tests, signed Test APK build и identity/signature verification — success; шаги публикации пропущены.
- [ ] Проверить переименование и удаление дополнительного профиля на физических устройствах.

#### 9.10 — приёмка на физических устройствах
- [ ] Обновить существующую установку поверх build 111, не очищая данные.
- [ ] Проверить сохранность legacy account, MC address, chats/messages, Ed25519 identity, settings, installation ID и public key.
- [ ] На двух телефонах создать независимые профили и войти в разные Google accounts.
- [ ] Проверить отправку/приём Gmail и P2P в каждом профиле.
- [ ] Переключить профили и убедиться, что чаты, draft, cursors, ключи и статусы не смешиваются.
- [ ] Закрыть приложение принудительно и проверить восстановление активного профиля.
- [ ] Проверить фоновые jobs и уведомления для активного и неактивного профилей.
- [ ] Удалить дополнительный профиль и убедиться, что legacy owner и его данные не повреждены.
- [ ] После успешной проверки включить ручное переключение в UI.

## Текущий статус и ограничения

- Этапы 9.1–9.8.4 и регрессионный подэтап 9.7.4 реализованы и CI-проверены; автоматические части 9.8.2/9.8.3 также CI-проверены.
- 9.9.1–9.9.4 реализованы; последний CI run `50506759284` завершился success: unit tests, signed Test APK build, package identity и подпись проверены.
- Ручное переключение в UI включено для контролируемой проверки; build 114 содержит защиту от stale notification Intent и диагностические события. Полная физическая приёмка изоляции на двух устройствах не завершена.
- Физическая проверка P2P/UT, upgrade поверх build 111 и сценариев восстановления каталога остаётся обязательной; полная приёмка описана в 9.10.
- PR #45 Draft, не слит. `main` не менялся.
- VersionName/versionCode не повышались; APK не публиковался в Test Release. Подписанный Test APK создавался только внутри CI для проверки.


#### 9.11 — срочная доработка интерфейса менеджера обновлений (build 115)

- [x] Кнопка показывает реальный прогресс скачивания APK: заполнение слева направо по числу загруженных байтов.
- [x] После завершения загрузки кнопка меняет текст на «Установить обновление» и использует сохранённый APK без повторной загрузки.
- [x] APK записывается потоково во временный файл; SHA-256 вычисляется в процессе загрузки, затем выполняются существующие проверки пакета и подписи.
- [x] Сохранённое ожидающее обновление восстанавливает состояние кнопки после повторного запуска приложения.
- [ ] Проверить визуальный прогресс, завершение и установку на физическом устройстве.
