# Документация MC / UT

Эта директория является источником архитектурных решений, требований, планов миграции и текущего технического состояния проекта MC / UT.

**Перед любой новой задачей по разработке обязательно прочитать [руководство по продолжению разработки](AI-DEVELOPMENT-GUIDE.md).** Оно указывает, какие документы читать для разных типов изменений, как проверять ветку и как не нарушать границы MC/UT.

## Архитектурная основа
- [Обзор архитектуры MC и UT](architecture/overview.md)
- [Границы ответственности MC / UT / Adapter](architecture/boundaries.md)
- [Архитектурные принципы](architecture/principles.md)
- [Общий контракт транспортного адаптера UT](architecture/transport-adapter-contract.md)

## Реализация UT Core
- [Внутренняя структура UT Core](architecture/ut-core-design.md)
- [Маршрутизация и диспетчеризация UT](architecture/ut-core-routing-and-dispatch.md)
- [План миграции MC на UT](architecture/migration-plan.md)

## Исследование транспортов
- [Требования к поиску и оценке транспортов](transports/discovery-requirements.md)
- [SMS как транспорт и сигнальный канал](transports/sms.md)
- [Автономная mesh-сеть UT](transports/mesh-network.md)
- [Почта Mail.ru как кандидат UT](transports/mailru-mail.md)
- [Яндекс Почта как кандидат UT](transports/yandex-mail.md)
- [Telegraph как кандидат UT](transports/telegraph.md)
- [Комментарии YouTube как кандидат UT](transports/youtube-comments.md)
- [Комментарии Drom.ru как кандидат UT](transports/drom-comments.md)
- [Реализация Gmail и прямого P2P адаптеров v1](transports/gmail-p2p-adapters-v1.md)
- [Интеграция MC ↔ UT v1](architecture/mc-ut-integration-v1.md)
- [Шифрование MC, UT-пакеты и MIME-представление Gmail](architecture/mc-encryption-ut-gmail-envelope.md)

Спецификации конкретных транспортов должны добавляться в `docs/transports/` с указанием статуса, API/механизма, ограничений, угроз, плана PoC и измеримых критериев приёмки.

## План и непрерывность разработки
- [Пошаговый план до первой интеграционной APK MC + UT](ut-first-apk-plan.md)
- [Общая дорожная карта MC / UT](roadmap.md)
- [Руководство для AI и разработчиков](AI-DEVELOPMENT-GUIDE.md)

## Правила статусов
Различать:
- **предложено** — идея обсуждается;
- **согласовано** — направление утверждено;
- **реализовано** — код добавлен;
- **проверено CI** — тесты/сборка прошли;
- **проверено на устройстве** — есть реальные межустройственные результаты;
- **production** — пройдены все требования безопасности, совместимости и приёмки.

Документ проектирования не доказывает, что код существует. Успешная CI-сборка не доказывает работу на реальных телефонах.

## Криптографическая граница
Транспортная абстракция не является криптографической защитой. MC отвечает за прикладную подлинность и конфиденциальность. Ed25519-подпись не скрывает содержимое; состояние P2P необходимо оценивать по фактической реализации E2E-шифрования отдельно.


## Акустический транспорт UT
- [UT Acoustic Protocol v2](UT_ACOUSTIC_PROTOCOL_V2.md)
- [UT-ACOUSTIC-13 — PHY reliability и acoustic monitor](UT_ACOUSTIC_13_PHY_MONITOR.md)
- [UT-ACOUSTIC-14 — protocol timers и завершение acoustic monitor](UT_ACOUSTIC_14_PROTOCOL_TIMERS_MONITOR.md)
