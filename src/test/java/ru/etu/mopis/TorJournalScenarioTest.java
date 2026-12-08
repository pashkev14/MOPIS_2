package ru.etu.mopis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ru.etu.mopis.support.TorHarness.assertAccepted;
import static ru.etu.mopis.support.TorHarness.assertChange;
import static ru.etu.mopis.support.TorHarness.assertDecimalEquals;
import static ru.etu.mopis.support.TorHarness.assertRejected;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import ru.etu.mopis.audit.CommandEntry;
import ru.etu.mopis.audit.EventEntry;
import ru.etu.mopis.command.CommandMessage;
import ru.etu.mopis.command.CommandResult;
import ru.etu.mopis.error.CommandOutcome;
import ru.etu.mopis.event.EventDelivery;
import ru.etu.mopis.support.TorHarness;

/**
 * Группа 1 — сценарий журнала ТОиР (вариант 3, ГОСТ Р 54982-2012, Приложение Ц).
 *
 * <p>Проверяется воспроизведение пяти хронологических записей журнала по рабочей
 * конфигурации {@code config/}: плановый цикл, выявление и устранение дефекта,
 * повторный цикл на той же единице, оба подвида оборудования и двустороннее
 * взаимодействие процессов оборудования и узлов.</p>
 *
 * <p>Ожидания соответствуют {@code docs/spec.md} §8.1 (S1–S5). Числа в {@code changes}
 * сверяются по значению ({@link java.math.BigDecimal}), поэтому тест не зависит от
 * того, записан замер как {@code 2.3} или {@code 2.30}.</p>
 */
@DisplayName("Сценарий журнала ТОиР: плановый цикл, дефект, повторный цикл, подвиды")
class TorJournalScenarioTest {

    private static final String EQUIPMENT_PROCESS = "equipment_maintenance";

    /** Пролог строки 1: запуск процессов агрегата и двух узлов. */
    private static void startPumpWithNodes(TorHarness harness,
                                           String equipment,
                                           String motor,
                                           String bearing) {
        assertAccepted(harness.start("morozov", equipment), "operating");
        assertAccepted(harness.start("ilin", motor), "serviceable");
        assertAccepted(harness.start("morozov", bearing), "serviceable");
    }

    /** Замер + контрольное испытание узла (ПУ): «сильный» путь в исправное состояние. */
    private static void testBearing(TorHarness harness, String bearing, String vibration) {
        assertAccepted(harness.measure("morozov", bearing, "measure_vibration",
                Map.of("vibration", vibration)), "maintenance");
        assertAccepted(harness.action("morozov", bearing, "vibration_test"), "serviceable");
    }

    /** Замер + контрольное испытание узла (ЭД). */
    private static void testMotor(TorHarness harness, String motor, String insulation) {
        assertAccepted(harness.measure("ilin", motor, "measure_insulation",
                Map.of("insulation_resistance", insulation)), "maintenance");
        assertAccepted(harness.action("ilin", motor, "insulation_test"), "serviceable");
    }

    // ------------------------------------------------------------------ S1

    @Test
    @DisplayName("S1: плановый ТО-1 насоса Н-1 — полный цикл operating → maintenance → inspection → operating")
    void plannedMaintenanceCycleForPump() {
        TorHarness harness = TorHarness.working();
        startPumpWithNodes(harness, "pump-n1", "motor-ed41", "bearing-pu01");

        // T1: плановый ТОиР порождает maintenance_started обоим узлам группы nodes.
        CommandResult started = harness.action("morozov", "pump-n1", "start_maintenance",
                Map.of(),
                Map.of("journal_entry", 1,
                        "work_type", "Техническое обслуживание (ТО-1)",
                        "planned_date", "2026-02-12",
                        "actual_date", "2026-02-12"));
        assertAccepted(started, "maintenance");
        assertEquals(2, started.emittedEventIds().size(), "по сообщению на каждый узел");
        assertEquals(List.of("motor-ed41", "bearing-pu01"),
                started.deliveries().stream().map(EventDelivery::recipientObjectId).toList(),
                "адресация группой nodes: сначала часть motor, затем bearing");
        for (EventDelivery delivery : started.deliveries()) {
            assertEquals(CommandOutcome.ACCEPTED, delivery.outcome());
            assertEquals("serviceable", delivery.stateBefore());
            assertEquals("maintenance", delivery.stateAfter());
        }

        // Замеры и контрольные испытания узлов; в логе видно before → after.
        CommandResult vibration = harness.measure("morozov", "bearing-pu01", "measure_vibration",
                Map.of("vibration", 2.3));
        assertAccepted(vibration, "maintenance");
        assertChange(vibration, "vibration", "2.9", "2.3");
        assertAccepted(harness.action("morozov", "bearing-pu01", "vibration_test"), "serviceable");

        CommandResult insulation = harness.measure("ilin", "motor-ed41", "measure_insulation",
                Map.of("insulation_resistance", 28.0));
        assertAccepted(insulation, "maintenance");
        assertChange(insulation, "insulation_resistance", "21.0", "28.0");
        assertAccepted(harness.action("ilin", "motor-ed41", "insulation_test"), "serviceable");

        CommandResult temperature = harness.measure("morozov", "pump-n1", "measure_corpus_temp",
                Map.of("corpus_temp", 42));
        assertAccepted(temperature, "maintenance");
        assertChange(temperature, "corpus_temp", "47", "42");

        // Две подписи бланка: исполнитель предъявляет, проверяющий принимает.
        assertAccepted(harness.action("morozov", "pump-n1", "submit_for_inspection"), "inspection");
        CommandResult accepted = harness.action("egorov", "pump-n1", "accept",
                Map.of(), Map.of("journal_entry", 1, "actual_date", "2026-02-12"));
        assertAccepted(accepted, "operating");

        assertEquals("operating", harness.state("pump-n1"));
        assertEquals("accept", harness.lastAction("pump-n1"));
        assertEquals("serviceable", harness.state("motor-ed41"));
        assertEquals("serviceable", harness.state("bearing-pu01"));
        assertEquals("insulation_test", harness.lastAction("motor-ed41"),
                "приёмка требует именно контрольного испытания");
        assertEquals("vibration_test", harness.lastAction("bearing-pu01"));

        // Журнал: записи команд с ролями, классом и шаблоном процесса.
        List<CommandEntry> commands = harness.commandEntries();
        assertEquals(11, commands.size(), "3 start + 8 действий");
        assertEquals(2, harness.eventEntries().size(), "два maintenance_started");
        CommandEntry startCommand = commands.get(3);
        assertEquals("mechanic", startCommand.userRoles().getFirst());
        assertEquals("pump", startCommand.objectClass());
        assertEquals(EQUIPMENT_PROCESS, startCommand.process());
        assertEquals(1L, ((Number) startCommand.metadata().get("journal_entry")).longValue());
        assertEquals("2026-02-12", startCommand.metadata().get("planned_date"));
        assertEquals(Map.of(), startCommand.inputs(), "у start_maintenance нет входов");
    }

    // ------------------------------------------------------------------ S2

    @Test
    @DisplayName("S2: выявление и устранение дефекта изоляции ЭД-55 без нарушения цикла")
    void defectDetectionAndEliminationForCompressor() {
        TorHarness harness = TorHarness.working();
        startPumpWithNodes(harness, "compressor-k2", "motor-ed55", "bearing-pu08");

        assertAccepted(harness.action("morozov", "compressor-k2", "start_maintenance"), "maintenance");
        assertAccepted(harness.measure("morozov", "bearing-pu08", "measure_vibration",
                Map.of("vibration", 3.2)), "maintenance");
        assertAccepted(harness.action("morozov", "bearing-pu08", "vibration_test"), "serviceable");

        // Дефект: падение сопротивления изоляции ниже допуска 5,0 МОм.
        CommandResult defect = harness.measure("ilin", "motor-ed55", "measure_insulation",
                Map.of("insulation_resistance", 2.1));
        assertAccepted(defect, "maintenance");
        assertChange(defect, "insulation_resistance", "12.0", "2.1");

        // Контрольное испытание отклонено условием; отказ не меняет решение и замер.
        CommandResult failedTest = harness.action("ilin", "motor-ed55", "insulation_test");
        assertRejected(failedTest, "maintenance");
        assertEquals("measure_insulation", harness.lastAction("motor-ed55"));
        assertDecimalEquals("2.1", harness.value("motor-ed55", "insulation_resistance"), "замер сохранён");
        assertTrue(failedTest.changes().isEmpty(), "у отказа нет изменений замеров");

        assertAccepted(harness.measure("morozov", "compressor-k2", "measure_corpus_temp",
                Map.of("corpus_temp", 64)), "maintenance");
        assertAccepted(harness.action("morozov", "compressor-k2", "submit_for_inspection"), "inspection");

        // Приёмка отклонена: узел не прошёл контрольное испытание.
        CommandResult rejectedAccept = harness.action("egorov", "compressor-k2", "accept",
                Map.of(), Map.of("journal_entry", 2, "actual_date", "2026-04-19"));
        assertRejected(rejectedAccept, "inspection");
        assertEquals("submit_for_inspection", harness.lastAction("compressor-k2"),
                "отказ не меняет последнее успешное действие");

        // Возврат на доработку с замечанием проверяющего; событие уводит оба узла в ремонт.
        CommandResult rework = harness.action("egorov", "compressor-k2", "return_for_rework",
                Map.of(),
                Map.of("journal_entry", 2,
                        "remark", "ЭД-55: изоляция ниже нормы, требуется сушка и пропитка"));
        assertAccepted(rework, "maintenance");
        assertEquals(2, rework.deliveries().size());
        assertEquals("maintenance", harness.state("motor-ed55"));
        assertEquals("maintenance", harness.state("bearing-pu08"),
                "повторный возврат уводит в ремонт и уже исправный узел");
        assertEquals("return_for_rework", harness.lastAction("compressor-k2"));
        assertEquals("ЭД-55: изоляция ниже нормы, требуется сушка и пропитка",
                harness.lastCommand().metadata().get("remark"));

        // Устранение: ремонт, новый замер 18,5 и успешное испытание.
        assertAccepted(harness.action("ilin", "motor-ed55", "repair_insulation",
                Map.of(), Map.of("journal_entry", 2, "elimination_date", "2026-04-21")), "maintenance");
        CommandResult repaired = harness.measure("ilin", "motor-ed55", "measure_insulation",
                Map.of("insulation_resistance", 18.5));
        assertAccepted(repaired, "maintenance");
        assertChange(repaired, "insulation_resistance", "2.1", "18.5");
        assertAccepted(harness.action("ilin", "motor-ed55", "insulation_test"), "serviceable");

        // Повторные замеры и испытания перед второй приёмкой.
        CommandResult repeatedVibration = harness.measure("morozov", "bearing-pu08", "measure_vibration",
                Map.of("vibration", 3.2));
        assertChange(repeatedVibration, "vibration", "3.2", "3.2");
        assertAccepted(harness.action("morozov", "bearing-pu08", "vibration_test"), "serviceable");
        assertAccepted(harness.action("morozov", "compressor-k2", "submit_for_inspection"), "inspection");
        assertAccepted(harness.action("egorov", "compressor-k2", "accept",
                Map.of(), Map.of("journal_entry", 2, "elimination_date", "2026-04-21")), "operating");

        assertEquals("operating", harness.state("compressor-k2"));
        // 64 °C проходит допуск компрессора (80 °C) — дефектом не считается.
        assertDecimalEquals("64", harness.value("compressor-k2", "corpus_temp"), "замер корпуса");
        assertEquals("2026-04-21",
                harness.lastCommand().metadata().get("elimination_date"),
                "дата устранения дефекта сохранена в метаданных");
    }

    // ------------------------------------------------------------------ S3, S5

    @Test
    @DisplayName("S3/S5: оба подвида обслуживаются одним шаблоном, но своими допусками")
    void bothSubtypesUseSameTemplateWithOwnTolerances() {
        TorHarness harness = TorHarness.working();

        // Насос Н-3 (строка 3).
        startPumpWithNodes(harness, "pump-n3", "motor-ed62", "bearing-pu14");
        assertAccepted(harness.action("morozov", "pump-n3", "start_maintenance"), "maintenance");
        assertAccepted(harness.measure("morozov", "bearing-pu14", "measure_vibration",
                Map.of("vibration", 1.9)), "maintenance");
        assertAccepted(harness.action("morozov", "bearing-pu14", "vibration_test"), "serviceable");
        assertAccepted(harness.measure("ilin", "motor-ed62", "measure_insulation",
                Map.of("insulation_resistance", 35.0)), "maintenance");
        assertAccepted(harness.action("ilin", "motor-ed62", "insulation_test"), "serviceable");
        assertAccepted(harness.measure("morozov", "pump-n3", "measure_corpus_temp",
                Map.of("corpus_temp", 38)), "maintenance");
        assertAccepted(harness.action("morozov", "pump-n3", "submit_for_inspection"), "inspection");
        assertAccepted(harness.action("egorov", "pump-n3", "accept"), "operating");

        // Компрессор К-2 (строка 5) — второй подвид, тот же автомат.
        startPumpWithNodes(harness, "compressor-k2", "motor-ed55", "bearing-pu08");
        assertAccepted(harness.action("morozov", "compressor-k2", "start_maintenance"), "maintenance");
        testBearing(harness, "bearing-pu08", "3.4");
        testMotor(harness, "motor-ed55", "17.0");
        assertAccepted(harness.measure("morozov", "compressor-k2", "measure_corpus_temp",
                Map.of("corpus_temp", 61)), "maintenance");
        assertAccepted(harness.action("morozov", "compressor-k2", "submit_for_inspection"), "inspection");
        assertAccepted(harness.action("egorov", "compressor-k2", "accept"), "operating");

        // Один шаблон на базовом классе: process_id одинаков, классы объектов разные.
        CommandEntry pumpStart = harness.commandEntries().stream()
                .filter(entry -> "pump-n3".equals(entry.objectId()))
                .findFirst().orElseThrow();
        CommandEntry compressorStart = harness.commandEntries().stream()
                .filter(entry -> "compressor-k2".equals(entry.objectId()))
                .findFirst().orElseThrow();
        assertEquals(EQUIPMENT_PROCESS, pumpStart.process());
        assertEquals(EQUIPMENT_PROCESS, compressorStart.process(), "тот же шаблон для подкласса");
        assertEquals("pump", pumpStart.objectClass());
        assertEquals("compressor", compressorStart.objectClass());

        // Допуск берётся из эффективного описания подкласса.
        assertDecimalEquals("60", harness.value("pump-n3", "max_corpus_temp"), "допуск насоса");
        assertDecimalEquals("80", harness.value("compressor-k2", "max_corpus_temp"), "допуск компрессора");
        assertEquals("operating", harness.state("pump-n3"));
        assertEquals("operating", harness.state("compressor-k2"));
    }

    // ------------------------------------------------------------------ S4 повторный цикл

    @Test
    @DisplayName("S4: повторный внеплановый ремонт той же единицы без перезапуска процесса")
    void repeatedUnscheduledCycleOnSameUnit() {
        TorHarness harness = TorHarness.working();

        // Первый (плановый) цикл строки 1.
        startPumpWithNodes(harness, "pump-n1", "motor-ed41", "bearing-pu01");
        assertAccepted(harness.action("morozov", "pump-n1", "start_maintenance"), "maintenance");
        testBearing(harness, "bearing-pu01", "2.3");
        testMotor(harness, "motor-ed41", "28.0");
        assertAccepted(harness.measure("morozov", "pump-n1", "measure_corpus_temp",
                Map.of("corpus_temp", 42)), "maintenance");
        assertAccepted(harness.action("morozov", "pump-n1", "submit_for_inspection"), "inspection");
        assertAccepted(harness.action("egorov", "pump-n1", "accept"), "operating");
        assertEquals("accept", harness.lastAction("pump-n1"));

        // Повторный цикл не перезапускает процесс: start отклоняется.
        CommandResult repeatedStart = harness.start("morozov", "pump-n1");
        assertRejected(repeatedStart, "operating");
        harness.assertRejectedWithCode(repeatedStart, "operating", "already_started");

        // Сбой подшипникового узла: замер вне допуска и фиксация дефекта.
        CommandResult vibration = harness.measure("morozov", "bearing-pu01", "measure_vibration",
                Map.of("vibration", 6.4));
        assertChange(vibration, "vibration", "2.3", "6.4");
        assertAccepted(harness.action("morozov", "bearing-pu01", "record_fault"), "fault");

        // Агрегат ушёл в ТОиР сам, по событию узла; last_action не изменился.
        assertEquals("maintenance", harness.state("pump-n1"));
        assertEquals("accept", harness.lastAction("pump-n1"),
                "событийный переход не меняет принятое решение агрегата");

        // Доставка maintenance_started в узел в состоянии fault отклонена и не откатила источник.
        EventEntry rejectedDelivery = harness.eventEntries().stream()
                .filter(entry -> "maintenance_started".equals(entry.eventName()))
                .filter(entry -> "bearing-pu01".equals(entry.recipientObjectId()))
                .filter(entry -> entry.result() != CommandOutcome.ACCEPTED)
                .findFirst().orElseThrow(() -> new AssertionError(
                        "ожидался отказ доставки maintenance_started в узел в состоянии fault"));
        assertEquals(CommandOutcome.REJECTED, rejectedDelivery.result());
        assertEquals("no_event_transition", rejectedDelivery.reasonCode());
        assertEquals("fault", rejectedDelivery.stateBefore());
        assertEquals("fault", rejectedDelivery.stateAfter());
        assertEquals("maintenance", harness.state("motor-ed41"), "второй узел уведомлён");
        assertEquals("maintenance", harness.state("pump-n1"), "источник не откатился");

        // Взятие узла в ремонт, замеры дефекта: перегрев корпуса выше допуска насоса.
        assertAccepted(harness.action("morozov", "bearing-pu01", "take_for_repair"), "maintenance");
        CommandResult overheat = harness.measure("morozov", "pump-n1", "measure_corpus_temp",
                Map.of("corpus_temp", 64));
        assertChange(overheat, "corpus_temp", "42", "64");
        assertAccepted(harness.measure("ilin", "motor-ed41", "measure_insulation",
                Map.of("insulation_resistance", 24.0)), "maintenance");
        assertAccepted(harness.action("ilin", "motor-ed41", "insulation_test"), "serviceable");
        assertAccepted(harness.action("morozov", "bearing-pu01", "replace_bearings"), "maintenance");
        CommandResult repairedVibration = harness.measure("morozov", "bearing-pu01", "measure_vibration",
                Map.of("vibration", 2.1));
        assertChange(repairedVibration, "vibration", "6.4", "2.1");
        assertAccepted(harness.action("morozov", "bearing-pu01", "vibration_test"), "serviceable");

        // Первая приёмка отклонена: 64 °C выше допуска насоса 60 °C.
        assertAccepted(harness.action("morozov", "pump-n1", "submit_for_inspection"), "inspection");
        CommandResult rejectedAccept = harness.action("egorov", "pump-n1", "accept");
        assertRejected(rejectedAccept, "inspection");
        assertEquals("submit_for_inspection", harness.lastAction("pump-n1"),
                "отказ не меняет последнее успешное действие");

        // Возврат на доработку с замечанием и устранение перегрева 64 → 44.
        assertAccepted(harness.action("egorov", "pump-n1", "return_for_rework",
                Map.of(), Map.of("journal_entry", 4, "remark", "Температура корпуса 64 °C выше нормы 60 °C")),
                "maintenance");
        CommandResult cooled = harness.measure("morozov", "pump-n1", "measure_corpus_temp",
                Map.of("corpus_temp", 44));
        assertChange(cooled, "corpus_temp", "64", "44");

        // Повторный цикл испытаний и успешная приёмка.
        testBearing(harness, "bearing-pu01", "2.1");
        testMotor(harness, "motor-ed41", "24.0");
        assertAccepted(harness.action("morozov", "pump-n1", "submit_for_inspection"), "inspection");
        assertAccepted(harness.action("egorov", "pump-n1", "accept"), "operating");

        assertEquals("operating", harness.state("pump-n1"));
        assertEquals("accept", harness.lastAction("pump-n1"));
        long acceptedAccepts = harness.commandEntries().stream()
                .filter(entry -> "pump-n1".equals(entry.objectId()))
                .filter(entry -> "accept".equals(entry.actionId()))
                .filter(entry -> entry.result() == CommandOutcome.ACCEPTED)
                .count();
        assertEquals(2, acceptedAccepts, "на одной единице прошли два цикла приёмки");
        long starts = harness.commandEntries().stream()
                .filter(entry -> "pump-n1".equals(entry.objectId()))
                .filter(entry -> CommandMessage.TYPE_START.equals(entry.commandType()))
                .filter(entry -> entry.result() == CommandOutcome.ACCEPTED)
                .count();
        assertEquals(1, starts, "процесс агрегата запускался один раз");
    }

    // ------------------------------------------------------------------ взаимодействие

    @Test
    @DisplayName("Взаимодействие: событие оборудования узлам и сбой узла обратно владельцу")
    void equipmentAndNodesExchangeEventsBothWays() {
        TorHarness harness = TorHarness.working();
        startPumpWithNodes(harness, "pump-n1", "motor-ed41", "bearing-pu01");

        // Направление «оборудование → узлы»: плановый ТОиР рассылает maintenance_started.
        CommandResult started = harness.action("morozov", "pump-n1", "start_maintenance");
        assertAccepted(started, "maintenance");

        List<EventEntry> delivered = harness.events("maintenance_started");
        assertEquals(2, delivered.size());
        Map<String, String> expectedProcess = Map.of(
                "motor-ed41", "drive_motor_service",
                "bearing-pu01", "bearing_unit_service");
        for (EventEntry event : delivered) {
            assertEquals("pump-n1", event.sourceObjectId());
            assertEquals(harness.lastCommand().commandId(), event.commandId(),
                    "обе доставки принадлежат одной команде");
            assertNull(event.causedByEventId(), "первый уровень цепочки порождён командой");
            assertEquals(CommandOutcome.ACCEPTED, event.result());
            assertEquals(expectedProcess.get(event.recipientObjectId()),
                    harness.instanceProcess(event.recipientObjectId()),
                    "получатель обрабатывается своим процессом: " + event.recipientObjectId());
        }

        // Направление «узел → владелец» проверяется на втором агрегате: его узлы исправны.
        startPumpWithNodes(harness, "compressor-k2", "motor-ed55", "bearing-pu08");
        assertAccepted(harness.measure("morozov", "bearing-pu08", "measure_vibration",
                Map.of("vibration", 6.4)), "serviceable");
        CommandResult faultCommand = harness.action("morozov", "bearing-pu08", "record_fault",
                Map.of(), Map.of("journal_entry", 4, "defect", "Повышенная вибрация ПУ-08 6,4 мм/с"));
        assertAccepted(faultCommand, "fault");

        // Событие узла: владелец автоматически переведён в ТОиР.
        EventEntry fault = harness.events("node_fault").getFirst();
        assertEquals("bearing-pu08", fault.sourceObjectId());
        assertEquals("compressor-k2", fault.recipientObjectId());
        assertEquals("operating", fault.stateBefore());
        assertEquals("maintenance", fault.stateAfter());
        assertEquals(CommandOutcome.ACCEPTED, fault.result());
        assertEquals("bearing_unit_service", harness.instanceProcess("bearing-pu08"));

        // Владелец отвечает рассылкой maintenance_started: исправный узел принял,
        // узел в состоянии fault — нет; отказ доставки не откатывает владельца.
        List<EventEntry> afterFault = harness.events("maintenance_started");
        assertEquals(4, afterFault.size(), "2 плановых + 2 ответных на сбой");
        EventEntry toMotor = afterFault.stream()
                .filter(event -> "compressor-k2".equals(event.sourceObjectId()))
                .filter(event -> "motor-ed55".equals(event.recipientObjectId()))
                .findFirst().orElseThrow();
        assertEquals(CommandOutcome.ACCEPTED, toMotor.result(), "исправный узел принял событие");
        assertEquals("serviceable", toMotor.stateBefore());
        assertEquals("maintenance", toMotor.stateAfter());
        assertEquals(fault.eventId(), toMotor.causedByEventId(), "второй шаг цепочки");

        EventEntry toFaultNode = afterFault.stream()
                .filter(event -> "bearing-pu08".equals(event.recipientObjectId()))
                .findFirst().orElseThrow();
        assertEquals(CommandOutcome.REJECTED, toFaultNode.result());
        assertEquals("fault", toFaultNode.stateBefore());
        assertEquals("fault", toFaultNode.stateAfter());
        assertFalse(toFaultNode.reason().isBlank());

        assertEquals("maintenance", harness.state("compressor-k2"), "источник не откатился");
        assertEquals("fault", harness.state("bearing-pu08"));
        assertEquals("maintenance", harness.state("motor-ed55"));
        // Обратной автоматики «узел → узел» нет: связь owner ведёт только к агрегату.
        assertEquals("maintenance", harness.state("pump-n1"));
        assertEquals("maintenance", harness.state("bearing-pu01"));
    }

    // ------------------------------------------------------------------ весь журнал

    @Test
    @DisplayName("Весь журнал: demo.yaml воспроизводит строки 1–5 и даёт полный JSONL-след")
    void completeJournalScenarioIsReproducible() {
        TorHarness harness = TorHarness.working();
        List<CommandMessage> commands = TorHarness.demoCommands(TorHarness.CONFIG_DIR);
        assertEquals(68, commands.size(), "сценарий содержит все команды строк 1–5");

        for (CommandMessage command : commands) {
            CommandResult result = harness.send(command);
            assertNotNull(result, "каждая команда возвращает результат");
            assertNotNull(harness.lastEntry(), "каждая команда пишет запись журнала");
        }

        // Состояния на конец периода: всё оборудование снова в эксплуатации.
        assertEquals("operating", harness.state("pump-n1"));
        assertEquals("operating", harness.state("compressor-k2"));
        assertEquals("operating", harness.state("pump-n3"));
        for (String node : List.of("motor-ed41", "bearing-pu01", "motor-ed55", "bearing-pu08",
                "motor-ed62", "bearing-pu14")) {
            assertEquals("serviceable", harness.state(node), "узел " + node + " исправен");
        }

        // Одна запись команды на команду; отказы — только по условию и без изменения состояния.
        assertEquals(commands.size(), harness.commandEntries().size());
        List<CommandEntry> rejected = harness.commandEntries().stream()
                .filter(entry -> entry.result() != CommandOutcome.ACCEPTED)
                .toList();
        assertEquals(3, rejected.size(), "S2: испытание ЭД, приёмка К-2 и приёмка Н-1");
        for (CommandEntry entry : rejected) {
            assertEquals("condition_failed", entry.reasonCode());
            assertFalse(entry.reason().isBlank());
            assertEquals(entry.stateBefore(), entry.stateAfter());
            assertTrue(entry.changes().isEmpty());
        }

        assertEquals(15, harness.eventEntries().size(), "10 maintenance_started + 4 rework + 1 node_fault");
        assertEquals(10, harness.events("maintenance_started").size());
        assertEquals(4, harness.events("rework_requested").size());
        assertEquals(1, harness.events("node_fault").size());

        // Повторные строки 4 и 5 идут без повторного start тех же агрегатов.
        long equipmentStarts = harness.commandEntries().stream()
                .filter(entry -> CommandMessage.TYPE_START.equals(entry.commandType()))
                .filter(entry -> entry.objectClass() != null && !entry.objectClass().contains("_"))
                .count();
        assertEquals(3, equipmentStarts, "три агрегата — три start");
        assertNotEquals("pump-n1", harness.commandEntries().getLast().objectId(),
                "сценарий завершается приёмкой компрессора");
    }
}
