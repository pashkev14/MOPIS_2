package ru.etu.mopis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ru.etu.mopis.support.TorHarness.assertAccepted;
import static ru.etu.mopis.support.TorHarness.assertDecimalEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ru.etu.mopis.audit.JsonLinesLog;
import ru.etu.mopis.command.CommandMessage;
import ru.etu.mopis.command.CommandResult;
import ru.etu.mopis.command.ProcessService;
import ru.etu.mopis.error.CommandOutcome;
import ru.etu.mopis.support.TorHarness;

/**
 * Группа 1 (продолжение) — цифровой журнал варианта 3.
 *
 * <p>Проверяется то, что требуется на защите: по JSONL-файлу восстанавливается бумажная
 * строка журнала ТОиР — вид работ, даты, дефект, дата устранения и замечание лежат
 * в {@code metadata}; изменения замеров видны в {@code changes}; переходы, роли и шаги
 * цепочки «команда → событие» прослеживаются по {@code seq}/{@code caused_by}.</p>
 *
 * <p>Лог пишется в {@link TempDir}; рабочий {@code logs/audit.jsonl} тест не трогает.</p>
 */
@DisplayName("Цифровой журнал: замеры, метаданные и причинность в JSONL")
class TorJournalLogTest {

    @TempDir
    Path tempDir;

    /**
     * Все команды теста идут через один {@link ProcessService} с файловым журналом,
     * иначе записи попали бы в журнал в памяти и файл остался бы пустым.
     */
    private record Session(ProcessService service) {

        CommandResult send(CommandMessage message) {
            return service.send(message);
        }

        CommandResult start(String user, String object) {
            return service.send(CommandMessage.start(user, object));
        }

        CommandResult action(String user, String object, String action) {
            return service.send(CommandMessage.action(user, object, action));
        }

        CommandResult action(String user, String object, String action,
                             Map<String, Object> inputs, Map<String, Object> meta) {
            return service.send(CommandMessage.action(user, object, action, inputs, meta));
        }

        CommandResult measure(String user, String object, String action, Map<String, Object> inputs) {
            return action(user, object, action, inputs, Map.of());
        }
    }

    private Session session(TorHarness harness, JsonLinesLog audit) {
        return new Session(new ProcessService(harness.engine(), audit));
    }

    private static List<JsonNode> readEntries(Path file, ObjectMapper mapper) throws IOException {
        List<JsonNode> entries = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                entries.add(mapper.readTree(line));
            }
        }
        return entries;
    }

    /** Записи команд: в расширенном формате у них есть вложенный объект {@code command}. */
    private static boolean isCommand(JsonNode entry) {
        return entry.hasNonNull("command");
    }

    private static boolean isEvent(JsonNode entry) {
        return "event".equals(entry.path("entry_type").asText());
    }    private static JsonNode findCommand(List<JsonNode> entries, String objectId, String actionId) {
        for (JsonNode entry : entries) {
            if (!isCommand(entry)) {
                continue;
            }
            if (objectId.equals(entry.path("object").asText())
                    && actionId.equals(entry.path("command").path("action").asText())) {
                return entry;
            }
        }
        throw new AssertionError("в журнале нет команды " + actionId + " над " + objectId
                + "; есть: " + entries.stream()
                        .map(entry -> entry.path("entry_type").asText()
                                + ":" + entry.path("object").asText()
                                + ":" + entry.path("command").path("action").asText())
                        .toList());
    }

    private static Map<String, String> changesOf(JsonNode entry) {
        Map<String, String> changes = new LinkedHashMap<>();
        for (JsonNode change : entry.path("changes")) {
            changes.put(change.path("parameter").asText(),
                    change.path("before").asText() + "->" + change.path("after").asText());
        }
        return changes;
    }

    private static List<String> fieldNames(JsonNode node) {
        Iterator<String> names = node.fieldNames();
        return java.util.stream.StreamSupport
                .stream(((Iterable<String>) () -> names).spliterator(), false)
                .toList();
    }

    @Test
    @DisplayName("JSONL: плановая строка журнала восстанавливается из metadata и changes")
    void plannedJournalEntryIsRestorableFromJsonl() throws IOException {
        TorHarness harness = TorHarness.working();
        Path logFile = tempDir.resolve("logs").resolve("audit.jsonl");
        ObjectMapper mapper = new ObjectMapper();

        try (JsonLinesLog audit = new JsonLinesLog(logFile, mapper, true)) {
            Session session = session(harness, audit);
            session.start("morozov", "pump-n1");
            session.start("ilin", "motor-ed41");
            session.start("morozov", "bearing-pu01");
            session.action("morozov", "pump-n1", "start_maintenance",
                    Map.of(),
                    Map.of("journal_entry", 1,
                            "work_type", "Техническое обслуживание (ТО-1)",
                            "planned_date", "2026-02-12",
                            "actual_date", "2026-02-12"));
            session.measure("morozov", "bearing-pu01", "measure_vibration", Map.of("vibration", 2.3));
            session.action("morozov", "bearing-pu01", "vibration_test");
            session.measure("ilin", "motor-ed41", "measure_insulation",
                    Map.of("insulation_resistance", 28.0));
            session.action("ilin", "motor-ed41", "insulation_test");
            session.measure("morozov", "pump-n1", "measure_corpus_temp", Map.of("corpus_temp", 42));
            session.action("morozov", "pump-n1", "submit_for_inspection",
                    Map.of(), Map.of("journal_entry", 1, "work_type", "Техническое обслуживание (ТО-1)"));
            session.action("egorov", "pump-n1", "accept",
                    Map.of(), Map.of("journal_entry", 1, "actual_date", "2026-02-12"));
        }

        List<JsonNode> entries = readEntries(logFile, mapper);
        long commands = entries.stream().filter(TorJournalLogTest::isCommand).count();
        long events = entries.stream().filter(TorJournalLogTest::isEvent).count();
        assertEquals(11, commands, "3 start + 8 действий строки 1");
        assertEquals(2, events, "start_maintenance рассылает событие двум узлам");
        assertEquals(13, entries.size());

        // Порядок полей: обязательные поля 3-1-1 первыми, расширения 3-2 — после.
        JsonNode start = findCommand(entries, "pump-n1", "start_maintenance");
        assertEquals(List.of("seq", "ts", "kind", "command", "user", "object", "state_before",
                        "state_after", "result", "reason", "entry_type", "command_id",
                        "emitted_events", "reason_code", "user_roles", "object_class", "process",
                        "last_action_before", "last_action_after", "changes", "metadata"),
                fieldNames(start), "полный формат записи команды (spec §6.2)");

        // «№ п/п», «Наименование работ», «Сроки по графику/фактически» — метаданные команды.
        assertEquals(1, start.path("metadata").path("journal_entry").asInt());
        assertEquals("Техническое обслуживание (ТО-1)", start.path("metadata").path("work_type").asText());
        assertEquals("2026-02-12", start.path("metadata").path("planned_date").asText());
        assertEquals("2026-02-12", start.path("metadata").path("actual_date").asText());
        assertEquals(List.of("mechanic"), toList(start.path("user_roles")));
        assertEquals("morozov", start.path("user").asText());
        assertEquals("pump", start.path("object_class").asText());
        assertEquals("equipment_maintenance", start.path("process").asText());
        assertEquals("operating", start.path("state_before").asText());
        assertEquals("maintenance", start.path("state_after").asText());
        assertEquals(2, start.path("emitted_events").size(), "рассылка обоим узлам");
        assertEquals("start_maintenance", start.path("last_action_after").asText());

        // «Выявленные дефекты» → изменения замеров before → after.
        assertEquals(Map.of("vibration", "2.9->2.3"),
                changesOf(findCommand(entries, "bearing-pu01", "measure_vibration")));
        assertEquals(Map.of("insulation_resistance", "21.0->28.0"),
                changesOf(findCommand(entries, "motor-ed41", "measure_insulation")));
        assertEquals(Map.of("corpus_temp", "47->42"),
                changesOf(findCommand(entries, "pump-n1", "measure_corpus_temp")));

        // У команды без inputs поле changes — пустой список, а не отсутствующее поле.
        JsonNode accept = findCommand(entries, "pump-n1", "accept");
        assertTrue(accept.path("changes").isArray());
        assertEquals(0, accept.path("changes").size());
        assertEquals("senior_mechanic", accept.path("user_roles").get(0).asText());
        assertEquals("operating", accept.path("state_after").asText());
        assertFalse(accept.path("metadata").isNull(), "метаданные приёмки сохранены");

        // Событийные записи содержат источник, получателя и ссылку на команду.
        JsonNode startEvent = entries.stream()
                .filter(TorJournalLogTest::isEvent)
                .filter(entry -> "maintenance_started".equals(entry.path("event").asText()))
                .findFirst().orElseThrow();
        assertEquals("pump-n1", startEvent.path("source").asText());
        assertEquals("motor-ed41", startEvent.path("recipient").asText());
        assertEquals(start.path("command_id").asText(), startEvent.path("command_id").asText());
        assertEquals("serviceable", startEvent.path("state_before").asText());
        assertEquals("maintenance", startEvent.path("state_after").asText());
        assertEquals("drive_motor_service", startEvent.path("process").asText());
    }

    @Test
    @DisplayName("JSONL: дефект, устранение и замечание проверяющего сохраняются без интерпретации")
    void defectAndRemarkMetadataArePreserved() throws IOException {
        TorHarness harness = TorHarness.working();
        Path logFile = tempDir.resolve("audit.jsonl");
        ObjectMapper mapper = new ObjectMapper();
        Map<String, Object> defectMeta = Map.of(
                "journal_entry", 2,
                "work_type", "Текущий ремонт",
                "actual_date", "2026-04-19",
                "defect", "Падение сопротивления изоляции статора ЭД-55 до 2,1 МОм (норма >= 5,0 МОм)");
        Map<String, Object> remarkMeta = Map.of(
                "journal_entry", 2,
                "remark", "ЭД-55: изоляция ниже нормы, требуется сушка и пропитка");

        try (JsonLinesLog audit = new JsonLinesLog(logFile, mapper, true)) {
            Session session = session(harness, audit);
            session.start("morozov", "compressor-k2");
            session.start("ilin", "motor-ed55");
            session.start("morozov", "bearing-pu08");
            session.action("morozov", "compressor-k2", "start_maintenance",
                    Map.of(), Map.of("journal_entry", 2, "work_type", "Текущий ремонт"));
            session.measure("morozov", "bearing-pu08", "measure_vibration", Map.of("vibration", 3.2));
            session.action("morozov", "bearing-pu08", "vibration_test");
            session.action("ilin", "motor-ed55", "measure_insulation",
                    Map.of("insulation_resistance", 2.1), defectMeta);
            session.action("ilin", "motor-ed55", "insulation_test");
            session.measure("morozov", "compressor-k2", "measure_corpus_temp", Map.of("corpus_temp", 64));
            session.action("morozov", "compressor-k2", "submit_for_inspection");
            session.action("egorov", "compressor-k2", "accept",
                    Map.of(), Map.of("journal_entry", 2, "actual_date", "2026-04-19"));
            session.action("egorov", "compressor-k2", "return_for_rework", Map.of(), remarkMeta);
            session.action("ilin", "motor-ed55", "repair_insulation",
                    Map.of(),
                    Map.of("journal_entry", 2,
                            "defect", "Сушка и пропитка обмотки ЭД-55",
                            "elimination_date", "2026-04-21"));
            session.action("ilin", "motor-ed55", "measure_insulation",
                    Map.of("insulation_resistance", 18.5),
                    Map.of("journal_entry", 2, "elimination_date", "2026-04-21"));
            session.action("ilin", "motor-ed55", "insulation_test");
            session.measure("morozov", "bearing-pu08", "measure_vibration", Map.of("vibration", 3.2));
            session.action("morozov", "bearing-pu08", "vibration_test");
            session.action("morozov", "compressor-k2", "submit_for_inspection");
            session.action("egorov", "compressor-k2", "accept",
                    Map.of(), Map.of("journal_entry", 2, "elimination_date", "2026-04-21"));
        }

        List<JsonNode> entries = readEntries(logFile, mapper);

        // «Выявленные дефекты» (графа 6).
        JsonNode defect = findCommand(entries, "motor-ed55", "measure_insulation");
        assertEquals("Падение сопротивления изоляции статора ЭД-55 до 2,1 МОм (норма >= 5,0 МОм)",
                defect.path("metadata").path("defect").asText());
        assertEquals("Текущий ремонт", defect.path("metadata").path("work_type").asText());
        assertEquals("12.0", defect.path("changes").get(0).path("before").asText());
        assertEquals("2.1", defect.path("changes").get(0).path("after").asText());

        // Устранение: ремонт объявлен в метаданных, затем записан новый замер 2,1 → 18,5.
        JsonNode repair = findCommand(entries, "motor-ed55", "repair_insulation");
        assertEquals("Сушка и пропитка обмотки ЭД-55", repair.path("metadata").path("defect").asText());
        assertEquals("2026-04-21", repair.path("metadata").path("elimination_date").asText());

        JsonNode measurementAfterRepair = entries.stream()
                .filter(entry -> "command".equals(entry.path("kind").asText()))
                .filter(entry -> "motor-ed55".equals(entry.path("object").asText()))
                .filter(entry -> "measure_insulation".equals(
                        entry.path("command").path("action").asText()))
                .filter(entry -> !entry.path("changes").isEmpty())
                .filter(entry -> "18.5".equals(entry.path("changes").get(0).path("after").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(
                        "второй замер изоляции не записан в журнал"));
        assertEquals("2.1", measurementAfterRepair.path("changes").get(0).path("before").asText());
        assertEquals("2026-04-21", measurementAfterRepair.path("metadata").path("elimination_date").asText());

        // «Замечания по результатам проверки» → remark возврата на доработку.
        JsonNode rework = findCommand(entries, "compressor-k2", "return_for_rework");
        assertEquals("ЭД-55: изоляция ниже нормы, требуется сушка и пропитка",
                rework.path("metadata").path("remark").asText());

        // Отказ приёмки: запись есть, но состояние и замеры не изменились.
        JsonNode rejectedAccept = entries.stream()
                .filter(entry -> "command".equals(entry.path("kind").asText()))
                .filter(entry -> "accept".equals(
                        entry.path("command").path("action").asText()))
                .filter(entry -> "rejected".equals(entry.path("result").asText()))
                .findFirst().orElseThrow();
        assertEquals("condition_failed", rejectedAccept.path("reason_code").asText());
        assertEquals("inspection", rejectedAccept.path("state_before").asText());
        assertEquals("inspection", rejectedAccept.path("state_after").asText());
        assertEquals(0, rejectedAccept.path("changes").size());
        assertEquals("compressor-k2", rejectedAccept.path("object").asText());
        assertEquals("2026-04-19", rejectedAccept.path("metadata").path("actual_date").asText(),
                "метаданные отклонённой команды тоже попадают в журнал");
    }

    @Test
    @DisplayName("JSONL: seq монотонен, caused_by связывает цепочку «команда → события»")
    void seqAndCausalityReconstructEventChain() throws IOException {
        TorHarness harness = TorHarness.working();
        Path logFile = tempDir.resolve("audit.jsonl");
        ObjectMapper mapper = new ObjectMapper();

        try (JsonLinesLog audit = new JsonLinesLog(logFile, mapper, true)) {
            Session session = session(harness, audit);
            session.start("morozov", "pump-n1");
            session.start("ilin", "motor-ed41");
            session.start("morozov", "bearing-pu01");
            session.action("morozov", "pump-n1", "start_maintenance");
            session.measure("morozov", "bearing-pu01", "measure_vibration", Map.of("vibration", 2.3));
            session.action("morozov", "bearing-pu01", "vibration_test");
            session.measure("ilin", "motor-ed41", "measure_insulation",
                    Map.of("insulation_resistance", 28.0));
            session.action("ilin", "motor-ed41", "insulation_test");
            session.measure("morozov", "pump-n1", "measure_corpus_temp", Map.of("corpus_temp", 42));
            session.action("morozov", "pump-n1", "submit_for_inspection");
            session.action("egorov", "pump-n1", "accept");

            session.measure("morozov", "bearing-pu01", "measure_vibration", Map.of("vibration", 6.4));
            session.action("morozov", "bearing-pu01", "record_fault",
                    Map.of(),
                    Map.of("journal_entry", 4, "defect", "Повышенная вибрация ПУ-01 6,4 мм/с"));
        }

        List<JsonNode> entries = readEntries(logFile, mapper);

        // seq — монотонный номер записи с 1, без пропусков.
        for (int index = 0; index < entries.size(); index++) {
            assertEquals(index + 1, entries.get(index).path("seq").asInt(),
                    "seq начинается с 1 и растёт на 1");
            assertFalse(entries.get(index).path("ts").asText().isBlank(), "у записи есть метка времени");
            assertTrue(List.of("command", "event").contains(
                    entries.get(index).path("entry_type").asText()),
                    "entry_type различает вид записи");
        }

        JsonNode recordFault = findCommand(entries, "bearing-pu01", "record_fault");
        int recordFaultSeq = recordFault.path("seq").asInt();
        assertTrue(recordFaultSeq > 1);
        String recordFaultCommandId = recordFault.path("command_id").asText();

        // Первый шаг цепочки: node_fault связан с командой через command_id,
        // а его event_id — родитель для событий второго шага.
        List<JsonNode> chain = entries.stream()
                .filter(TorJournalLogTest::isEvent)
                .filter(entry -> recordFaultCommandId.equals(entry.path("command_id").asText()))
                .filter(entry -> "node_fault".equals(entry.path("event").asText()))
                .toList();
        assertEquals(1, chain.size(), "из команды record_fault порождено одно событие node_fault");
        JsonNode fault = chain.getFirst();
        assertEquals("node_fault", fault.path("event").asText());
        assertEquals("bearing-pu01", fault.path("source").asText());
        assertEquals("pump-n1", fault.path("recipient").asText());
        assertEquals("operating", fault.path("state_before").asText());
        assertEquals("maintenance", fault.path("state_after").asText());
        assertEquals("accept", fault.path("last_action_after").asText(),
                "событие не меняет принятое решение агрегата");

        // Второй шаг цепочки: события владельца ссылаются на event_id события node_fault.
        String faultEventId = fault.path("event_id").asText();
        List<JsonNode> secondLevel = entries.stream()
                .filter(TorJournalLogTest::isEvent)
                .filter(entry -> faultEventId.equals(entry.path("caused_by_event").asText()))
                .toList();
        assertEquals(2, secondLevel.size(), "владелец рассылает событие обоим узлам");
        assertTrue(secondLevel.stream()
                        .anyMatch(entry -> "motor-ed41".equals(entry.path("recipient").asText())
                                && "accepted".equals(entry.path("result").asText())),
                "исправный узел переведён в ремонт");
        assertTrue(secondLevel.stream()
                        .anyMatch(entry -> "bearing-pu01".equals(entry.path("recipient").asText())
                                && "rejected".equals(entry.path("result").asText())
                                && "no_event_transition".equals(entry.path("reason_code").asText())),
                "узел в состоянии fault не имеет обработчика maintenance_started");
    }

    @Test
    @DisplayName("JSON: квитанция команды содержит изменения, метаданные и доставки")
    void commandReceiptExposesChangesAndMetadata() {
        TorHarness harness = TorHarness.working();
        harness.start("morozov", "pump-n1");
        harness.start("ilin", "motor-ed41");
        harness.start("morozov", "bearing-pu01");

        CommandResult started = harness.action("morozov", "pump-n1", "start_maintenance",
                Map.of(),
                Map.of("journal_entry", 1, "work_type", "Техническое обслуживание (ТО-1)"));
        assertAccepted(started, "maintenance");
        assertEquals(Map.of("journal_entry", 1, "work_type", "Техническое обслуживание (ТО-1)"),
                started.metadata(), "квитанция команды содержит переданные метаданные");
        assertEquals(2, started.emittedEventIds().size());
        assertEquals(2, started.deliveries().size());

        CommandResult measured = harness.action("ilin", "motor-ed41", "measure_insulation",
                Map.of("insulation_resistance", 28.0), Map.of());
        assertAccepted(measured, "maintenance");
        assertEquals(1, measured.changes().size());
        assertEquals("insulation_resistance", measured.changes().getFirst().parameter());
        assertDecimalEquals("21.0", measured.changes().getFirst().before(), "замер до");
        assertDecimalEquals("28.0", measured.changes().getFirst().after(), "замер после");
        assertTrue(measured.deliveries().isEmpty(), "у замера нет исходящих событий");
        assertNull(measured.metadata(), "без meta метаданные отсутствуют");

        // Квитанция отказа: причина непустая, изменений нет.
        CommandResult rejected = harness.action("egorov", "pump-n1", "accept");
        assertEquals(CommandOutcome.REJECTED, rejected.outcome());
        assertFalse(rejected.reason().isBlank());
        assertTrue(rejected.changes().isEmpty(), "отказ не меняет замеры");
        assertEquals(rejected.stateBefore(), rejected.stateAfter());
        assertNotNull(harness.lastEntry());
    }

    private static List<String> toList(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asText()));
        return values;
    }
}
