package ru.etu.mopis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ru.etu.mopis.audit.AuditEntry;
import ru.etu.mopis.audit.CommandEntry;
import ru.etu.mopis.audit.JsonLinesLog;
import ru.etu.mopis.command.CommandMessage;
import ru.etu.mopis.command.CommandResult;
import ru.etu.mopis.command.ProcessService;
import ru.etu.mopis.support.TorHarness;

/**
 * Воспроизведение дефектов ядра, найденных при тестировании задания 3-2.
 *
 * <p>Класс оставлен <b>включённым</b>: каждый тест описывает ожидаемое по спецификации
 * поведение. Пока дефект не исправлен, соответствующий тест падает — это и есть
 * воспроизведение для {@code debugger}. После исправления {@code src/main/java}
 * тесты должны пройти без правок.</p>
 *
 * <p>Файл не меняет рабочие {@code config/} и {@code src/main/java}.</p>
 */
@DisplayName("DEF: воспроизведение дефектов ядра")
class TorDefectsTest {

    @TempDir
    Path tempDir;

    /**
     * DEF-1. Записи доставки события получают {@code "kind":"command"}.
     *
     * <p>Спецификация §6.2: {@code kind} = {@code "command"} у команды и {@code "event"}
     * у попытки доставки. {@link JsonLinesLog#writeEvent} передаёт в
     * {@code writeEnvelopePrefix} константу {@link ru.etu.mopis.audit.EntryType#COMMAND}
     * вместо {@code EVENT}, поэтому внешняя программа не может отличить событие от команды
     * по полю {@code kind} (различимо только по {@code entry_type}).</p>
     */
    @Test
    @DisplayName("DEF-1: у записи события в JSONL kind = event, а не command")
    void eventEntryKindMustBeEvent() throws IOException {
        TorHarness harness = TorHarness.working();
        Path logFile = tempDir.resolve("audit.jsonl");
        ObjectMapper mapper = new ObjectMapper();

        try (JsonLinesLog audit = new JsonLinesLog(logFile, mapper, true)) {
            ProcessService service = new ProcessService(harness.engine(), audit);
            service.send(CommandMessage.start("morozov", "pump-n1"));
            service.send(CommandMessage.start("ilin", "motor-ed41"));
            service.send(CommandMessage.start("morozov", "bearing-pu01"));
            service.send(CommandMessage.action("morozov", "pump-n1", "start_maintenance"));
        }

        List<JsonNode> entries = new java.util.ArrayList<>();
        for (String line : Files.readAllLines(logFile, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                entries.add(mapper.readTree(line));
            }
        }

        JsonNode event = entries.stream()
                .filter(entry -> "event".equals(entry.path("entry_type").asText()))
                .findFirst().orElseThrow();
        assertEquals("maintenance_started", event.path("event").asText());
        assertEquals("event", event.path("kind").asText(),
                "spec §6.2: у записи доставки kind = \"event\". Факт: kind = \""
                        + event.path("kind").asText() + "\" (JsonLinesLog.writeEvent передаёт EntryType.COMMAND)");
    }

    /**
     * DEF-2. Команда с {@code null} во входах роняет обработку {@link NullPointerException}.
     *
     * <p>Спецификация §5.3/§3.4: {@code null} в {@code inputs} — отказ {@code invalid_input},
     * состояние и замеры не меняются, запись в журнал обязательна. Фактически
     * {@link ru.etu.mopis.command.CommandMessage} допускает {@code null}-значение,
     * а {@link CommandEntry} вызывает {@code Map.copyOf(inputs)}, который бросает NPE.
     * Исключение вылетает из {@link ProcessService#send}, запись в журнал не пишется.</p>
     */
    @Test
    @DisplayName("DEF-2: null во inputs — отказ invalid_input, а не NullPointerException")
    void nullInputMustBeRejectedNotCrash() {
        TorHarness harness = TorHarness.working();
        harness.start("morozov", "pump-n1");
        harness.start("ilin", "motor-ed41");
        harness.start("morozov", "bearing-pu01");
        harness.action("morozov", "pump-n1", "start_maintenance");

        Map<String, Object> inputs = new java.util.HashMap<>();
        inputs.put("insulation_resistance", null);

        CommandResult result = harness.action("ilin", "motor-ed41", "measure_insulation",
                inputs, Map.of());

        assertEquals("rejected", result.outcome().wireName(),
                "spec §5.3: null-значение входа — отказ invalid_input");
        assertEquals("invalid_input", ((CommandEntry) harness.lastEntry()).reasonCode());
        assertEquals("maintenance", result.stateAfter(), "отказ не меняет состояние");
        assertTrue(result.changes().isEmpty(), "отказ не меняет замер");
        assertNotNull(harness.lastEntry(), "отказ записан в журнал");
    }

    /**
     * DEF-3. {@code user_not_found} не попадает в {@code reason_code}.
     *
     * <p>Спецификация §6.3 требует машиночитаемый код {@code user_not_found}. Фактически
     * {@link ru.etu.mopis.command.StartCommand} и
     * {@link ru.etu.mopis.command.ActionCommand} находят пользователя сами и бросают
     * {@code RejectedException} без кода, поэтому проверка с кодом в
     * {@link ru.etu.mopis.fsm.ProcessEngine#start} недостижима, а {@code reason_code}
     * в журнале равен {@code null}.</p>
     */
    @Test
    @DisplayName("DEF-3: неизвестный пользователь — reason_code = user_not_found")
    void unknownUserMustHaveReasonCode() {
        TorHarness harness = TorHarness.working();

        CommandResult start = harness.start("nobody", "pump-n1");
        assertEquals("rejected", start.outcome().wireName());
        AuditEntry entry = harness.lastEntry();
        assertEquals("user_not_found", entry.reasonCode(),
                "spec §6.3: user_not_found. Факт: reason_code = " + entry.reasonCode());
        assertFalse(entry.reason().isBlank());

        harness.start("morozov", "pump-n1");
        CommandResult action = harness.action("nobody", "pump-n1", "start_maintenance");
        assertEquals("rejected", action.outcome().wireName());
        assertEquals("user_not_found", harness.lastEntry().reasonCode(),
                "то же для команды action");
    }
}
