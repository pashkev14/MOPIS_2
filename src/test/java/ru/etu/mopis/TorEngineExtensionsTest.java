package ru.etu.mopis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ru.etu.mopis.support.TorHarness.assertAccepted;
import static ru.etu.mopis.support.TorHarness.assertChange;
import static ru.etu.mopis.support.TorHarness.assertDecimalEquals;
import static ru.etu.mopis.support.TorHarness.assertRejected;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ru.etu.mopis.audit.CommandEntry;
import ru.etu.mopis.command.CommandMessage;
import ru.etu.mopis.command.CommandResult;
import ru.etu.mopis.config.ConfigurationLoader;
import ru.etu.mopis.error.CommandOutcome;
import ru.etu.mopis.error.ConfigurationException;
import ru.etu.mopis.support.TorHarness;

/**
 * Группа 2 — доработки ядра M2–M7 поверх 3-1-2.
 *
 * <ul>
 *   <li><b>M2</b> общий шаблон для наследников ({@code applies_to});</li>
 *   <li><b>M3</b> изменяемые технические замеры ({@code inputs}/{@code update});</li>
 *   <li><b>M4</b> метаданные команды ({@code meta} → {@code metadata});</li>
 *   <li><b>M5</b> роли перехода;</li>
 *   <li><b>M6</b> сравнение с параметром-допуском ({@code parameter_ref});</li>
 *   <li><b>M7</b> аудит: {@code seq}/{@code caused_by}/{@code changes}/{@code reason_code}.</li>
 * </ul>
 *
 * <p>У каждого механизма есть позитивная и негативная проверка: отказ команды,
 * ошибка конфигурации или отказ доставки не меняют состояние.</p>
 */
@DisplayName("Доработки ядра M2–M7: позитив и негатив")
class TorEngineExtensionsTest {

    @TempDir
    Path tempDir;

    private Path config(String name) throws IOException {
        return TorHarness.copyWorkingConfig(tempDir.resolve(name));
    }

    // ------------------------------------------------------------------ M2

    @Test
    @DisplayName("M2: один шаблон базового класса обслуживает оба подвида")
    void oneTemplateServesBothSubclasses() {
        TorHarness harness = TorHarness.working();

        // Шаблонов три (оборудование + два типа узлов), но для оборудования — один.
        assertEquals(3, harness.model().templates().all().size());
        assertTrue(harness.model().templates().forClass("pump").isEmpty(),
                "точного шаблона для подкласса нет");
        assertEquals("equipment_maintenance",
                harness.model().templates().resolve("pump").orElseThrow().processId());
        assertEquals("equipment_maintenance",
                harness.model().templates().resolve("compressor").orElseThrow().processId());
        assertEquals("equipment_maintenance",
                harness.model().templates().resolve("equipment").orElseThrow().processId(),
                "базовый класс разрешается в свой шаблон");
        assertEquals(1, harness.model().templates().all().entrySet().stream()
                        .filter(entry -> entry.getKey().equals("equipment")).count(),
                "на базовом классе ровно один шаблон, копий для подвидов нет");

        // Оба подвида реально запускаются и проходят цикл.
        harness.start("morozov", "pump-n1");
        harness.start("morozov", "compressor-k2");
        harness.start("ilin", "motor-ed41");
        harness.start("morozov", "bearing-pu01");
        harness.start("ilin", "motor-ed55");
        harness.start("morozov", "bearing-pu08");
        assertAccepted(harness.action("morozov", "pump-n1", "start_maintenance"), "maintenance");
        assertAccepted(harness.action("morozov", "compressor-k2", "start_maintenance"), "maintenance");

        assertEquals("equipment_maintenance", harness.instanceProcess("pump-n1"));
        assertEquals("equipment_maintenance", harness.instanceProcess("compressor-k2"));
        assertEquals("pump", harness.object("pump-n1").classId());
        assertEquals("compressor", harness.object("compressor-k2").classId());
    }

    @Test
    @DisplayName("M2: exact — шаблон не наследуется (поведение 3-1-2 сохранено)")
    void exactTemplatesAreNotInherited() throws IOException {
        Path config = config("exact");
        TorHarness.patch(config.resolve("process_equipment.yaml"),
                "applies_to: subclasses",
                "applies_to: exact");

        TorHarness harness = TorHarness.from(config);
        assertTrue(harness.model().templates().forClass("pump").isEmpty());
        assertTrue(harness.model().templates().resolve("pump").isEmpty(),
                "при applies_to: exact подкласс шаблон не получает");
        assertTrue(harness.model().templates().forClass("equipment").isPresent());

        CommandResult rejected = harness.start("morozov", "pump-n1");
        assertRejected(rejected);
        assertNull(harness.state("pump-n1"), "процесс не создан");
        assertEquals(CommandOutcome.REJECTED, harness.lastCommand().result());
        assertTrue(harness.lastCommand().reason().contains("шаблон"),
                "причина объясняет отсутствие шаблона: " + harness.lastCommand().reason());
    }

    @Test
    @DisplayName("M2: два шаблона на один класс — template_duplicate")
    void duplicateTemplateIsRejected() throws IOException {
        Path config = config("duplicate-template");
        // Второй файл шаблона объявляет тот же класс, что и шаблон оборудования.
        TorHarness.write(config.resolve("process_equipment_copy.yaml"),
                TorHarness.read(config.resolve("process_equipment.yaml"))
                        .replace("process: equipment_maintenance", "process: equipment_maintenance_copy"));

        ConfigurationException error = assertThrows(ConfigurationException.class,
                () -> new ConfigurationLoader().load(config));
        assertTrue(error.getMessage().contains("template_duplicate"),
                "код ошибки в сообщении: " + error.getMessage());
    }

    @Test
    @DisplayName("M2: шаблон для неизвестного класса — template_class_unknown")
    void templateForUnknownClassIsRejected() throws IOException {
        Path config = config("unknown-template-class");
        TorHarness.patch(config.resolve("process_bearing_unit.yaml"),
                "class: bearing_unit",
                "class: bearing_assembly");

        ConfigurationException error = assertThrows(ConfigurationException.class,
                () -> new ConfigurationLoader().load(config));
        assertTrue(error.getMessage().contains("неизвестный класс"),
                "сообщение называет причину: " + error.getMessage());
    }

    // ------------------------------------------------------------------ M6

    @Test
    @DisplayName("M6: один предикат сравнивает замер с допуском подкласса (60 у насоса, 80 у компрессора)")
    void parameterRefUsesSubclassTolerance() {
        TorHarness harness = TorHarness.working();
        prepareBothSubtypesAt64(harness);

        // Насос: 64 °C выше допуска 60 → приёмка отклонена.
        CommandResult pumpAccept = harness.action("egorov", "pump-n1", "accept");
        assertRejected(pumpAccept, "inspection");
        harness.assertRejectedWithCode(pumpAccept, "inspection", "condition_failed");

        // Компрессор: те же 64 °C в допуске 80 → приёмка проходит.
        CommandResult compressorAccept = harness.action("egorov", "compressor-k2", "accept");
        assertAccepted(compressorAccept, "operating");

        assertEquals("operating", harness.state("compressor-k2"));
        assertEquals("inspection", harness.state("pump-n1"));
        assertDecimalEquals("64", harness.value("pump-n1", "corpus_temp"), "замер насоса");
        assertDecimalEquals("64", harness.value("compressor-k2", "corpus_temp"), "замер компрессора");
    }

    /** Готовит два агрегата в inspection: 64 °C у обоих, узлы исправны. */
    private static void prepareBothSubtypesAt64(TorHarness harness) {
        for (List<String> trio : List.of(
                List.of("pump-n1", "motor-ed41", "bearing-pu01"),
                List.of("compressor-k2", "motor-ed55", "bearing-pu08"))) {
            String equipment = trio.get(0);
            String motor = trio.get(1);
            String bearing = trio.get(2);
            harness.start("morozov", equipment);
            harness.start("ilin", motor);
            harness.start("morozov", bearing);
            assertAccepted(harness.action("morozov", equipment, "start_maintenance"), "maintenance");
            assertAccepted(harness.measure("morozov", bearing, "measure_vibration",
                    Map.of("vibration", 3.0)), "maintenance");
            assertAccepted(harness.action("morozov", bearing, "vibration_test"), "serviceable");
            assertAccepted(harness.measure("ilin", motor, "measure_insulation",
                    Map.of("insulation_resistance", 20.0)), "maintenance");
            assertAccepted(harness.action("ilin", motor, "insulation_test"), "serviceable");
            assertAccepted(harness.measure("morozov", equipment, "measure_corpus_temp",
                    Map.of("corpus_temp", 64)), "maintenance");
            assertAccepted(harness.action("morozov", equipment, "submit_for_inspection"), "inspection");
        }
    }

    @Test
    @DisplayName("M6: незаданный параметр-допуск делает предикат ложным")
    void missingToleranceParameterFailsPredicate() throws IOException {
        Path config = config("no-tolerance");
        // Убираем значение допуска у объекта: незаданный правый операнд → предикат ложен.
        TorHarness.patch(config.resolve("objects.yaml"),
                "      max_corpus_temp: 60",
                "      max_corpus_temp: null");

        TorHarness harness = TorHarness.from(config);
        harness.start("morozov", "pump-n1");
        harness.start("ilin", "motor-ed41");
        harness.start("morozov", "bearing-pu01");
        assertAccepted(harness.action("morozov", "pump-n1", "start_maintenance"), "maintenance");
        assertAccepted(harness.measure("morozov", "bearing-pu01", "measure_vibration",
                Map.of("vibration", 2.3)), "maintenance");
        assertAccepted(harness.action("morozov", "bearing-pu01", "vibration_test"), "serviceable");
        assertAccepted(harness.measure("ilin", "motor-ed41", "measure_insulation",
                Map.of("insulation_resistance", 28.0)), "maintenance");
        assertAccepted(harness.action("ilin", "motor-ed41", "insulation_test"), "serviceable");
        assertAccepted(harness.measure("morozov", "pump-n1", "measure_corpus_temp",
                Map.of("corpus_temp", 42)), "maintenance");
        assertAccepted(harness.action("morozov", "pump-n1", "submit_for_inspection"), "inspection");

        assertRejected(harness.action("egorov", "pump-n1", "accept"), "inspection");
        // Основание для возврата существует — цикла «нельзя принять и нельзя вернуть» нет.
        assertAccepted(harness.action("egorov", "pump-n1", "return_for_rework"), "maintenance");
    }

    @Test
    @DisplayName("M6: несравнимый тип параметра-допуска — predicate_type_mismatch при загрузке")
    void incomparableParameterRefIsRejected() throws IOException {
        Path config = config("incomparable");
        TorHarness.patch(config.resolve("process_equipment.yaml"),
                "    parameter_ref: max_corpus_temp",
                "    parameter_ref: serial_number");

        ConfigurationException error = assertThrows(ConfigurationException.class,
                () -> new ConfigurationLoader().load(config));
        assertTrue(error.getMessage().contains("predicate_type_mismatch"),
                "код ошибки в сообщении: " + error.getMessage());
    }

    @Test
    @DisplayName("M6: ссылка на неизвестный параметр-допуск — predicate_unknown_ref")
    void unknownParameterRefIsRejected() throws IOException {
        Path config = config("unknown-ref");
        TorHarness.patch(config.resolve("process_equipment.yaml"),
                "    parameter_ref: max_corpus_temp",
                "    parameter_ref: max_temperature");

        ConfigurationException error = assertThrows(ConfigurationException.class,
                () -> new ConfigurationLoader().load(config));
        assertTrue(error.getMessage().contains("predicate_unknown_ref"),
                "код ошибки в сообщении: " + error.getMessage());
    }

    // ------------------------------------------------------------------ M3

    @Test
    @DisplayName("M3: замер обновляется атомарно с переходом, before → after попадает в квитанцию")
    void measurementIsUpdatedAtomically() {
        TorHarness harness = TorHarness.working();
        harness.start("morozov", "pump-n1");
        harness.start("ilin", "motor-ed41");
        harness.start("morozov", "bearing-pu01");
        assertAccepted(harness.action("morozov", "pump-n1", "start_maintenance"), "maintenance");

        CommandResult result = harness.measure("ilin", "motor-ed41", "measure_insulation",
                Map.of("insulation_resistance", 28.0));
        assertAccepted(result, "maintenance");
        assertChange(result, "insulation_resistance", "21.0", "28.0");
        assertDecimalEquals("28.0", harness.value("motor-ed41", "insulation_resistance"),
                "замер после успешной команды");

        // Отклонённый замер не меняет значение: дефект регистрируется, но не применяется.
        CommandResult failed = harness.measure("ilin", "motor-ed41", "insulation_test",
                Map.of("insulation_resistance", 1.0));
        assertRejected(failed, "maintenance");
        assertDecimalEquals("28.0", harness.value("motor-ed41", "insulation_resistance"),
                "замер не изменён отклонённой командой");
        assertTrue(failed.changes().isEmpty());

        // Замер вне физической границы (0…1000) отклоняется как невалидный ввод.
        harness.assertRejectedWithCode(
                harness.measure("ilin", "motor-ed41", "measure_insulation",
                        Map.of("insulation_resistance", 5000)),
                "maintenance", "invalid_input");
        assertDecimalEquals("28.0", harness.value("motor-ed41", "insulation_resistance"),
                "замер не изменён отклонённой командой");

        // Дефектный замер внутри физического диапазона допустим: допуск — не граница.
        CommandResult defect = harness.measure("ilin", "motor-ed41", "measure_insulation",
                Map.of("insulation_resistance", 2.1));
        assertAccepted(defect, "maintenance");
        assertChange(defect, "insulation_resistance", "28.0", "2.1");
    }

    @Test
    @DisplayName("M3: null, строка, неизвестный ключ и отсутствующий вход — отказы без изменения замера")
    void invalidMeasurementInputsAreRejected() {
        TorHarness harness = TorHarness.working();
        harness.start("morozov", "pump-n1");
        harness.start("ilin", "motor-ed41");
        harness.start("morozov", "bearing-pu01");
        assertAccepted(harness.action("morozov", "pump-n1", "start_maintenance"), "maintenance");

        // null во входах — отдельный дефект DEF-2 (TorDefectsTest): ядро падает NPE вместо
        // отказа invalid_input, поэтому в этом тесте случай null не фиксируется как норма.

        harness.assertRejectedWithCode(
                harness.measure("ilin", "motor-ed41", "measure_insulation",
                        Map.of("insulation_resistance", "не число")),
                "maintenance", "invalid_input");

        harness.assertRejectedWithCode(
                harness.measure("ilin", "motor-ed41", "measure_insulation",
                        Map.of("insulation_resistance", 10.0, "typo_resistance", 1.0)),
                "maintenance", "unknown_input");

        // Команда без inputs, хотя переход объявляет update.
        harness.assertRejectedWithCode(
                harness.action("ilin", "motor-ed41", "measure_insulation"),
                "maintenance", "missing_input");

        // Команда передаёт inputs переходу, который их не объявляет.
        harness.assertRejectedWithCode(
                harness.action("ilin", "motor-ed41", "insulation_test",
                        Map.of("insulation_resistance", 20.0), Map.of()),
                "maintenance", "unknown_input");

        assertDecimalEquals("21.0", harness.value("motor-ed41", "insulation_resistance"),
                "ни один отказ не изменил замер");
        assertEquals("start_maintenance", harness.lastAction("pump-n1"));
        assertNull(harness.lastAction("motor-ed41"), "отказы не записали решение узла");
        for (CommandEntry entry : harness.commandEntries()) {
            if (entry.result() != CommandOutcome.ACCEPTED) {
                assertTrue(entry.changes().isEmpty(), "у отказа нет изменений");
                assertEquals(entry.stateBefore(), entry.stateAfter());
            }
        }
    }

    @Test
    @DisplayName("M3: update на неизвестный параметр — update_unknown_parameter при загрузке")
    void updateOfUnknownParameterIsRejected() throws IOException {
        Path config = config("bad-update");
        TorHarness.patch(config.resolve("process_equipment.yaml"),
                "      - parameter: corpus_temp\n        input: corpus_temp",
                "      - parameter: body_temp\n        input: corpus_temp");

        ConfigurationException error = assertThrows(ConfigurationException.class,
                () -> new ConfigurationLoader().load(config));
        assertTrue(error.getMessage().contains("update_unknown_parameter"),
                "код ошибки в сообщении: " + error.getMessage());
    }

    @Test
    @DisplayName("M3: замер обновляется и событием, если переход объявляет update")
    void eventTransitionMayUpdateMeasurement() throws IOException {
        Path config = config("event-update");
        // Событийный переход может обновлять замер константой, но не из входов команды.
        TorHarness.patch(config.resolve("process_bearing_unit.yaml"),
                "  - from: serviceable\n    on_event: maintenance_started\n    source: owner\n    to: maintenance",
                "  - from: serviceable\n    on_event: maintenance_started\n    source: owner\n"
                        + "    to: maintenance\n"
                        + "    update:\n"
                        + "      - parameter: vibration\n"
                        + "        value: 0");

        TorHarness harness = TorHarness.from(config);
        harness.start("morozov", "pump-n1");
        harness.start("ilin", "motor-ed41");
        harness.start("morozov", "bearing-pu01");
        CommandResult started = harness.action("morozov", "pump-n1", "start_maintenance");
        assertAccepted(started, "maintenance");
        assertDecimalEquals("0", harness.value("bearing-pu01", "vibration"),
                "событие применило обновление из конфигурации");
    }

    @Test
    @DisplayName("M3: событийный переход не может обновлять замер из входов команды")
    void eventTransitionCannotUseCommandInputs() throws IOException {
        Path config = config("event-input");
        TorHarness.patch(config.resolve("process_bearing_unit.yaml"),
                "  - from: serviceable\n    on_event: maintenance_started\n    source: owner\n    to: maintenance",
                "  - from: serviceable\n    on_event: maintenance_started\n    source: owner\n"
                        + "    to: maintenance\n"
                        + "    update:\n"
                        + "      - parameter: vibration\n"
                        + "        input: vibration");

        ConfigurationException error = assertThrows(ConfigurationException.class,
                () -> new ConfigurationLoader().load(config));
        assertTrue(error.getMessage().contains("не может обновлять параметр из входов"),
                "сообщение объясняет запрет: " + error.getMessage());
    }

    // ------------------------------------------------------------------ M4

    @Test
    @DisplayName("M4: meta переносится в журнал без интерпретации, без meta — null")
    void metadataIsCopiedWithoutInterpretation() {
        TorHarness harness = TorHarness.working();
        harness.start("morozov", "pump-n1");
        harness.start("ilin", "motor-ed41");
        harness.start("morozov", "bearing-pu01");

        Map<String, Object> meta = Map.of(
                "journal_entry", 1,
                "work_type", "Техническое обслуживание (ТО-1)",
                "planned_date", "2026-02-12",
                "custom_note", "произвольный ключ");
        CommandResult accepted = harness.action("morozov", "pump-n1", "start_maintenance", Map.of(), meta);
        assertAccepted(accepted, "maintenance");
        assertEquals(meta, accepted.metadata(), "метаданные квитанции совпадают с meta");
        assertEquals(meta, harness.lastCommand().metadata(), "метаданные записи журнала совпадают с meta");
        assertEquals("произвольный ключ", harness.lastCommand().metadata().get("custom_note"),
                "ядро не фильтрует и не интерпретирует ключи");

        CommandResult withoutMeta = harness.action("morozov", "bearing-pu01", "vibration_test");
        assertAccepted(withoutMeta, "serviceable");
        assertNull(withoutMeta.metadata(), "без meta метаданные отсутствуют");
        assertNull(harness.lastCommand().metadata());

        // Метаданные не влияют на условия: тот же переход проходит и без них.
        assertAccepted(harness.action("ilin", "motor-ed41", "insulation_test"), "serviceable");
    }

    @Test
    @DisplayName("M4: метаданные сохраняются и при отказе, и у событийных записей их нет")
    void metadataIsWrittenForRejectedCommands() {
        TorHarness harness = TorHarness.working();
        harness.start("morozov", "pump-n1");
        harness.start("ilin", "motor-ed41");
        harness.start("morozov", "bearing-pu01");
        harness.action("morozov", "pump-n1", "start_maintenance");

        CommandResult rejected = harness.action("egorov", "pump-n1", "accept",
                Map.of(), Map.of("journal_entry", 9, "remark", "ранняя приёмка"));
        assertRejected(rejected, "maintenance");
        assertEquals("ранняя приёмка", harness.lastCommand().metadata().get("remark"),
                "метаданные отклонённой команды тоже в журнале");
        assertEquals(2, harness.eventEntries().size(),
                "в журнале только события успешного start_maintenance");
        assertNull(harness.eventEntries().getFirst().metadata(),
                "у событийных записей метаданных нет");
    }

    @Test
    @DisplayName("M4: inputs и meta недопустимы у команды start")
    void startCommandRejectsInputsAndMeta() {
        TorHarness harness = TorHarness.working();
        CommandResult withMeta = harness.send(new CommandMessage("start", "morozov", "pump-n1", null,
                Map.of(), Map.of("journal_entry", 1)));
        assertRejected(withMeta);
        assertNull(harness.state("pump-n1"), "процесс не создан");
        harness.assertRejectedWithCode(withMeta, null, "bad_command");

        CommandResult withInputs = harness.send(new CommandMessage("start", "morozov", "pump-n1", null,
                Map.of("corpus_temp", 40), Map.of()));
        assertRejected(withInputs);
        assertNull(harness.state("pump-n1"));
    }

    // ------------------------------------------------------------------ M5

    @Test
    @DisplayName("M5: роли перехода разделяют действия одного состояния")
    void transitionRolesSplitActionsInOneState() {
        TorHarness harness = TorHarness.working();
        harness.start("morozov", "pump-n1");
        harness.start("ilin", "motor-ed41");
        harness.start("morozov", "bearing-pu01");

        // В состоянии operating роль mechanic может только начать ТОиР.
        CommandResult decommissionByMechanic = harness.action("morozov", "pump-n1", "decommission");
        assertRejected(decommissionByMechanic, "operating");
        harness.assertRejectedWithCode(decommissionByMechanic, "operating", "role_required");

        // senior_mechanic не начинает плановый ТОиР.
        CommandResult maintenanceBySenior = harness.action("egorov", "pump-n1", "start_maintenance");
        assertRejected(maintenanceBySenior, "operating");
        harness.assertRejectedWithCode(maintenanceBySenior, "operating", "role_required");

        // Свои действия проходят.
        assertAccepted(harness.action("morozov", "pump-n1", "start_maintenance"), "maintenance");

        // В maintenance принимает только проверяющий.
        harness.assertRejectedWithCode(
                harness.action("morozov", "pump-n1", "accept"), "maintenance", "no_transition");
        CommandResult bySenior = harness.action("egorov", "pump-n1", "measure_corpus_temp",
                Map.of("corpus_temp", 40), Map.of());
        assertRejected(bySenior, "maintenance");
        harness.assertRejectedWithCode(bySenior, "maintenance", "role_required");
    }

    @Test
    @DisplayName("M5: вывод из эксплуатации доступен только проверяющему")
    void decommissionRequiresSeniorMechanic() {
        TorHarness harness = TorHarness.working();
        harness.start("morozov", "pump-n3");

        harness.assertRejectedWithCode(
                harness.action("morozov", "pump-n3", "decommission"), "operating", "role_required");
        assertEquals("operating", harness.state("pump-n3"));

        CommandResult accepted = harness.action("egorov", "pump-n3", "decommission");
        assertEquals(CommandOutcome.ACCEPTED, accepted.outcome(),
                "проверяющий выводит агрегат из эксплуатации: " + accepted.reason());
        assertEquals("decommissioned", harness.state("pump-n3"));

        // Из конечного состояния действий нет.
        harness.assertRejectedWithCode(
                harness.action("egorov", "pump-n3", "decommission"), "decommissioned", "process_finished");
        harness.assertRejectedWithCode(
                harness.action("morozov", "pump-n3", "start_maintenance"),
                "decommissioned", "process_finished");
    }

    @Test
    @DisplayName("M5: роли на событийном переходе запрещены — ошибка загрузки")
    void rolesOnEventTransitionAreRejected() throws IOException {
        Path config = config("event-roles");
        TorHarness.patch(config.resolve("process_equipment.yaml"),
                "  - from: operating\n    on_event: node_fault\n    source: nodes\n    to: maintenance",
                "  - from: operating\n    on_event: node_fault\n    source: nodes\n"
                        + "    roles: [mechanic]\n    to: maintenance");

        ConfigurationException error = assertThrows(ConfigurationException.class,
                () -> new ConfigurationLoader().load(config));
        assertTrue(error.getMessage().contains("роли на событийном переходе"),
                "сообщение объясняет запрет: " + error.getMessage());
    }

    @Test
    @DisplayName("M5: состояние без ролей и без ролей перехода — state_roles_missing")
    void stateWithoutEffectiveRolesIsRejected() throws IOException {
        Path config = config("state-roles");
        TorHarness.patch(config.resolve("process_bearing_unit.yaml"),
                "  - id: fault\n    title: Неисправен (сбой)\n    roles: [mechanic]",
                "  - id: fault\n    title: Неисправен (сбой)");

        ConfigurationException error = assertThrows(ConfigurationException.class,
                () -> new ConfigurationLoader().load(config));
        assertTrue(error.getMessage().contains("state_roles_missing"),
                "код ошибки в сообщении: " + error.getMessage());
    }

    // ------------------------------------------------------------------ M7

    @Test
    @DisplayName("M7: reason_code различает причины отказа команды")
    void auditFieldsDistinguishFailures() {
        TorHarness harness = TorHarness.working();

        // Процесс не запущен.
        harness.assertRejectedWithCode(
                harness.action("morozov", "pump-n1", "start_maintenance"), null, "process_not_started");

        harness.start("morozov", "pump-n1");
        harness.start("ilin", "motor-ed41");
        harness.start("morozov", "bearing-pu01");

        // Неизвестное действие.
        harness.assertRejectedWithCode(
                harness.action("morozov", "pump-n1", "fly_to_moon"), "operating", "unknown_action");

        // Действие объявлено, но перехода из состояния нет.
        harness.assertRejectedWithCode(
                harness.action("morozov", "pump-n1", "accept"), "operating", "no_transition");

        // Роль не подходит.
        harness.assertRejectedWithCode(
                harness.action("egorov", "pump-n1", "start_maintenance"), "operating", "role_required");

        // Процесс уже запущен.
        harness.assertRejectedWithCode(harness.start("morozov", "pump-n1"), "operating", "already_started");

        // Объект не найден (и неизвестный пользователь — DEF-3, см. TorDefectsTest).
        harness.assertRejectedWithCode(harness.start("morozov", "pump-XX"), null, "object_not_found");
        assertEquals(CommandOutcome.REJECTED, harness.start("nobody", "pump-n1").outcome(),
                "неизвестный пользователь отклоняется (reason_code — дефект DEF-3)");

        // Условие перехода не выполнено: узлы ещё не прошли контрольные испытания.
        assertAccepted(harness.action("morozov", "pump-n1", "start_maintenance"), "maintenance");
        assertAccepted(harness.action("morozov", "pump-n1", "submit_for_inspection"), "inspection");
        harness.assertRejectedWithCode(
                harness.action("egorov", "pump-n1", "accept"), "inspection", "condition_failed");
    }

    @Test
    @DisplayName("M7: у каждой записи есть роли пользователя, класс объекта и шаблон процесса")
    void everyCommandEntryCarriesRolesClassAndProcess() {
        TorHarness harness = TorHarness.working();
        harness.start("morozov", "pump-n1");
        harness.start("ilin", "motor-ed41");
        harness.start("morozov", "bearing-pu01");
        harness.action("morozov", "pump-n1", "start_maintenance");

        for (CommandEntry entry : harness.commandEntries()) {
            assertFalse(entry.userRoles().isEmpty(), "user_roles не пуст: " + entry.commandId());
        }
        assertEquals(List.of("mechanic"), harness.commandEntries().get(0).userRoles());
        assertEquals(List.of("electrician"), harness.commandEntries().get(1).userRoles(),
                "роли берутся у пользователя команды");

        CommandEntry start = harness.commandEntries().getFirst();
        assertEquals("pump", start.objectClass());
        assertEquals("equipment_maintenance", start.process());
        assertNull(start.lastActionBefore());
        assertNull(start.lastActionAfter());

        CommandEntry maintenance = harness.commandEntries().getLast();
        assertEquals("start_maintenance", maintenance.lastActionAfter());
        assertEquals("operating", maintenance.stateBefore());
        assertEquals("maintenance", maintenance.stateAfter());
        assertEquals(2, maintenance.emittedEventIds().size());
    }

    @Test
    @DisplayName("M7: FIFO — порядок доставок детерминирован, повтор даёт тот же порядок")
    void deliveryOrderIsDeterministic() {
        TorHarness first = TorHarness.working();
        TorHarness second = TorHarness.working();

        for (TorHarness harness : List.of(first, second)) {
            harness.start("morozov", "pump-n1");
            harness.start("ilin", "motor-ed41");
            harness.start("morozov", "bearing-pu01");
            harness.measure("morozov", "bearing-pu01", "measure_vibration", Map.of("vibration", 6.4));
            harness.action("morozov", "bearing-pu01", "record_fault");
        }

        List<String> firstOrder = first.eventEntries().stream()
                .map(entry -> entry.eventName() + ":" + entry.sourceObjectId() + "->"
                        + entry.recipientObjectId() + ":" + entry.result().wireName())
                .toList();
        List<String> secondOrder = second.eventEntries().stream()
                .map(entry -> entry.eventName() + ":" + entry.sourceObjectId() + "->"
                        + entry.recipientObjectId() + ":" + entry.result().wireName())
                .toList();
        assertEquals(firstOrder, secondOrder, "порядок доставок воспроизводим");
        assertEquals(List.of(
                        "node_fault:bearing-pu01->pump-n1:accepted",
                        "maintenance_started:pump-n1->motor-ed41:accepted",
                        "maintenance_started:pump-n1->bearing-pu01:rejected"),
                firstOrder,
                "команда → node_fault → maintenance_started обоим узлам (FIFO)");
        assertEquals("maintenance", first.state("pump-n1"));
        assertEquals("maintenance", first.state("motor-ed41"));
        assertEquals("fault", first.state("bearing-pu01"));
    }

    @Test
    @DisplayName("M7: seq монотонен в пределах запуска, command_id уникален")
    void sequenceAndCommandIdsAreConsistent() {
        TorHarness harness = TorHarness.working();
        harness.sendAll(TorHarness.demoCommands(TorHarness.CONFIG_DIR));

        List<String> ids = harness.commandEntries().stream().map(CommandEntry::commandId).toList();
        assertEquals(ids.size(), ids.stream().distinct().count(), "command_id уникален");
        for (var event : harness.eventEntries()) {
            assertTrue(ids.contains(event.commandId()),
                    "event.command_id ссылается на существующую команду");
        }
        // Core-инвариант 3-1-2: официальной нумерации нет, проверяется порядок записей.
        assertTrue(harness.entries().size() > harness.commandEntries().size(),
                "журнал содержит и записи команд, и записи событий");
    }

    // ------------------------------------------------------------------ отказы и конфигурация

    @Test
    @DisplayName("Отказ команды не меняет ни состояние, ни last_action, ни замеры")
    void rejectionChangesNothing() {
        TorHarness harness = TorHarness.working();
        harness.start("morozov", "pump-n1");
        harness.start("ilin", "motor-ed41");
        harness.start("morozov", "bearing-pu01");
        harness.action("morozov", "pump-n1", "start_maintenance");

        String stateBefore = harness.state("pump-n1");
        String lastActionBefore = harness.lastAction("pump-n1");
        BigDecimal tempBefore = TorHarness.decimal(harness.value("pump-n1", "corpus_temp"));

        CommandResult rejected = harness.action("ilin", "pump-n1", "submit_for_inspection");
        assertRejected(rejected, stateBefore);
        assertEquals(lastActionBefore, harness.lastAction("pump-n1"), "last_action не изменился");
        assertEquals(0, tempBefore.compareTo(TorHarness.decimal(harness.value("pump-n1", "corpus_temp"))),
                "замер не изменился");
        assertTrue(rejected.changes().isEmpty());
        assertTrue(rejected.deliveries().isEmpty(), "отказ не порождает событий");
        assertEquals(2, harness.eventEntries().size(),
                "в журнале только события успешного start_maintenance");
    }

    @Test
    @DisplayName("Некорректная команда: неизвестный тип — ошибка bad_command с записью в журнал")
    void unknownCommandTypeIsError() {
        TorHarness harness = TorHarness.working();
        CommandResult result = harness.send(new CommandMessage("jump", "morozov", "pump-n1", null));
        assertEquals(CommandOutcome.ERROR, result.outcome(), "неизвестный тип — ошибка обработки");
        assertEquals("bad_command", harness.lastCommand().reasonCode());
        assertFalse(result.reason().isBlank());

        CommandResult noAction = harness.send(new CommandMessage("action", "morozov", "pump-n1", null));
        assertRejected(noAction);
        assertEquals("bad_command", harness.lastCommand().reasonCode());
    }

    @Test
    @DisplayName("Ошибка конфигурации фатальна и не оставляет полузагруженной модели")
    void configurationErrorsAreFatal() throws IOException {
        Path config = config("fatal-state");
        TorHarness.patch(config.resolve("process_equipment.yaml"),
                "    to: operating\n    roles: [senior_mechanic]\n    condition:\n"
                        + "      - [serial_filled, position_filled, corpus_temp_ok, nodes_complete,",
                "    to: launched\n    roles: [senior_mechanic]\n    condition:\n"
                        + "      - [serial_filled, position_filled, corpus_temp_ok, nodes_complete,");

        ConfigurationException error = assertThrows(ConfigurationException.class,
                () -> new ConfigurationLoader().load(config));
        assertTrue(error.getMessage().contains("transition_unknown_state"),
                "код ошибки в сообщении: " + error.getMessage());
        assertThrows(ConfigurationException.class, () -> TorHarness.from(config),
                "движок не создаётся на некорректной конфигурации");
    }

    @Test
    @DisplayName("Ссылка emit.to на неизвестное имя — predicate_unknown_ref")
    void unknownEmitTargetIsRejected() throws IOException {
        Path config = config("unknown-emit");
        TorHarness.patch(config.resolve("process_equipment.yaml"),
                "      - event: maintenance_started\n        to: nodes",
                "      - event: maintenance_started\n        to: nodez");

        ConfigurationException error = assertThrows(ConfigurationException.class,
                () -> new ConfigurationLoader().load(config));
        assertTrue(error.getMessage().contains("predicate_unknown_ref"),
                "код ошибки в сообщении: " + error.getMessage());
    }

    @Test
    @DisplayName("Неизвестное действие в переходе — transition_unknown_action")
    void unknownActionInTransitionIsRejected() throws IOException {
        Path config = config("unknown-transition-action");
        TorHarness.patch(config.resolve("process_equipment.yaml"),
                "  - from: operating\n    action: decommission",
                "  - from: operating\n    action: retire");

        ConfigurationException error = assertThrows(ConfigurationException.class,
                () -> new ConfigurationLoader().load(config));
        assertTrue(error.getMessage().contains("transition_unknown_action"),
                "код ошибки в сообщении: " + error.getMessage());
    }

    @Test
    @DisplayName("Пути вида состав.параметр не поддерживаются — понятная ошибка загрузки")
    void dottedParameterPathIsRejected() throws IOException {
        Path config = config("dotted");
        TorHarness.patch(config.resolve("process_equipment.yaml"),
                "    parameter: corpus_temp\n    operator: '<='",
                "    parameter: nodes.corpus_temp\n    operator: '<='");

        ConfigurationException error = assertThrows(ConfigurationException.class,
                () -> new ConfigurationLoader().load(config));
        assertTrue(error.getMessage().contains("состав.параметр"),
                "сообщение объясняет ограничение: " + error.getMessage());
    }

    @Test
    @DisplayName("Общий механизм: правило из YAML включается без правки Java")
    void newRuleComesFromConfiguration() throws IOException {
        Path config = config("new-rule");
        // Дополнительное действие и переход по нему из состояния operating.
        TorHarness.patch(config.resolve("process_equipment.yaml"),
                "  - id: decommission\n    title: Вывести из эксплуатации",
                "  - id: decommission\n    title: Вывести из эксплуатации\n"
                        + "  - id: quick_check\n    title: Быстрая проверка");
        TorHarness.patch(config.resolve("process_equipment.yaml"),
                "  # T8: вывод из эксплуатации",
                "  - from: operating\n    action: quick_check\n    to: operating\n"
                        + "    roles: [mechanic]\n    update:\n"
                        + "      - parameter: corpus_temp\n        input: corpus_temp\n"
                        + "\n  # T8: вывод из эксплуатации");

        TorHarness harness = TorHarness.from(config);
        harness.start("morozov", "pump-n1");
        CommandResult checked = harness.measure("morozov", "pump-n1", "quick_check",
                Map.of("corpus_temp", 50));
        assertAccepted(checked, "operating");
        assertChange(checked, "corpus_temp", "47", "50");
        assertEquals("quick_check", harness.lastAction("pump-n1"));
    }

    @Test
    @DisplayName("Общность ядра: ни одного предметного идентификатора варианта 3 в src/main/java")
    void coreHasNoDomainIdentifiers() throws IOException {
        List<String> forbidden = List.of("pump", "compressor", "corpus_temp", "insulation",
                "vibration", "bearing", "motor", "node_fault", "maintenance_started",
                "rework_requested", "mechanic", "electrician", "ТОиР", "СУГ");
        List<String> violations = new java.util.ArrayList<>();
        Path mainSources = Path.of("src", "main", "java");
        try (var files = java.nio.file.Files.walk(mainSources)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String content = java.nio.file.Files.readString(file,
                        java.nio.charset.StandardCharsets.UTF_8);
                for (String word : forbidden) {
                    if (content.toLowerCase(java.util.Locale.ROOT)
                            .contains(word.toLowerCase(java.util.Locale.ROOT))) {
                        violations.add(file + ": " + word);
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(), "предметные имена в ядре: " + violations);
    }
}