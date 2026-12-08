# Тестирование MOPIS_2 (задание 3-2)

> Статус: **рабочая версия 1.1** (tester-qa). Источник требований — `docs/task_3-2.md` §4,
> контракт — `docs/spec.md`, правила — `AGENTS.md`.
> Прогоны: **2026-12-08**, JDK 26 (`--release 25`), Maven 3.9.9, JUnit 6.0.1.
> Итог последнего прогона: `mvn clean test` → **154 теста, 0 failures, 0 errors**.

## 1. Политика тестирования

- JUnit 6 (`org.junit.jupiter.api.*`), детерминированные тесты: `@TempDir` для всех
  изменяемых конфигураций и логов, без сети, без `Thread.sleep`, без зависимости от времени.
- Три обязательные группы (task_3-2 §4):
  1. **сценарий журнала** — `TorJournalScenarioTest`, `TorJournalLogTest`;
  2. **доработки ядра** — `TorCompositionTest`, `TorEngineExtensionsTest`, `TorDefectsTest`;
  3. **регрессия 3-1-1/3-1-2** — `TorLegacyRegressionTest` + исходный набор
     `AmbiguousTransitionTest`, `AuditLogTest`, `AuditTraceabilityTest`, `DnfConditionTest`,
     `EventInteractionTest`, `InheritanceAndValuesTest`, `LinkedProcessConditionTest`,
     `MainRouteTest`, `RoleRejectionTest`.
- Рабочий `config/` **только читается**. Любая проверка негативной конфигурации делается
  в копии (`TorHarness.copyWorkingConfig(tempDir)`) и проверяется тестом
  `TorCompositionTest.workingConfigIsNotModified`.
- `src/main/java` и `pom.xml` тестами не меняются (`git diff --stat -- src/main/java config pom.xml`
  пуст, см. §6).
- Тесты не содержат предметной логики: имена классов, состояний, действий, ролей, событий
  и допусков приходят из YAML. Единственное исключение — `coreHasNoDomainIdentifiers`,
  который как раз проверяет отсутствие этих имён в `src/main/java`.

### Обвязки

| Класс | Назначение |
|---|---|
| `support/TorHarness` | движок + сервис + `MemoryLog` на рабочем `config/`; копирование/правка YAML; разбор `demo.yaml`; проверки `assertAccepted/assertRejected/assertChange/assertRejectedWithCode` |
| `support/TestHarness` | прежняя обвязка legacy-фикстуры `src/test/resources/legacy_312/` (не изменялась) |

## 2. Матрица «требование → класс → тест»

Статусы: **PASS** — проверено, зелёное; **FIXED** — дефект найден тестом, исправлен в `src/main/java`,
регрессионный тест зелёный.

### 2.1. Группа 1 — сценарий журнала (task_3-2 §4.1)

| # | Требование | Механизм | Класс → тест | Статус |
|:-:|---|---|---|---|
| 1 | Плановый цикл ТОиР, `operating → maintenance → inspection → operating` | T1, T3–T5 | `TorJournalScenarioTest.plannedMaintenanceCycleForPump` | **PASS** |
| 2 | Выявление и устранение дефекта (изоляция ЭД-55), отказ приёмки | M3, M4, ДНФ | `TorJournalScenarioTest.defectDetectionAndEliminationForCompressor` | **PASS** |
| 3 | Повторный цикл на той же единице без перезапуска (`pump-n1`, строки 1 и 4) | разд. 2.5 | `TorJournalScenarioTest.repeatedUnscheduledCycleOnSameUnit` | **PASS** |
| 4 | Оба подвида одним шаблоном, разные допуски (60/80) | M2, M6 | `TorJournalScenarioTest.bothSubtypesUseSameTemplateWithOwnTolerances` | **PASS** |
| 5 | Взаимодействие оборудование ↔ узлы в обе стороны | M1, разд. 2.4 | `TorJournalScenarioTest.equipmentAndNodesExchangeEventsBothWays` | **PASS** |
| 6 | Весь журнал (строки 1–5) воспроизводится, 68 команд | S1–S5 | `TorJournalScenarioTest.completeJournalScenarioIsReproducible` | **PASS** |
| 7 | Изменения замеров `before → after` видны в JSONL | M3, M7 | `TorJournalLogTest.plannedJournalEntryIsRestorableFromJsonl` | **PASS** |
| 8 | Метаданные журнала в JSONL: `journal_entry`, `work_type`, даты | M4 | `TorJournalLogTest.plannedJournalEntryIsRestorableFromJsonl` | **PASS** |
| 9 | Дефект, дата устранения и замечание проверяющего в JSONL | M4, M3 | `TorJournalLogTest.defectAndRemarkMetadataArePreserved` | **PASS** |
| 10 | Прослеживаемость «команда → событие» в JSONL | M7 | `TorJournalLogTest.seqAndCausalityReconstructEventChain` | **PASS** |
| 11 | Квитанция команды (JSON) содержит `changes`, `metadata`, `deliveries` | M3, M4 | `TorJournalLogTest.commandReceiptExposesChangesAndMetadata` | **PASS** |

### 2.2. Группа 2 — доработки ядра (task_3-2 §4.2)

| # | Механизм | Позитив | Негатив | Статус |
|:-:|---|---|---|---|
| 12 | **M1** строгая композиция | `TorCompositionTest.compositionIsInheritedAndBidirectional`, `groupIsUsableAsEventTarget`, `aggregatesDoNotShareNodes` | `nodeOwnedByTwoAggregatesIsRejected` (`composition_duplicate_owner`), `compositionCycleIsRejected` (`composition_cycle`), `wrongPartClassIsRejected` (`composition_class_mismatch`), `unknownPartIsRejected` и `compositionOnClassWithoutGroupIsRejected` (`composition_unknown_part`), `missingRequiredPartIsRejected` (`composition_missing_part`), `linkDuplicatingGroupNameIsRejected` и `manualOwnerLinkIsRejected` (`composition_link_conflict`), `referenceToUnknownObjectIsRejected` | **PASS** (17/17) |
| 13 | **M1** комплектность — условие, не загрузка | `incompleteCompositionLoadsButFailsAcceptance`, `quantityBoundsAreCheckedByPredicateOnly` | приёмка отклоняется `condition_failed`, возврат возможен | **PASS** |
| 14 | **M2** общий шаблон для наследников | `oneTemplateServesBothSubclasses` | `exactTemplatesAreNotInherited`, `duplicateTemplateIsRejected` (`template_duplicate`), `templateForUnknownClassIsRejected` | **PASS** |
| 15 | **M3** обновление замеров | `measurementIsUpdatedAtomically`, `eventTransitionMayUpdateMeasurement` | `invalidMeasurementInputsAreRejected` (`invalid_input`, `unknown_input`, `missing_input`), `updateOfUnknownParameterIsRejected` (`update_unknown_parameter`), `eventTransitionCannotUseCommandInputs` | **PASS** |
| 16 | **M4** метаданные команды | `metadataIsCopiedWithoutInterpretation` | `metadataIsWrittenForRejectedCommands`, `startCommandRejectsInputsAndMeta` (`bad_command`) | **PASS** |
| 17 | **M5** роли перехода | `transitionRolesSplitActionsInOneState`, `decommissionRequiresSeniorMechanic` | оба отказа `role_required`; `rolesOnEventTransitionAreRejected`, `stateWithoutEffectiveRolesIsRejected` (`state_roles_missing`) | **PASS** |
| 18 | **M6** параметр-допуск | `parameterRefUsesSubclassTolerance` (60 vs 80 на одном предикате) | `missingToleranceParameterFailsPredicate`, `incomparableParameterRefIsRejected` (`predicate_type_mismatch`), `unknownParameterRefIsRejected` (`predicate_unknown_ref`) | **PASS** |
| 19 | **M7** аудит и причинность | `everyCommandEntryCarriesRolesClassAndProcess`, `deliveryOrderIsDeterministic`, `sequenceAndCommandIdsAreConsistent` | `auditFieldsDistinguishFailures` (9 кодов причин) | **PASS** |
| 20 | Отказы команд и ошибки конфигурации | `newRuleComesFromConfiguration`, `configurationErrorsAreFatal` | `unknownCommandTypeIsError` (`bad_command`), `unknownEmitTargetIsRejected`, `unknownActionInTransitionIsRejected`, `dottedParameterPathIsRejected`, `rejectedConfigurationDoesNotCreateProcesses` | **PASS** |
| 21 | Универсальность ядра | `coreHasNoDomainIdentifiers` — ни одного имени варианта 3 в `src/main/java` | — | **PASS** |

### 2.3. Группа 3 — регрессия 3-1-1/3-1-2 (task_3-2 §4.3)

| # | Требование | Класс → тест | Статус |
|:-:|---|---|---|
| 22 | Фикстура `legacy_312` на месте, оба набора (3-1-1 и 3-1-2) грузятся | `TorLegacyRegressionTest.legacyFixtureIsPresent` | **PASS** |
| 23 | Legacy не переписан под 3-2: композиции нет, `links` сохранены | `legacyConfigurationHasNoComposition` | **PASS** |
| 24 | `applies_to: exact` по умолчанию — шаблон не наследуется | `legacyTemplatesAreExact` | **PASS** |
| 25 | Наследование, переопределение параметра, `default`, явный `null` | `legacyInheritanceInvariantsHold` | **PASS** |
| 26 | «Отказ не меняет состояние», одна запись на команду | `legacyRejectionInvariantsHold`, `legacyLogFieldsAreUnchanged` | **PASS** |
| 27 | Повторный `start` отклоняется | `legacyRepeatedStartIsRejected` | **PASS** |
| 28 | События: доставка меняет только состояние; отказ изолирован | `legacyEventInvariantsHold`, `legacyDeliveryFailureIsIsolated` | **PASS** |
| 29 | Неоднозначность/недоступное действие — отказ без изменения состояния | `legacyAmbiguityInvariantHolds` | **PASS** |
| 30 | Демо-сценарий 3-1-2 проходит целиком | `legacyDemoScenarioStillPasses` | **PASS** |
| 31 | Коды причин legacy-отказов не подменены | `legacyReasonCodesAreStable` | **PASS** |
| 32 | Каталог конфигурации — единственная точка настройки | `bothConfigurationsLoadWithSameLoader`, `configurationsDoNotLeakIntoEachOther` | **PASS** |
| 33 | Прежний обязательный набор 3-1-1/3-1-2 не ослаблен | весь пакет `ru.etu.mopis.*` (78 тестов, см. §3) | **PASS** |

### 2.4. Дефекты, воспроизведённые для `debugger` — **все закрыты и перепроверены**

Воспроизводящие тесты `TorDefectsTest` были красными до исправления и стали зелёными после него.
Правки внесены в `src/main/java` (`debugger`), тесты при этом **не менялись** — контракт
проверки остался прежним.

| ID | Тест | Ожидание (spec) | Факт до исправления | Статус после |
|---|---|---|---|---|
| DEF-1 | `TorDefectsTest.eventEntryKindMustBeEvent` | §6.2: `kind = "event"` у записи доставки | `kind = "command"`: `JsonLinesLog.writeEvent` передавал `EntryType.COMMAND` | **FIXED** — `EntryType.EVENT` |
| DEF-2 | `TorDefectsTest.nullInputMustBeRejectedNotCrash` | §5.3/§3.4: `null` во `inputs` → `rejected`/`invalid_input` + запись в лог | `NullPointerException` из `Map.copyOf(inputs)` до записи в журнал | **FIXED** — немутабельная копия, допускающая `null` |
| DEF-3 | `TorDefectsTest.unknownUserMustHaveReasonCode` | §6.3: `reason_code = user_not_found` | `reason_code = null` из `StartCommand`/`ActionCommand` | **FIXED** — `ReasonCode.USER_NOT_FOUND` |

Проверка исправления выполнена независимо от отчёта `debugger`: полный прогон `mvn clean test`
даёт 154/154, а в реальном `logs/audit.jsonl` демо-сценария поле `kind` теперь совпадает с
`entry_type` (`command = 68`, `event = 15`, расхождений нет).

### 2.5. Расхождения спецификации и реализации (не дефекты кода, к решению `architect`)

| # | Спецификация | Реализация | Как обойдено в тестах |
|:-:|---|---|---|
| S-1 | `docs/spec.md` §6.2: поле `caused_by` = `seq` породившей записи | `caused_by_event` = `event_id` (совместимость 3-1-2, не ломает старые проверки) | тесты связывают цепочку по `command_id` + `caused_by_event`; на защите трактуется как сохранение 3-1-2 |
| S-2 | §6.2: поле `ts` | реализовано, `Clock` не инъектируется; время реальное | поле проверяется на непустоту, значение не сравнивается |
| S-3 | §4.7: код `template_ambiguous` | не выдаётся: «два шаблона на один класс» ловится как `template_duplicate` | проверяется `template_duplicate` |
| S-4 | «спецификация §2.1: `decommission` только из `operating`» | реализовано верно, но `decommission` применим и к остановленному процессу узла — нет, только к агрегату | негатив закреплён в `decommissionRequiresSeniorMechanic` |

## 3. Фактические результаты прогонов

### 3.1. Baseline (до добавления тестов)

```text
mvn clean compile   → BUILD SUCCESS (64 source files, --release 25)
mvn test            → Tests run: 78, Failures: 0, Errors: 0, Skipped: 0   BUILD SUCCESS
```

Перенесённые тесты 3-1-1/3-1-2 были **зелёными до начала работы** и остались зелёными
после — это и есть фиксация baseline.

### 3.2. Полный набор после добавления тестов

```text
mvn test (до исправления дефектов)  → Tests run: 154, Failures: 2, Errors: 1, Skipped: 0
mvn clean test (после исправления)  → Tests run: 154, Failures: 0, Errors: 0, Skipped: 0   BUILD SUCCESS
```

Разбивка по классам (прогон после исправления):

| Класс | Тестов | Результат |
|---|:-:|---|
| `AmbiguousTransitionTest` (3-1-1/3-1-2) | 9 | PASS |
| `AuditLogTest` (3-1-1/3-1-2) | 8 | PASS |
| `AuditTraceabilityTest` (3-1-2) | 8 | PASS |
| `DnfConditionTest` (3-1-1) | 11 | PASS |
| `EventInteractionTest` (3-1-2) | 13 | PASS |
| `InheritanceAndValuesTest` (3-1-1) | 6 | PASS |
| `LinkedProcessConditionTest` (3-1-2) | 9 | PASS |
| `MainRouteTest` (3-1-1) | 8 | PASS |
| `RoleRejectionTest` (3-1-1) | 6 | PASS |
| **`TorJournalScenarioTest`** (новый) | 6 | PASS |
| **`TorJournalLogTest`** (новый) | 4 | PASS |
| **`TorCompositionTest`** (новый) | 17 | PASS |
| **`TorEngineExtensionsTest`** (новый) | 32 | PASS |
| **`TorLegacyRegressionTest`** (новый) | 14 | PASS |
| **`TorDefectsTest`** (новый) | 3 | PASS |
| **Итого** | **154** | **154 PASS / 0 FAIL** |

Повторный прогон даёт те же 154/154 — набор детерминирован (порядок доставок, `seq`,
содержимое журнала воспроизводимы: `deliveryOrderIsDeterministic`).

Сквозная проверка демо-сценария (`mvn exec:java`) после исправлений: 83 записи JSONL,
`kind` совпадает с `entry_type` (`command = 68`, `event = 15`), отказов в сценарии 3
(все — `condition_failed` по замыслу журнала).

## 4. Команды

```bash
mvn clean compile
mvn test
mvn -Dtest=TorJournalScenarioTest test
mvn -Dtest=TorCompositionTest test
mvn -Dtest=TorEngineExtensionsTest test
mvn -Dtest=TorLegacyRegressionTest test
mvn -Dtest=TorDefectsTest test           # воспроизведение дефектов (сейчас зелёные — DEF-1…3 закрыты)
mvn exec:java                           # демо: config/ + logs/audit.jsonl
```

Запуск под JDK 26 (проект компилируется в `--release 25`). Maven берётся из IntelliJ IDEA
(`plugins/maven/lib/maven3/bin`), если `mvn` не в `PATH`.

## 5. Дефекты: воспроизведение и результат исправления

Все три дефекта найдены тестами `TorDefectsTest` (написаны `tester-qa`), исправлены
`debugger` в `src/main/java` и **перепроверены независимым прогоном** `mvn clean test` (154/154)
и сквозным демо-сценарием.

### DEF-1 — `kind` у события равен `command` — **FIXED**

- **Тест:** `TorDefectsTest.eventEntryKindMustBeEvent`.
- **Ожидание (spec §6.2):** у записи доставки `kind = "event"`, у команды — `"command"`;
  внешняя программа различает вид записи по `kind`.
- **Было:** `"kind":"command"` у события: `JsonLinesLog.writeEvent` вызывал
  `writeEnvelopePrefix(generator, EntryType.COMMAND)` — копипаста из `writeCommand`.
- **Исправление:** `src/main/java/ru/etu/mopis/audit/JsonLinesLog.java` —
  `EntryType.COMMAND` → `EntryType.EVENT` в `writeEvent`.
- **Совместимость:** компактный формат не затронут (`writeEnvelopePrefix` выходит при
  `!extended`), поэтому legacy-набор 3-1-1/3-1-2 остаётся зелёным.
- **Проверка:** в `logs/audit.jsonl` демо `kind` совпадает с `entry_type` (68/15, расхождений нет).

### DEF-2 — `null` во `inputs` роняет команду (NPE), запись в журнал теряется — **FIXED**

- **Тест:** `TorDefectsTest.nullInputMustBeRejectedNotCrash`.
- **Ожидание (spec §5.3, §3.4):** `null`-значение входа → `rejected`, `reason_code = invalid_input`,
  состояние/замеры не меняются, запись в журнал обязательна.
- **Было:** `NullPointerException`, команда не обрабатывалась и не писалась.
- **Стек (воспроизведение):**

```text
java.lang.NullPointerException
  at java.base/java.util.Objects.requireNonNull(Objects.java:220)
  at java.base/java.util.ImmutableCollections$Map1.<init>(ImmutableCollections.java:1169)
  at java.base/java.util.Map.ofEntries(Map.java:1673)
  at java.base/java.util.Map.copyOf(Map.java:1750)
  at ru.etu.mopis.audit.CommandEntry.<init>(CommandEntry.java:65)
  at ru.etu.mopis.command.ProcessService.send(ProcessService.java:97)
```

- **Причина:** `CommandMessage.freeze` сохраняет `null`-значения (они приходят из YAML/внешнего
  источника), а `CommandEntry` вызывал `Map.copyOf`, который `null` не допускает. Падение
  случалось при записи журнала — раньше проверки `invalid_input` в `ProcessEngine.coerceInput`.
- **Исправление:** новый общий утилитный класс `src/main/java/ru/etu/mopis/audit/MapCopy.java` —
  неизменяемая копия плоского словаря с сохранением порядка ключей, допускающая `null`;
  применён в `CommandEntry` (`inputs`, `meta`, `metadata`), `ActResult` и `CommandResult`
  (`metadata`). Контракт `metadata == null` при пустых метаданных сохранён.
- **Проверка:** отказ `invalid_input` формируется движком, команда попадает в журнал с
  `null`-значением входа (JSON `null`).
- **Риск для потребителей лога:** запись отказа может содержать `"inputs":{"поле":null}` —
  это соответствует spec §6.1/§5.3, но внешний разбор должен допускать `null`.

### DEF-3 — неизвестный пользователь: `reason_code = null` — **FIXED**

- **Тест:** `TorDefectsTest.unknownUserMustHaveReasonCode`.
- **Ожидание (spec §6.3):** `reason_code = user_not_found` (и для `start`, и для `action`).
- **Было:** `reason_code = null`; причина человекочитаемая, но не машиночитаемая.
- **Причина:** `StartCommand.execute` и `ActionCommand.execute` сами искали пользователя и
  бросали `RejectedException(String)` без кода; проверка с `ReasonCode.USER_NOT_FOUND` в
  `ProcessEngine.start/act` была недостижима.
- **Исправление:** обе команды бросают
  `new RejectedException(ReasonCode.USER_NOT_FOUND, "пользователь не найден: " + userId)`.
- **Совместимость:** текст причины не изменился, добавлен только код (аддитивное поле журнала).

### Границы исправлений

`debugger` изменил 6 файлов `src/main/java` + добавил `MapCopy.java`; предметных имён варианта 3
в правках нет (`TorEngineExtensionsTest.coreHasNoDomainIdentifiers` зелёный). Тесты,
`pom.xml` и рабочий `config/` не изменялись.

## 6. Ограничения полноты и риски

1. **Порядок записи `seq`/`ts`.** Тесты проверяют монотонность `seq` и наличие `ts`,
   но не значения времени: `Clock` не инъектируется (spec §5.6 требует инъекции).
   Риск: тест, сравнивающий `ts`, был бы недетерминирован — поэтому его нет.
2. **Имя поля причинности.** Спецификация §6.2 называет поле `caused_by`, реализация пишет
   `caused_by_event` (совместимость 3-1-2). Тесты следуют реализации; при переименовании
   поля нужно править `TorJournalLogTest.seqAndCausalityReconstructEventChain`.
3. **`@TempDir` и кириллица в путях.** Копии конфигурации создаются во временном каталоге JUnit;
   на Windows пути содержат `junit-*` в ASCII, проблем с кодировкой нет. Рабочий каталог
   проекта содержит кириллицу — тесты его только читают.
4. **Не покрыто тестами (осознанно, вне объёма 3-2):** восстановление состояния из лога,
   календарные таймеры, печать бланка, изменение состава в работе, `any`-агрегатор.
5. **Негативные конфигурации** проверяют коды ошибок по подстроке в сообщении
   (`composition_*`, `template_*`, `predicate_*`). Если `debugger` изменит текст кодов,
   тесты упадут — это намеренно: коды зафиксированы спецификацией §4.7.
6. **`decommissioned`** — расширение модели вне журнала; используется только в
   `decommissionRequiresSeniorMechanic` для проверки конечного состояния.

## 7. Чек-лист «Работа готова, если…» (task_3-2 §4)

- [x] **По выбранному журналу восстановлена модель объектов и связанных процессов и воспроизведён
      сценарий записей этого журнала с получением JSON/JSONL-лога.**
      `TorJournalScenarioTest` (6 тестов): строки 1–5, 68 команд, `operating` на конец периода;
      `TorJournalLogTest` (4 теста) — JSONL в `@TempDir` с `seq`, `changes`, `metadata`,
      `caused_by_event`, доставками событий.
- [x] **Выявленные ограничения версии 3-1-2 закрыты общими механизмами без костылей и хардкода
      предметной области.**
      M1–M7 покрыты позитивом и негативом в `TorCompositionTest` (17) и
      `TorEngineExtensionsTest` (32); `coreHasNoDomainIdentifiers` доказывает отсутствие
      предметных имён в `src/main/java`.
- [x] **Автотесты проверяют сценарий журнала, добавленные доработки ядра и совместимость
      с 3-1-1–3-1-2.**
      Три группы реализованы, **154/154 зелёные**; найденные при тестировании дефекты ядра
      (DEF-1…DEF-3) исправлены и закрыты регрессионными тестами `TorDefectsTest`,
      ни одна проверка не ослаблена.
- [ ] **В отчёте разобраны ограничения 3-1-2 и обоснованы доработки, а на защите каждый участник
      бригады может объяснить свою часть разбора и реализации.**
      Вне зоны `tester-qa`: материал для отчёта — §2 и §5 этого файла, `docs/spec.md` §3;
      подготовка защиты — задача `report-builder` / `defense-prep`.

**Итог приёмки автотестов:** группа 1 — PASS (10/10), группа 2 — PASS (52/52, включая
3 регрессионных теста на исправленные дефекты), группа 3 — PASS (14/14 + 78 прежних).
Блокеров сдачи нет: `mvn clean test` → **154/154 PASS**.
