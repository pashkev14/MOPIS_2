package ru.etu.mopis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ru.etu.mopis.audit.AuditEntry;
import ru.etu.mopis.audit.AuditLog;
import ru.etu.mopis.audit.CommandEntry;
import ru.etu.mopis.audit.EntryType;
import ru.etu.mopis.audit.EventEntry;
import ru.etu.mopis.audit.JsonLinesLog;
import ru.etu.mopis.command.CommandMessage;
import ru.etu.mopis.command.ProcessService;
import ru.etu.mopis.error.CommandOutcome;
import ru.etu.mopis.support.TestHarness;

/**
 * Обязательный сценарий §4.5 {@code docs/task_3-1-2.md}: по журналу можно проследить
 * исходную команду и порождённое ею событие.
 *
 * <p>Корреляция строится на {@code command_id} (общий у команды и всех доставок её цепочки),
 * {@code event_id} и {@code caused_by_event}. Проверяются и {@code MemoryLog}, и реальный
 * JSONL-файл ({@link JsonLinesLog}).</p>
 */
@DisplayName("Прослеживаемость команд и событий в AuditLog")
class AuditTraceabilityTest {

    @TempDir
    Path tempDir;

    private static final List<String> COMMAND_FIELDS = List.of(
            "command", "user", "object", "state_before", "state_after", "result", "reason",
            "entry_type", "command_id", "emitted_events");

    private static final List<String> EVENT_FIELDS = List.of(
            "entry_type", "event", "event_id", "command_id", "caused_by_event", "source",
            "recipient", "state_before", "state_after", "result", "reason", "emitted_events");

    // ------------------------------------------------------------------ MemoryLog

    @Test
    @DisplayName("Команда и её событие — отдельные записи с общим command_id")
    void commandAndEventShareCorrelationId() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-1");
        harness.start("volkova", "company-1");
        harness.action("volkova", "company-1", "approve");
        harness.action("morozov", "order-1", "submit");

        int before = harness.log().size();
        harness.action("volkova", "company-1", "revise");

        List<AuditEntry> created = harness.entries().subList(before, harness.log().size());
        assertEquals(2, created.size(), "успех источника и обработка события — две записи");

        CommandEntry command = (CommandEntry) created.get(0);
        EventEntry event = (EventEntry) created.get(1);
        assertEquals(EntryType.COMMAND, command.entryType());
        assertEquals(EntryType.EVENT, event.entryType());

        assertEquals("revise", command.actionId());
        assertEquals("volkova", command.userId());
        assertEquals("company-1", command.objectId());
        assertEquals(CommandOutcome.ACCEPTED, command.result());
        assertNotNull(command.commandId(), "у команды есть идентификатор корреляции");

        // Общий идентификатор связи.
        assertEquals(command.commandId(), event.commandId(),
                "event.command_id совпадает с command_id команды");
        // Событие, непосредственно порождённое переходом команды.
        assertEquals(List.of(event.eventId()), command.emittedEventIds(),
                "event_id входит в emitted_events команды");
        assertNull(event.causedByEventId(), "сообщение первого уровня порождено командой");

        // Всю цепочку можно выбрать по одному значению.
        assertEquals(2, harness.chainOf(command.commandId()).size());
        assertEquals(Set.of("command", "event"),
                harness.chainOf(command.commandId()).stream()
                        .map(entry -> entry.entryType().wireName())
                        .collect(Collectors.toSet()));
    }

    @Test
    @DisplayName("Цепочка из двух событий: caused_by_event ссылается на event_id родителя")
    void chainedEventsReferenceParentEvent() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-3");
        harness.start("volkova", "company-3");
        harness.action("volkova", "company-3", "approve");

        int before = harness.log().size();
        harness.action("morozov", "order-3", "cancel");
        List<AuditEntry> created = harness.entries().subList(before, harness.log().size());

        assertEquals(3, created.size(), "команда + две попытки доставки");
        CommandEntry command = (CommandEntry) created.get(0);
        EventEntry first = (EventEntry) created.get(1);
        EventEntry second = (EventEntry) created.get(2);

        assertEquals(command.commandId(), first.commandId());
        assertEquals(command.commandId(), second.commandId(), "общий идентификатор связи");
        assertNull(first.causedByEventId());
        assertEquals(first.eventId(), second.causedByEventId(),
                "второе событие порождено доставкой первого");

        assertEquals(List.of(first.eventId()), command.emittedEventIds());
        assertEquals(List.of(second.eventId()), first.emittedEventIds(),
                "доставка первого события породила второе");
        assertTrue(second.emittedEventIds().isEmpty(), "цепочка завершилась");

        assertEquals(CommandOutcome.ACCEPTED, first.result());
        assertEquals(CommandOutcome.REJECTED, second.result());
        assertFalse(second.reason().isBlank(), "причина отказа второго шага записана");

        // Дерево порождения восстанавливается по трём записям одного command_id.
        assertEquals(3, harness.chainOf(command.commandId()).size());
    }

    @Test
    @DisplayName("Записи разных команд имеют разные command_id и разные цепочки")
    void distinctCommandsHaveDistinctChains() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-1");
        harness.start("volkova", "company-1");
        harness.action("volkova", "company-1", "approve");
        harness.action("morozov", "order-1", "submit");
        harness.action("volkova", "company-1", "revise");            // emit
        harness.action("volkova", "company-1", "approve");
        harness.action("morozov", "order-1", "submit");              // принят снова
        harness.action("volkova", "company-1", "revise");            // emit

        List<CommandEntry> commands = harness.commandEntries();
        Set<String> ids = commands.stream().map(CommandEntry::commandId).collect(Collectors.toSet());
        assertEquals(commands.size(), ids.size(), "command_id уникален для каждой команды");

        long commandsWithEmit = commands.stream()
                .filter(command -> !command.emittedEventIds().isEmpty())
                .count();
        assertEquals(2, commandsWithEmit, "две команды revise породили события");
        assertEquals(2, harness.eventEntries().size());

        for (CommandEntry command : commands) {
            List<AuditEntry> chain = harness.chainOf(command.commandId());
            assertTrue(chain.contains(command), "команда входит в свою цепочку");
            assertEquals(1 + command.emittedEventIds().size(), chain.size(),
                    "цепочка = запись команды + её непосредственные доставки");
        }
    }

    @Test
    @DisplayName("Отказ источника не оставляет записей событий: цепочка состоит из одной команды")
    void rejectedSourceHasNoEvents() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-unlinked");
        harness.action("morozov", "order-unlinked", "cancel");       // emit без связи → отказ

        CommandEntry command = harness.commandEntries().getLast();
        assertEquals(CommandOutcome.REJECTED, command.result());
        assertTrue(command.emittedEventIds().isEmpty());
        assertEquals(1, harness.chainOf(command.commandId()).size(),
                "только запись команды, событий нет");
        assertTrue(harness.eventEntries().isEmpty());
    }

    @Test
    @DisplayName("Успех источника и отказ получателя — две разные записи, а не общий отказ")
    void successAndRejectedDeliveryAreSeparateEntries() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-orphan");

        int before = harness.log().size();
        harness.action("morozov", "order-orphan", "cancel");
        List<AuditEntry> created = harness.entries().subList(before, harness.log().size());
        assertEquals(2, created.size());

        CommandEntry source = (CommandEntry) created.get(0);
        EventEntry delivery = (EventEntry) created.get(1);
        assertEquals(CommandOutcome.ACCEPTED, source.result());
        assertEquals("cancelled", source.stateAfter());
        assertEquals(CommandOutcome.REJECTED, delivery.result());
        assertEquals("company-9", delivery.recipientObjectId());
        assertNull(delivery.stateBefore());
        assertFalse(delivery.reason().isBlank());
        assertNotEquals(source.entryType(), delivery.entryType());
    }

    // ------------------------------------------------------------------ JsonLinesLog

    @Test
    @DisplayName("JSONL: команда и событие — разные строки с общим command_id, поля на месте")
    void jsonLinesLogContainsCorrelatedCommandAndEvent() throws IOException {
        TestHarness engine = TestHarness.standard();
        Path logFile = tempDir.resolve("logs").resolve("audit.jsonl");
        ObjectMapper mapper = new ObjectMapper();

        ProcessService service;
        try (JsonLinesLog audit = new JsonLinesLog(logFile, mapper)) {
            service = new ProcessService(engine.engine(), audit);
            service.send(CommandMessage.start("morozov", "order-1"));
            service.send(CommandMessage.start("volkova", "company-1"));
            service.send(CommandMessage.action("volkova", "company-1", "approve"));
            service.send(CommandMessage.action("morozov", "order-1", "submit"));

            int baseline = readLines(logFile).size();
            service.send(CommandMessage.action("volkova", "company-1", "revise"));

            List<String> lines = readLines(logFile);
            assertEquals(baseline + 2, lines.size(), "команда + доставка события");
            JsonNode command = mapper.readTree(lines.get(baseline));
            JsonNode event = mapper.readTree(lines.get(baseline + 1));

            assertEquals("command", command.get("entry_type").asText());
            assertEquals("event", event.get("entry_type").asText());
            assertEquals(COMMAND_FIELDS, fieldNames(command), "порядок полей записи команды");
            assertEquals(EVENT_FIELDS, fieldNames(event), "порядок полей записи события");

            String commandId = command.get("command_id").asText();
            assertEquals(commandId, event.get("command_id").asText(),
                    "общий идентификатор связи в файле");
            assertEquals(event.get("event_id").asText(),
                    command.get("emitted_events").get(0).asText(),
                    "event_id команды совпадает с записью события");
            assertTrue(event.get("caused_by_event").isNull());

            assertEquals("revise", command.get("command").get("action").asText());
            assertEquals("customer_changed", event.get("event").asText());
            assertEquals("company-1", event.get("source").asText());
            assertEquals("order-1", event.get("recipient").asText());
            assertEquals("ready", event.get("state_before").asText());
            assertEquals("preparing", event.get("state_after").asText());
            assertEquals("accepted", event.get("result").asText());
            assertTrue(event.get("reason").isNull());
        }
    }

    @Test
    @DisplayName("JSONL: отказ доставки записан с причиной и коррелирован с командой")
    void jsonLinesLogContainsRejectedDeliveryReason() throws IOException {
        TestHarness engine = TestHarness.standard();
        Path logFile = tempDir.resolve("audit.jsonl");
        ObjectMapper mapper = new ObjectMapper();

        try (JsonLinesLog audit = new JsonLinesLog(logFile, mapper)) {
            ProcessService service = new ProcessService(engine.engine(), audit);
            service.send(CommandMessage.start("morozov", "order-orphan"));
            service.send(CommandMessage.action("morozov", "order-orphan", "cancel"));
        }

        List<String> lines = readLines(logFile);
        assertEquals(3, lines.size(), "start + cancel + попытка доставки");
        JsonNode command = mapper.readTree(lines.get(1));
        JsonNode event = mapper.readTree(lines.get(2));

        assertEquals("accepted", command.get("result").asText());
        assertEquals("cancelled", command.get("state_after").asText());
        assertEquals(command.get("command_id").asText(), event.get("command_id").asText());

        assertEquals("rejected", event.get("result").asText());
        assertFalse(event.get("reason").asText().isBlank());
        assertTrue(event.get("reason").asText().contains("не запущен"),
                "причина отказа доставки: " + event.get("reason").asText());
        assertEquals("company-9", event.get("recipient").asText());
        assertTrue(event.get("state_before").isNull());
        assertTrue(event.get("state_after").isNull());
        assertEquals("order-orphan", event.get("source").asText());
    }

    @Test
    @DisplayName("Журнал демонстрационного сценария: одна запись команды на команду, события коррелированы")
    void demoScenarioLogIsTraceable() {
        TestHarness harness = TestHarness.standard();
        List<CommandMessage> commands = TestHarness.demoCommands();
        for (CommandMessage command : commands) {
            harness.send(command);
        }

        assertEquals(commands.size(), harness.commandEntries().size(),
                "ровно одна запись команды на каждую команду");
        assertFalse(harness.eventEntries().isEmpty(), "сценарий содержит доставки событий");

        // Каждая запись события входит в цепочку ровно одной команды.
        Set<String> commandIds = harness.commandEntries().stream()
                .map(CommandEntry::commandId)
                .collect(Collectors.toSet());
        for (EventEntry event : harness.eventEntries()) {
            assertTrue(commandIds.contains(event.commandId()),
                    "event.command_id ссылается на существующую команду: " + event.commandId());
            assertNotNull(event.eventId());
            assertNotNull(event.sourceObjectId());
            assertNotNull(event.recipientObjectId());
            if (event.result() != CommandOutcome.ACCEPTED) {
                assertFalse(event.reason() == null || event.reason().isBlank(),
                        "у отказа доставки есть причина: " + event);
                assertEquals(event.stateBefore(), event.stateAfter(),
                        "отказ доставки не меняет получателя: " + event);
            }
        }

        // emitted_events команд и caused_by_event событий ссылаются на известные event_id.
        Set<String> eventIds = harness.eventEntries().stream()
                .map(EventEntry::eventId)
                .collect(Collectors.toSet());
        for (CommandEntry command : harness.commandEntries()) {
            assertTrue(eventIds.containsAll(command.emittedEventIds()),
                    "все порождённые командой сообщения попали в журнал: " + command.commandId());
        }
        for (EventEntry event : harness.eventEntries()) {
            if (event.causedByEventId() != null) {
                assertTrue(eventIds.contains(event.causedByEventId()),
                        "родительское событие существует: " + event.causedByEventId());
            }
        }

        // Состояние документа 3-1-1 не изменилось расширением журнала.
        assertEquals("allowed", harness.state("cmp-1"));
        assertEquals("done", harness.state("order-1"),
                "сценарий завершил заказ подтверждением");
        assertEquals("confirm", harness.lastAction("order-1"));
    }

    // ------------------------------------------------------------------ помощники

    private static List<String> readLines(Path file) throws IOException {
        return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                .filter(line -> !line.isBlank())
                .toList();
    }

    private static List<String> fieldNames(JsonNode node) {
        Iterator<String> names = node.fieldNames();
        return java.util.stream.StreamSupport
                .stream(((Iterable<String>) () -> names).spliterator(), false)
                .toList();
    }
}
