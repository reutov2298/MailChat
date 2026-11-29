# MC — Android application 1.1.10

Тестовая сборка MC для Android. Application ID: `ru.mailchat.app`; versionCode: `43`; versionName: `1.1.10`.

## Что изменено в 1.1.10

### Обработка удаления писем Gmail

- Gmail History запрашивает события добавления, окончательного удаления и добавления системной метки `TRASH`.
- Если письмо удалено или перемещено пользователем в корзину до синхронизации, его Gmail ID не передаётся на загрузку MIME и фиксируется как разрешённое событие удаления.
- Если пользователь переместил письмо в корзину уже после ответа History API, но до batch-загрузки, MC проверяет системную метку `TRASH` в ответе `messages.get` и пропускает импорт такого письма.
- Если письмо исчезло между получением списка ID и загрузкой, оно считается удалённым только при подтверждённом HTTP 404 соответствующего batch-подзапроса.
- Неполный batch-ответ, сетевые ошибки, HTTP 401/403/429 и серверные ошибки не трактуются как удаление; очередь остаётся незавершённой, а History cursor не продвигается.
- Если пользователь удалил письмо после загрузки, но до установки метки MC, HTTP 404 при изменении меток принимается как подтверждённое удаление. Уже сохранённая локальная копия MC сохраняется.
- Удаление письма в Gmail не удаляет сообщение из локальной переписки MC.
- Одновременное наличие одного ID в событиях добавления и удаления разрешается в пользу удаления; ID не загружается повторно.
- В логах фиксируются ID удалённых писем, количество запрошенных/полученных/удалённых ID и примеры оставшихся необработанных ID. Тексты писем и OAuth-токены не логируются.
- Добавлена отдельная чистая политика обработки History ID, покрытая модульными тестами для одиночного, массового и полного удаления, HTTP 404, временных ошибок и продвижения cursor.

## Что изменено в 1.1.9

### Надёжность Gmail History и повторная обработка

- Полученные из Gmail History ID сохраняются в отдельную локальную очередь для каждого Gmail-аккаунта до завершения обработки.
- History cursor продвигается только когда очередь потенциально входящих сообщений полностью разрешена.
- Письмо с признаками MC, которое не прошло разбор или проверку, не помечается обработанным; синхронизация завершается ошибкой и повторяет попытку, сохраняя прежний cursor.
- Обычные письма, достоверно не относящиеся к MC, отмечаются как пропущенные, чтобы не блокировать History cursor.
- Gmail ID, которые уже отсутствуют в Gmail (внутренний HTTP 404 при загрузке), считаются разрешёнными удалёнными событиями.
- Локальное сохранение переписки и отметка обработанного Gmail ID выполняются синхронно через SharedPreferences commit до продвижения cursor.
- Повторная обработка проверяет существующие MC messageId и messageVersion; повторное получение не создаёт дубликаты.
- При исключениях проверки записывается тип, безопасное диагностическое сообщение и ограниченный stack trace без содержимого письма и секретов.
- Повторные попытки проверки ошибочного MC-сообщения используют сохраняемый экспоненциальный backoff от 30 секунд до 6 часов; состояние переживает перезапуск приложения.
- Временные сетевые ошибки повторяются для идемпотентных GET-запросов и read-only Gmail batch-запросов. Запрос отправки письма автоматически не повторяется после неоднозначной сетевой ошибки, чтобы не создавать дубликаты.
- Диагностика отдельно показывает наличие подписи в MIME-заголовке и в необязательном видимом блоке MC DATA; дополнительно фиксируются MIME-типы и размеры структуры письма.
- Фоновая и ручная синхронизация используют одинаковое правило: не продвигать cursor при необработанном MC-сообщении.

## Что изменено в 1.1.8

### Отображение технической информации в письме

- В настройках добавлен флажок «Показывать техническую информацию в письме»; по умолчанию он снят.
- При включённом флажке тело письма содержит сначала пользовательский текст, затем блок `BEGIN/END MC DATA`.
- При выключенном флажке тело письма содержит только пользовательский текст.
- Протокольные поля MC, включая `X-MC-Text-Base64`, всегда передаются в MIME-заголовках независимо от настройки.
- Получатель обрабатывает сообщения по MIME-заголовкам; видимый блок в теле необязателен. Сохраняется совместимость со старыми письмами, в которых технический блок присутствует в теле.
- При наличии блока его значения сверяются с MIME-заголовками; расхождения приводят к отклонению письма.

## Что изменено в 1.1.7

### Gmail transport and synchronization

- Основная синхронизация переведена на Gmail API `users.history.list`: приложение получает идентификаторы новых сообщений после сохранённого `historyId`, а не выполняет повторный поиск по всему временному диапазону.
- Полный MIME-контент запрашивается только для новых Gmail ID, которых ещё нет в локальном списке обработанных. Это правило действует и для восстановительного поиска: он постраничный, а обработанные ID исключаются до загрузки MIME-контента.
- Batch-загрузка ограничена небольшими группами сообщений, чтобы уменьшить пиковую нагрузку.
- `historyId` и ID метки MC хранятся отдельно для каждого Gmail-аккаунта. `historyId` сохраняется только после успешной обработки набора. При HTTP 404 (устаревшая история) используется постраничный восстановительный поиск по прежней контрольной дате; после него сохраняется новая точка истории.
- Первое подключение сохраняет текущую точку Gmail History и не импортирует старую почту. Для аккаунтов, уже подключённых до обновления, первый запуск выполняет однократную миграционную выборку по прежней временной контрольной точке.
- HTTP 429 и распознаваемые quota/rate-limit ответы HTTP 403 повторяются с экспоненциальной задержкой и случайным разбросом; если сервер присылает `Retry-After`, задержка учитывает это значение. Ошибки авторизации HTTP 401 по-прежнему обрабатываются обновлением OAuth-токена.
- Повторные запросы ручной синхронизации объединяются: во время активной синхронизации допускается не более одного дополнительного цикла.
- Foreground и WorkManager используют общий локальный lock.

### Gmail label MC

- При подключении аккаунта приложение проверяет наличие метки `MC` и создаёт её, если она отсутствует.
- После проверки подписи и сохранения входящего сообщения в локальную базу приложение добавляет метку `MC` и удаляет системные метки `INBOX` и `SPAM`.
- Успешно отправленные письма MC получают метку `MC`; системная метка `SENT` сохраняется.
- Письма не перемещаются в корзину и не удаляются автоматически.
- Если пользователь удалит метку `MC`, приложение обнаружит невалидный label ID при следующем изменении сообщения, создаст метку заново и сохранит новый ID.
- Обычные письма, не прошедшие проверку MC, не архивируются и не получают метку MC.

### Gmail conversation threads

- При отправке MC формирует RFC-заголовок `Message-ID`; при ответе добавляет `In-Reply-To` и `References` на последнее известное сообщение диалога.
- Если для текущего аккаунта уже известен Gmail `threadId`, он передаётся в запрос отправки.
- `threadId` и последний RFC Message-ID хранятся отдельно для каждого почтового аккаунта и диалога.
- Входящие сообщения обновляют локальную привязку к Gmail Thread.
- Если Gmail не принимает сообщение в существующую цепочку, это не должно отменять саму отправку MC.

### Local state and safety

- Локальная база MC остаётся основным хранилищем переписок.
- Gmail ID исходящего сообщения помечается обработанным, чтобы синхронизация не пыталась импортировать собственное письмо обратно как входящее.
- Входящее сообщение сначала сохраняется локально, затем маркируется в Gmail и только после этого отмечается обработанным.
- OAuth scopes не расширялись: используются уже существующие `gmail.modify` и `gmail.send`.
- OAuth-токены, подписи и содержимое переписки не должны попадать в диагностические логи.

## Известные ограничения

- Gmail может объединить сообщения в цепочку только при соблюдении собственных правил threading (совпадающая тема, корректные RFC-заголовки и локальный для аккаунта threadId). Поэтому группировка гарантируется приложением как best effort, а не для каждого внешнего почтового клиента.
- Миграционная и восстановительная выборка пока ограничена 50 кандидатами за один запрос; это сохраняет прежнее ограничение прототипа. При очень большом накопившемся объёме писем может потребоваться несколько циклов или отдельная постраничная миграция.
- SharedPreferences JSON пока остаётся локальным хранилищем; Room не внедрён.
- Подтверждения доставки ACK и двух галочек пока нет. Состояние отправки в Gmail не является подтверждением получения сообщения адресатом.
- FCM, Gmail Watch, Pub/Sub и Cloud Functions не настроены.
- WorkManager ограничивает периодическую задачу минимум 15 минутами; при открытом приложении работает отдельная foreground-проверка.
- Первый контакт использует TOFU для публичного ключа. Ed25519 подтверждает целостность относительно полученного ключа, но сам по себе не подтверждает личность владельца Gmail-адреса.
- Текст сообщения не зашифрован сквозным шифрованием. Не использовать тестовую версию для конфиденциальной переписки.

## Planned: MC delivery confirmation (not implemented)

The future delivery-receipt flow is planned as a transport-independent MC protocol feature. It is intentionally not part of the current implementation.

- The recipient creates a service message of type `DELIVERY_RECEIPT` only after the incoming MC message has passed protocol/signature validation and has been durably saved to the recipient's local storage.
- The receipt identifies the original message using its stable `messageId` and includes the sender and recipient identities, a unique receipt ID and delivery timestamp.
- The receipt is authenticated (signed by the recipient) and sent back through any available MC transport. It must not depend specifically on Gmail.
- The sender validates the receipt signature and identities, matches the original `messageId`, then changes that outgoing message to `DELIVERED`.
- Receipt processing is idempotent: duplicate receipts do not create duplicate state changes or messages.
- Receipts are kept in a durable retry queue and retried after temporary transport or recipient/sender unavailability.
- A receipt means only that MC on the recipient's device successfully validated and saved the message. It is not a read receipt; opening/reading the message would require a separate future mechanism.
- Until this feature is implemented, the single checkmark means only that Gmail accepted the send request. The UI's `DELIVERED` state must not be interpreted as a working remote-delivery confirmation.

## OAuth configuration

1. В Google Cloud Console включить Gmail API и настроить OAuth consent screen.
2. Если приложение находится в режиме Testing, добавить тестируемые Gmail-аккаунты в список test users.
3. Использовать OAuth Android client для package name `ru.mailchat.app` и соответствующего signing certificate.
4. В GitHub repository Actions variables должна существовать переменная `GOOGLE_OAUTH_CLIENT_ID`.
5. Не добавлять OAuth client secret в APK или исходный код.

Текущая версия не запрашивает дополнительных OAuth-разрешений по сравнению с предыдущей сборкой.

## Build and artifact

GitHub Actions workflow: `.github/workflows/android-build.yml`.

- JDK 17
- Gradle 8.9
- Build task: `gradle testDebugUnitTest` followed by `gradle assembleDebug`
- Проверяется applicationId, versionName, versionCode и постоянная подпись APK.
- Artifact name: `MC-1.1.11-build44`
- В архиве находится `app-debug.apk`.

Для подписанной сборки в repository secrets должны быть заданы `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` и `KEY_PASSWORD`.

## Test checklist for 1.1.10

1. Один Gmail ID присутствует в `messagesAdded` и затем удалён: он не загружается, отмечается обработанным, cursor продвигается после разрешения остальных ID.
2. Удалено несколько писем до синхронизации: все соответствующие ID корректно пропускаются.
3. Пользователь очистил почтовый ящик: массовые события удаления не блокируют синхронизацию.
4. Письмо перемещено в Gmail Trash до запроса History: событие добавления метки `TRASH` предотвращает импорт удалённого письма.
5. Письмо перемещено в Trash после ответа History API, но до batch-загрузки: поле `labelIds` содержит `TRASH`, письмо пропускается.
6. Письмо окончательно удалено между получением History ID и batch-загрузкой: подтверждённый HTTP 404 считается обработанным.
7. Письмо удалено после загрузки, но до установки метки MC: HTTP 404 при `messages.modify` не блокирует cursor; сохранённая локальная копия MC остаётся.
8. Проверить, что неполный batch-ответ, неожиданные/повторные ID и любой не-404 статус не маскируются под удаление.
9. Проверить HTTP 401, 403, 429, 5xx и сетевую ошибку: ID остаётся необработанным, cursor не меняется.
10. Проверить повторную обработку одних и тех же ID: дубликаты локальных сообщений не создаются.
11. Проверить, что удаление письма в Gmail не удаляет сохранённое сообщение из локального чата MC.
12. Проверить, что cursor продвигается только после обработки или подтверждённого удаления всех pending ID.
13. Запустить `gradle testDebugUnitTest` followed by `gradle assembleDebug`; все unit-тесты должны пройти до сборки APK.

## Test checklist for 1.1.9

1. Получить входящее корректное MC-сообщение: оно сохраняется, получает метку MC и удаляется из очереди pending.
2. Получить обычное письмо без признаков MC: оно пропускается без изменения меток и не блокирует cursor.
3. Проверить MC-письмо с некорректным Base64 в профильном поле: Gmail ID остаётся в pending, cursor не меняется, в логах есть тип исключения и stack trace.
4. После исправления/повторной доступности письма проверить автоматический повтор и успешное продвижение cursor.
5. Отключить сеть во время синхронизации, затем восстановить её: pending ID обрабатываются после восстановления.
6. Принудительно закрыть приложение между получением ID и обработкой: pending очередь сохраняется после перезапуска.
7. Смоделировать повторную загрузку уже сохранённого MC messageId: дубликат не создаётся.
8. Проверить письмо с техническим блоком в теле и письмо только с MIME-заголовками: оба корректно диагностируются и принимаются при валидной подписи.
9. Проверить одинаковое поведение ручной и фоновой синхронизации.
10. Убедиться, что cursor не продвигается при ошибке обработки MC и продвигается после разрешения всех pending ID.

## Test checklist for 1.1.8

1. Убедиться, что после чистой установки флажок «Показывать техническую информацию в письме» снят.
2. Отправить сообщение с выключенным флажком: в Gmail видно только пользовательский текст; получатель MC принимает сообщение и подтверждает подпись.
3. Включить флажок и отправить сообщение: в теле письма сначала пользовательский текст, затем технический блок MC; получатель принимает сообщение.
4. Проверить отправку и приём при разных настройках на двух устройствах.
5. Убедиться, что старые письма с техническим блоком в теле по-прежнему принимаются.
6. Изменить значение поля в видимом блоке, не меняя заголовок: письмо должно быть отклонено.

## Test checklist for 1.1.7

1. Подключить два Gmail-аккаунта на двух Android-устройствах.
2. Убедиться, что в обоих ящиках существует метка `MC`.
3. Отправить несколько сообщений в одном диалоге в обе стороны; проверить Gmail Thread и локальную переписку.
4. Проверить, что входящие сообщения MC получают метку `MC` и исчезают из обычных «Входящих».
5. Проверить, что отправленные сообщения остаются в «Отправленных» и также имеют метку `MC`.
6. Проверить, что обычные письма не меняются.
7. Несколько раз быстро запустить ручную синхронизацию; убедиться, что циклы не накладываются.
8. Проверить повторную синхронизацию без повторной загрузки уже обработанных сообщений.
9. Удалить метку `MC` вручную и проверить её автоматическое восстановление.
10. Проверить восстановительный сценарий при устаревшем History cursor.
11. Проверить логи на наличие HTTP 403/429, задержек повторных попыток и отсутствия токенов/текста писем.



## Rejected incoming MC messages and support diagnostics (1.1.11)

- A message recognized as MC but rejected by local protocol or cryptographic verification is not inserted as a normal chat message.
- The sender's chat receives a durable warning entry showing the reason, stable error code and Gmail message ID. If the sender address cannot be extracted, the entry is placed in the local **Ошибки обработки** chat.
- The entry has a **Скопировать для техподдержки** action. The copied report contains the error code, human-readable reason, Gmail ID and bounded technical diagnostics. It does not contain the message body, OAuth tokens, private keys, raw public keys or raw signatures.
- The Gmail ID is recorded in a separate per-mailbox rejected/quarantine set, the warning entry is persisted, and only then is the ID marked processed and removed from the pending queue. Repeated processing is idempotent.
- Local verification failures (malformed Base64, missing/invalid fields, unsupported protocol values, invalid public key or failed Ed25519 signature) are terminal rejections. Gmail API, network and storage failures remain retryable and continue to block cursor advancement until resolved.
- MIME transport whitespace (space, tab, CR and LF) is removed only inside Base64-encoded transport fields. The field-specific alphabet and padding are validated before decoding. Canonical signed content is not normalized or weakened.
- Manual and WorkManager synchronization use the same rejection and quarantine behavior.

### Test checklist for 1.1.11

1. Valid Base64 public key, signature, text and profile fields still verify.
2. MIME folding in Base64 fields is normalized without changing the signed canonical payload.
3. Illegal alphabet characters, impossible Base64 lengths and invalid padding are rejected with a field-specific diagnostic.
4. Invalid Ed25519 signatures and malformed public keys are never accepted as chat messages.
5. A rejected incoming message creates one warning entry in the sender's chat and survives application restart.
6. The warning entry's copy action includes error code, reason, Gmail ID and safe diagnostics, but no message content or secrets.
7. Reprocessing the same Gmail ID does not create another warning entry.
8. A durably quarantined Gmail ID is removed from pending and no longer blocks History cursor advancement.
9. Network/API/storage failures remain retryable and do not become quarantined terminal errors.
10. Foreground and WorkManager synchronization produce the same result.
11. Run all unit tests before APK assembly; verify the APK package, version and permanent signing certificate.
