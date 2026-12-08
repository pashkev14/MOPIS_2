package ru.etu.mopis.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import ru.etu.mopis.audit.AuditEntry;
import ru.etu.mopis.audit.CommandEntry;
import ru.etu.mopis.audit.EventEntry;
import ru.etu.mopis.audit.MemoryLog;
import ru.etu.mopis.audit.ParamChange;
import ru.etu.mopis.command.CommandMessage;
import ru.etu.mopis.command.CommandResult;
import ru.etu.mopis.command.ProcessService;
import ru.etu.mopis.config.ApplicationModel;
import ru.etu.mopis.config.ConfigurationLoader;
import ru.etu.mopis.error.CommandOutcome;
import ru.etu.mopis.fsm.ProcessEngine;
import ru.etu.mopis.fsm.ProcessInstance;
import ru.etu.mopis.type.Obj;

/**
 * Обвязка тестов варианта 3 (журнал ТОиР насосов и компрессоров СУГ).
 *
 * <p>В отличие от {@link TestHarness}, который работает на legacy-фикстуре 3-1-1/3-1-2,
 * этот harness загружает <b>рабочую</b> конфигурацию {@code config/} — то есть проверяет
 * именно тот артефакт, который сдаётся по заданию 3-2. Конфигурация только читается:
 * любые изменения делаются во временной копии ({@link #copyWorkingConfig(Path)}).</p>
 *
 * <p>Предметные имена (объекты, действия, состояния, роли) приходят из YAML; в Java-коде
 * harness их не интерпретирует.</p>
 */
public final class TorHarness {

    /** Рабочий каталог конфигурации варианта 3. */
    public static final Path CONFIG_DIR = Path.of("config");

    /** Имя файла сценария в каталоге конфигурации. */
    public static final String DEMO_FILE = "demo.yaml";

    private final ApplicationModel model;
    private final ProcessEngine engine;
    private final MemoryLog log;
    private final ProcessService service;

    private TorHarness(ApplicationModel model) {
        this.model = model;
        this.engine = new ProcessEngine(
                model.classes(), model.objects(), model.users(), model.templates());
        this.log = new MemoryLog();
        this.service = new ProcessService(engine, log);
    }

    /** Свежий запуск на рабочей конфигурации {@code config/}. */
    public static TorHarness working() {
        return from(CONFIG_DIR);
    }

    /** Свежий запуск на произвольном каталоге конфигурации (например, временном). */
    public static TorHarness from(Path configDir) {
        return new TorHarness(new ConfigurationLoader().load(configDir));
    }

    /** Запуск на уже загруженной модели. */
    public static TorHarness of(ApplicationModel model) {
        return new TorHarness(model);
    }

    // ------------------------------------------------------------------ доступ

    public ApplicationModel model() {
        return model;
    }

    public ProcessEngine engine() {
        return engine;
    }

    public MemoryLog log() {
        return log;
    }

    public ProcessService service() {
        return service;
    }

    public String state(String objectId) {
        return engine.stateOf(objectId);
    }

    public String lastAction(String objectId) {
        return engine.instanceOf(objectId).map(ProcessInstance::lastActionId).orElse(null);
    }

    /** Идентификатор шаблона процесса, запущенного над объектом, или {@code null}. */
    public String instanceProcess(String objectId) {
        return engine.instanceOf(objectId).map(ProcessInstance::processId).orElse(null);
    }

    public Obj object(String objectId) {
        return model.objects().require(objectId);
    }

    /** Значение параметра объекта или {@code null}. */
    public Object value(String objectId, String paramId) {
        return object(objectId).value(paramId);
    }

    public List<AuditEntry> entries() {
        return log.entries();
    }

    public List<CommandEntry> commandEntries() {
        return entries().stream()
                .filter(CommandEntry.class::isInstance)
                .map(CommandEntry.class::cast)
                .toList();
    }

    public List<EventEntry> eventEntries() {
        return entries().stream()
                .filter(EventEntry.class::isInstance)
                .map(EventEntry.class::cast)
                .toList();
    }

    public AuditEntry lastEntry() {
        return log.last();
    }

    /** Последняя запись команды (без учёта записей событий). */
    public CommandEntry lastCommand() {
        List<CommandEntry> commands = commandEntries();
        return commands.isEmpty() ? null : commands.getLast();
    }

    public List<EventEntry> events(String eventName) {
        return eventEntries().stream()
                .filter(entry -> eventName.equals(entry.eventName()))
                .toList();
    }

    public List<EventEntry> eventsTo(String objectId) {
        return eventEntries().stream()
                .filter(entry -> objectId.equals(entry.recipientObjectId()))
                .toList();
    }

    // ------------------------------------------------------------------ команды

    public CommandResult send(CommandMessage message) {
        return service.send(message);
    }

    public CommandResult start(String userId, String objectId) {
        return service.send(CommandMessage.start(userId, objectId));
    }

    public CommandResult action(String userId, String objectId, String actionId) {
        return service.send(CommandMessage.action(userId, objectId, actionId));
    }

    public CommandResult action(String userId,
                                String objectId,
                                String actionId,
                                Map<String, Object> inputs,
                                Map<String, Object> meta) {
        return service.send(CommandMessage.action(userId, objectId, actionId, inputs, meta));
    }

    /** Команда с замерами, но без журнальных метаданных. */
    public CommandResult measure(String userId, String objectId, String actionId,
                                 Map<String, Object> inputs) {
        return action(userId, objectId, actionId, inputs, Map.of());
    }

    public CommandResult sendAll(List<CommandMessage> commands) {
        CommandResult last = null;
        for (CommandMessage command : commands) {
            last = service.send(command);
        }
        return last;
    }

    /**
     * Запускает процесс агрегата и обоих его узлов, затем плановый ТОиР.
     * Нужен тестам доработок ядра: они проверяют механизм, а не пролог сценария.
     */
    public void openPlannedMaintenance(String equipmentId, String equipmentUser,
                                       String nodeA, String nodeAUser,
                                       String nodeB, String nodeBUser,
                                       String maintenanceAction) {
        start(equipmentUser, equipmentId);
        start(nodeAUser, nodeA);
        start(nodeBUser, nodeB);
        action(equipmentUser, equipmentId, maintenanceAction);
    }

    // ------------------------------------------------------------------ проверки

    /** Команда принята; состояние процесса после неё — {@code expectedState}. */
    public static void assertAccepted(CommandResult result, String expectedState) {
        assertEquals(CommandOutcome.ACCEPTED, result.outcome(),
                () -> "ожидался accepted, получено " + result.outcome() + ": " + result.reason());
        assertNull(result.reason(), "у успешной команды причины отказа нет");
        assertEquals(expectedState, result.stateAfter(), "состояние после команды");
    }

    /** Команда отклонена: состояние не изменилось, причина непустая. */
    public static void assertRejected(CommandResult result) {
        assertEquals(CommandOutcome.REJECTED, result.outcome(),
                () -> "ожидался rejected, получено " + result.outcome() + ": " + result.reason());
        assertFalse(result.reason() == null || result.reason().isBlank(),
                "причина отказа должна быть непустой");
        assertEquals(result.stateBefore(), result.stateAfter(), "отказ не меняет состояние процесса");
    }

    public static void assertRejected(CommandResult result, String expectedState) {
        assertRejected(result);
        assertEquals(expectedState, result.stateAfter(), "состояние после отказа");
    }

    /**
     * Отказ с конкретным машиночитаемым кодом. Код причины пишется только в журнал
     * (у {@link CommandResult} его нет), поэтому проверяется последняя запись команды.
     */
    public void assertRejectedWithCode(CommandResult result, String expectedState, String expectedCode) {
        assertRejected(result, expectedState);
        assertRejectedEntry(lastCommand(), expectedCode);
    }

    /** Изменение замера {@code parameter}: before → after, сравнение по числу. */
    public static void assertChange(CommandResult result,
                                    String parameter,
                                    String expectedBefore,
                                    String expectedAfter) {
        ParamChange change = result.changes().stream()
                .filter(candidate -> parameter.equals(candidate.parameter()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("нет изменения параметра '" + parameter
                        + "' в " + result.changes()));
        assertDecimalEquals(expectedBefore, change.before(), parameter + " before");
        assertDecimalEquals(expectedAfter, change.after(), parameter + " after");
    }

    public static void assertDecimalEquals(String expected, Object actual, String what) {
        assertNotNull(actual, what + ": значение не задано");
        assertEquals(0, new BigDecimal(expected).compareTo(decimal(actual)),
                () -> what + ": ожидалось " + expected + ", получено " + actual);
    }

    public static BigDecimal decimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        return new BigDecimal(String.valueOf(value));
    }

    // ------------------------------------------------------------------ временная конфигурация

    /** Копирует рабочий {@code config/} во временный каталог; рабочие файлы не меняются. */
    public static Path copyWorkingConfig(Path target) throws IOException {
        Files.createDirectories(target);
        try (Stream<Path> files = Files.list(CONFIG_DIR)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Files.copy(file, target.resolve(file.getFileName()),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        }
        return target;
    }

    public static void write(Path file, String content) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    /** Содержимое файла с нормализованными переводами строк. */
    public static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    public static void patch(Path file, String oldText, String newText) throws IOException {
        String content = read(file);
        if (!content.contains(oldText)) {
            throw new IllegalStateException(file + ": не найден фрагмент для замены:\n" + oldText);
        }
        write(file, content.replace(oldText, newText));
    }

    public static void append(Path file, String block) throws IOException {
        write(file, read(file) + block);
    }

    // ------------------------------------------------------------------ сценарий журнала

    /**
     * Читает {@code demo.yaml} каталога как список команд, включая {@code inputs} и {@code meta}.
     * Повторяет разбор {@code Main.readDemo}, но доступен тестам.
     */
    public static List<CommandMessage> demoCommands(Path configDir) {
        Path file = configDir.resolve(DEMO_FILE);
        ObjectMapper yaml = new ObjectMapper(new YAMLFactory());
        JsonNode root;
        try (InputStream in = Files.newInputStream(file)) {
            root = yaml.readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException("не удалось прочитать " + file, e);
        }
        JsonNode list = root == null ? null : root.get("commands");
        if (list == null || !list.isArray()) {
            throw new IllegalStateException(file + ": ожидался список команд");
        }
        List<CommandMessage> commands = new ArrayList<>();
        for (JsonNode node : list) {
            commands.add(new CommandMessage(
                    text(node, "type"),
                    text(node, "user"),
                    text(node, "object"),
                    text(node, "action"),
                    scalars(node.get("inputs")),
                    scalars(node.get("meta"))));
        }
        return commands;
    }

    private static Map<String, Object> scalars(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            return Map.of();
        }
        Map<String, Object> values = new LinkedHashMap<>();
        node.fields().forEachRemaining(entry ->
                values.put(entry.getKey(), scalar(entry.getValue())));
        return values;
    }

    private static Object scalar(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isIntegralNumber()) {
            return node.longValue();
        }
        if (node.isFloatingPointNumber()) {
            return node.decimalValue();
        }
        return node.asText();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asText();
        return text.isBlank() ? null : text;
    }

    /** Проверка «команда принята и записана как принятая». */
    public static void assertAcceptedEntry(CommandEntry entry) {
        assertNotNull(entry, "запись команды существует");
        assertEquals(CommandOutcome.ACCEPTED, entry.result(), "запись команды: accepted");
        assertNull(entry.reason(), "у принятой команды нет причины отказа");
    }

    /** Проверка «команда отклонена и записана без изменений состояния». */
    public static void assertRejectedEntry(CommandEntry entry, String expectedCode) {
        assertNotNull(entry, "запись команды существует");
        assertEquals(CommandOutcome.REJECTED, entry.result(), "запись команды: rejected");
        assertFalse(entry.reason() == null || entry.reason().isBlank(),
                "у отказа есть человекочитаемая причина");
        assertEquals(entry.stateBefore(), entry.stateAfter(), "отказ не меняет состояние");
        assertTrue(entry.changes().isEmpty(), "отказ не меняет замеры");
        assertEquals(expectedCode, entry.reasonCode(), "машиночитаемый код причины");
    }
}
