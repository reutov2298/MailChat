# SMS adapter — Phase 0: контракт и тестовый стенд

**Статус:** переносится в build 190; контракт и fake-тесты, без Android SMS API и без реальной отправки.  
**База:** текущий `main` на build 190.  
**Назначение:** подготовить SMS как обычный адаптер UT до обращения к Android SMS API.

## 1. Результат фазы

Фаза 0 фиксирует контракт и проверяет его детерминированными unit-тестами. Она не отправляет реальные SMS и не меняет поведение MC.

Добавлено:
- `SmsTransportAdapter` — типизированное расширение общего `UtTransportAdapter`;
- `SmsTransportCapabilities` — профиль кодировок, multipart, delivery reports, SIM и согласия пользователя;
- нормализованные асинхронные события `AdapterEvent.SendProgress`;
- валидация реестра: `TransportFamily.SMS` обязан реализовывать SMS-специализацию;
- fake SMS adapter в unit-тестах, не обращающийся к Android SmsManager, SIM, оператору или сети.

## 2. Место в архитектуре MC / UT

```text
MC
  прикладное сообщение / защита / message ID
          |
          | opaque payload
          v
UT API + UT Core
  Transfer / Outbox / RoutePlanner / TransferCoordinator
          |
          | UtFrame
          v
SmsTransportAdapter
  SMS profile + common adapter contract
          |
          | (реальная Android интеграция появится в следующей фазе)
          v
Android SMS APIs / SIM / carrier network
```

MC не вызывает SMS API напрямую и не передаёт адаптеру открытый текст чата или ключи. SMS-адаптер не читает MC database, контакты, чаты или профили. Адрес получателя доступен адаптеру только как его собственный opaque endpoint.

UT Core остаётся владельцем очереди, политики маршрутизации, срока жизни Transfer, повторов и корреляции ACK. SMS-адаптер сообщает факты SMS-канала и не запускает собственную бесконечную очередь повторов.

## 3. SMS-specific capabilities

`SmsTransportCapabilities` объявляет:

| Поле | Значение |
|---|---|
| `supportedEncodings` | Поддерживаемые SMS text alphabets: GSM-7 и/или UCS-2 |
| `supportsMultipartText` | Может ли реализация отправлять составное текстовое SMS |
| `supportsDeliveryReports` | Может ли запросить/получить отчёт оператора о доставке |
| `supportsSubscriptionSelection` | Может ли выбрать конкретную SIM/subscription |
| `requiresSim` | Нужна ли SIM для этого адаптера |
| `requiresExplicitUserConsent` | Требуется ли явное согласие пользователя перед отправкой |
| `maxPartsPerMessage` | Известный верхний предел частей; null означает, что адаптер не может достоверно объявить предел |

Валидация не допускает пустой набор кодировок, нулевой/отрицательный лимит частей и объявление нескольких частей, если multipart не поддерживается.

### Важные ограничения

- Эти поля описывают возможности адаптера/устройства, а не гарантии оператора.
- GSM-7 размер позже будет считаться в septets; символы extension table занимают два septets.
- UCS-2 вместимость будет считаться в UTF-16 code units.
- Конкретный лимит одного SMS, склеенного SMS и реальное число частей нужно проверять для конкретного API/устройства; не выводить их из обычной длины Kotlin String.
- Тариф и фактическую стоимость SMS нельзя надёжно определить из общего Android API. Адаптер не выдумывает цену; политика согласия и лимитов стоимости будет отдельной частью UT/настроек.

## 4. Общий descriptor для SMS

Для SMS остаётся обязательным обычный `AdapterDescriptor` и `TransportCapabilities`:

- `family = SMS`;
- `canSend` / `canReceive` отражают возможности реализации;
- `supportsDiscovery = false` для базовой SMS-модели: получатель адресуется известным номером, а не поиском соседей;
- `supportsPersistentSession = false`;
- `requiresInternet = false`: SMS не требует IP-интернета, хотя требует доступности сети мобильного оператора;
- `requiresAccount = false` для базового SIM-based Android SMS;
- `requiredPermissions` описывает разрешения конкретной реализации; реальные разрешения пока не добавлены в manifest;
- `maxFrameBytes` относится к байтам UT frame, а не к количеству символов или septets в закодированном SMS. Фактическое преобразование и размерная оценка будут реализованы отдельно.

Реестр проверяет двустороннее соответствие: SMS family реализует `SmsTransportAdapter`, а SMS-specialized adapter не может объявить другую family. Это не даёт случайно зарегистрировать SMS без SMS-профиля.

## 5. Разделение статусов отправки

Ключевое требование: локальное принятие Android API, отправка через оператора, сетевой delivery report и получение пакета приложением — разные факты.

| Событие / уровень | Значение | Что НЕ означает |
|---|---|---|
| `AdapterSendResult.Accepted` | Адаптер локально принял кадр и операцию | Не доказывает отправку оператору |
| `SendProgress(SUBMITTED_TO_NETWORK)` | Android/SMS adapter получил успешный callback отправки в сеть | Не доказывает доставку на телефон получателя |
| `SendProgress(NETWORK_DELIVERY_REPORTED)` | Получен сетевой delivery report, если оператор его предоставляет | Не доказывает, что MC/UT получил или обработал SMS |
| `SendProgress(FAILED)` | Асинхронная отправка завершилась ошибкой; есть нормализованный TransportError | Не обязательно означает постоянную ошибку |
| `ReceiptObserved(PEER_UT_RECEIVED)` | Удалённый UT подтвердил получение кадра | Не означает, что MC расшифровал/принял/показал сообщение |
| `MC_ACCEPTED` / `READ` | Прикладные состояния MC | Адаптер не имеет права их выставлять |

`SendProgress` — общее расширение adapter event API, пригодное не только SMS. `ReceiptObserved` остаётся отдельным событием. TransferCoordinator не должен завершать передачу по одному лишь сетевому delivery report.

### Нормализация ошибок для будущего SMS runtime

| Ситуация | TransportErrorCode |
|---|---|
| Нет SEND_SMS/RECEIVE_SMS permission | `PERMISSION_REQUIRED` |
| SMS API/функция не поддерживается устройством | `UNSUPPORTED` |
| Закодированное сообщение превышает объявленный предел | `TOO_LARGE` |
| Нет подходящей SIM / нет регистрации в сети оператора / временный сбой радио | `TEMPORARY` или `TARGET_UNREACHABLE` в зависимости от причины |
| Ограничение оператора/частоты | `RATE_LIMITED` |
| Некорректный/неразрешённый endpoint | `SECURITY_REJECTED` или `TARGET_UNREACHABLE` |

При временной ошибке адаптер сообщает её UT и не организует неограниченные локальные повторы. Повтором управляет UT Core.

## 6. Fake SMS adapter и unit tests

Файл тестов:

`app/src/test/java/ru/mailchat/ut/SmsAdapterContractTest.kt`

Fake adapter намеренно:
- реализует `SmsTransportAdapter`;
- предоставляет фиксированный descriptor и SMS capabilities;
- возвращает настраиваемый `AdapterSendResult`;
- публикует тестовые `SendProgress` events;
- не вызывает SmsManager и не требует Android Context, разрешений, SIM или физического телефона;
- считает вызовы send, чтобы тест доказал отсутствие отправки при простом discovery/capability query.

Тесты проверяют:
1. Реестр обнаруживает SMS адаптер и его capabilities без отправки.
2. Отсутствие разрешения передаётся как `PERMISSION_REQUIRED`, а не маскируется под успешную отправку.
3. Network delivery report представлен отдельным `SendProgress`, а не peer receipt.
4. Асинхронная ошибка несёт нормализованный TransportError.
5. Невалидный SMS capability profile отвергается при создании.

## 7. Что намеренно НЕ входит в Phase 0

- Android `SmsManager` и отправка реальных сообщений.
- BroadcastReceiver для входящих SMS или статусов отправки.
- Запрос runtime permissions и изменение AndroidManifest.
- Выбор SIM в реальном устройстве.
- Проверка номера/привязка номера к MC-контакту.
- Формат `UTS1|NET|...` и передача открытых IP/портов.
- Бинарная сериализация, Base64URL/GSM-7 encoding и compression.
- Шифрование, подпись, replay protection.
- Реальные carrier delivery reports.
- Автоматический fallback и изменение поведения MC.
- Изменение Gmail, P2P, MainActivity или release version.

## 8. Критерии приёмки Phase 0

- [x] SMS оформлен как специализация общего UT adapter API.
- [x] SMS-specific capabilities типизированы и валидируются.
- [x] Registry отклоняет несовпадающие SMS family / adapter interface.
- [x] Разделены локальное принятие, прогресс сети, delivery report и peer receipt.
- [x] Есть детерминированный fake adapter.
- [x] Есть unit tests на discovery, capability query, ошибки и события.
- [ ] GitHub Actions `testDebugUnitTest` проходит на ветке Phase 0.
- [ ] Результат CI проверен, замечания устранены.

Фаза 0 считается завершённой после зелёного CI и проверки PR. Физические телефоны для этой фазы не нужны.

## 9. Следующая фаза

Phase 1 добавит отдельный debug-only SMS signaling prototype для контролируемого двустороннего обмена публичным/локальным IPv4 и портами. Он останется plaintext, будет ограничен тестовыми устройствами и не сможет отправлять пользовательские MC сообщения. Реальный Android SMS API, SIM и разрешения будут реализованы только в этой следующей фазе.
