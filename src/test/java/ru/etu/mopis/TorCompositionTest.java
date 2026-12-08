package ru.etu.mopis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ru.etu.mopis.support.TorHarness.assertAccepted;
import static ru.etu.mopis.support.TorHarness.assertRejected;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ru.etu.mopis.command.CommandResult;
import ru.etu.mopis.config.ConfigurationLoader;
import ru.etu.mopis.error.CommandOutcome;
import ru.etu.mopis.error.ConfigurationException;
import ru.etu.mopis.support.TorHarness;
import ru.etu.mopis.type.Obj;
import ru.etu.mopis.type.Param;

/**
 * Группа 2 — механизм M1 «строгая композиция узлов».
 *
 * <p>Позитив: композиция объявлена в классе и наследуется подвидами, узел видит владельца,
 * агрегат видит узлы, группа и части адресуемы как связи, комплектность проверяется
 * предикатом перехода, а не загрузкой.</p>
 *
 * <p>Негатив: узел у двух владельцев, цикл композиции, неверный класс части, неизвестная
 * часть, отсутствующая обязательная часть, конфликт с {@code links}, композиция у класса
 * без объявленной группы.</p>
 *
 * <p>Негативные конфигурации собираются в копии рабочего {@code config/} внутри
 * {@link TempDir}; рабочие файлы не изменяются (это проверяется отдельным тестом).</p>
 */
@DisplayName("M1: строгая композиция узлов — позитив и негатив")
class TorCompositionTest {

    @TempDir
    Path tempDir;

    private Path config(String name) throws IOException {
        return TorHarness.copyWorkingConfig(tempDir.resolve(name));
    }

    private static ConfigurationException loadFailure(Path config) {
        return assertThrows(ConfigurationException.class,
                () -> new ConfigurationLoader().load(config),
                "ошибка конфигурации должна обнаруживаться при загрузке");
    }

    private static String expectedParam(Path config, String classId, String paramId) {
        return new ConfigurationLoader().load(config).classes().param(classId, paramId).orElseThrow().toString();
    }

    // ------------------------------------------------------------------ позитив

    @Test
    @DisplayName("Группа nodes наследуется подвидами: агрегат видит узлы, узел — владельца")
    void compositionIsInheritedAndBidirectional() {
        TorHarness harness = TorHarness.working();

        // Объявление группы — на базовом классе; подклассы его наследуют.
        assertTrue(harness.model().classes().composition("equipment").containsKey("nodes"));
        assertTrue(harness.model().classes().composition("pump").containsKey("nodes"),
                "насос наследует группу композиции");
        assertTrue(harness.model().classes().composition("compressor").containsKey("nodes"),
                "компрессор наследует ту же группу");
        assertEquals(2, harness.model().classes().composition("pump").get("nodes").parts().size(),
                "две типизированные части: motor и bearing");

        Obj pump = harness.object("pump-n1");
        assertEquals(List.of("motor-ed41", "bearing-pu01"), pump.targets("nodes"),
                "группа адресует оба узла в порядке объявления частей");
        assertEquals(List.of("motor-ed41"), pump.targets("motor"), "часть адресует свой узел");
        assertEquals(List.of("bearing-pu01"), pump.targets("bearing"));

        // Обратная ссылка owner построена ядром, в objects.yaml не задана.
        Obj motor = harness.object("motor-ed41");
        assertEquals(List.of("pump-n1"), motor.targets("owner"),
                "узел видит владельца через обратную ссылку");
        assertTrue(motor.links().containsKey("owner"),
                "owner есть в карте связей объекта, а не только в targets()");
        assertEquals(List.of("pump-n1"), harness.object("bearing-pu01").targets("owner"));
        assertEquals(List.of("compressor-k2"), harness.object("motor-ed55").targets("owner"));

        // У узла нет собственной группы: состав задаётся владельцем и статичен.
        assertTrue(harness.model().classes().composition("drive_motor").isEmpty(),
                "у класса узла групп композиции нет");
        assertTrue(motor.targets("nodes").isEmpty());
    }

    @Test
    @DisplayName("Комплектность проверяется предикатом: неполный состав загружается, но приёмку не проходит")
    void incompleteCompositionLoadsButFailsAcceptance() throws IOException {
        Path config = config("incomplete");
        TorHarness.patch(config.resolve("objects.yaml"),
                "        motor: [motor-ed62]\n        bearing: [bearing-pu14]",
                "        motor: [motor-ed62]\n        bearing: []");

        TorHarness harness = TorHarness.from(config);
        assertEquals(List.of("motor-ed62"), harness.object("pump-n3").targets("nodes"),
                "неполный комплект загружен: required: false");
        assertEquals(0, harness.object("pump-n3").targets("bearing").size());

        harness.start("morozov", "pump-n3");
        harness.start("ilin", "motor-ed62");
        harness.start("morozov", "bearing-pu14");

        // Плановый цикл: событие адресуется группе nodes, поэтому исключённый из состава
        // узел его не получает и остаётся в исправном состоянии.
        assertAccepted(harness.action("morozov", "pump-n3", "start_maintenance"), "maintenance");
        assertEquals("serviceable", harness.state("bearing-pu14"),
                "узел вне состава не получает maintenance_started");
        assertEquals("maintenance", harness.state("motor-ed62"));
        assertAccepted(harness.measure("morozov", "bearing-pu14", "measure_vibration",
                java.util.Map.of("vibration", 1.9)), "serviceable");
        assertAccepted(harness.measure("ilin", "motor-ed62", "measure_insulation",
                java.util.Map.of("insulation_resistance", 35.0)), "maintenance");
        assertAccepted(harness.action("ilin", "motor-ed62", "insulation_test"), "serviceable");
        assertAccepted(harness.measure("morozov", "pump-n3", "measure_corpus_temp",
                java.util.Map.of("corpus_temp", 38)), "maintenance");
        assertAccepted(harness.action("morozov", "pump-n3", "submit_for_inspection"), "inspection");

        // Приёмка отклонена: nodes_complete ложно (bearing пуст), основание для возврата есть.
        CommandResult rejected = harness.action("egorov", "pump-n3", "accept");
        assertRejected(rejected, "inspection");
        harness.assertRejectedWithCode(rejected, "inspection", "condition_failed");
        assertAccepted(harness.action("egorov", "pump-n3", "return_for_rework"), "maintenance");
    }

    @Test
    @DisplayName("Границы quantity_max проверяются предикатом in_range, а не загрузкой")
    void quantityBoundsAreCheckedByPredicateOnly() throws IOException {
        Path config = config("quantity");
        // Второй экземпляр части motor при quantity_max: 1. Новый узел не принадлежит
        // другому агрегату, поэтому загрузка проходит: границы проверяет условие перехода.
        TorHarness.append(config.resolve("objects.yaml"),
                "\n  - id: motor-ed63\n"
                        + "    class: drive_motor\n"
                        + "    values:\n"
                        + "      model: ЭД-63\n"
                        + "      serial_number: ЭД-63\n"
                        + "      min_insulation_resistance: 5.0\n"
                        + "      insulation_resistance: 30.0\n");
        TorHarness.patch(config.resolve("objects.yaml"),
                "        motor: [motor-ed62]",
                "        motor: [motor-ed62, motor-ed63]");

        TorHarness harness = TorHarness.from(config);
        assertEquals(2, harness.object("pump-n3").targets("motor").size(),
                "загрузка не блокируется границей quantity_max");

        hammerCompleteAcceptance(harness, "motor-ed63");
        CommandResult rejected = harness.action("egorov", "pump-n3", "accept");
        assertRejected(rejected, "inspection");
        harness.assertRejectedWithCode(rejected, "inspection", "condition_failed");
    }

    /** Доводит pump-n3 до inspection с исправными узлами (комплектность не проверяется). */
    private static void hammerCompleteAcceptance(TorHarness harness, String extraMotor) {
        harness.start("morozov", "pump-n3");
        harness.start("ilin", "motor-ed62");
        harness.start("morozov", "bearing-pu14");
        harness.start("ilin", extraMotor);
        assertAccepted(harness.action("morozov", "pump-n3", "start_maintenance"), "maintenance");
        assertAccepted(harness.measure("morozov", "bearing-pu14", "measure_vibration",
                java.util.Map.of("vibration", 1.9)), "maintenance");
        assertAccepted(harness.action("morozov", "bearing-pu14", "vibration_test"), "serviceable");
        for (String motor : List.of("motor-ed62", extraMotor)) {
            assertAccepted(harness.measure("ilin", motor, "measure_insulation",
                    java.util.Map.of("insulation_resistance", 35.0)), "maintenance");
            assertAccepted(harness.action("ilin", motor, "insulation_test"), "serviceable");
        }
        assertAccepted(harness.measure("morozov", "pump-n3", "measure_corpus_temp",
                java.util.Map.of("corpus_temp", 38)), "maintenance");
        assertAccepted(harness.action("morozov", "pump-n3", "submit_for_inspection"), "inspection");
    }

    @Test
    @DisplayName("Группа адресуема и как получатель события: одно emit → доставка каждому узлу")
    void groupIsUsableAsEventTarget() {
        TorHarness harness = TorHarness.working();
        harness.start("morozov", "pump-n3");
        harness.start("ilin", "motor-ed62");
        harness.start("morozov", "bearing-pu14");

        CommandResult result = harness.action("morozov", "pump-n3", "start_maintenance");
        assertAccepted(result, "maintenance");
        assertEquals(2, result.emittedEventIds().size());
        assertEquals(List.of("motor-ed62", "bearing-pu14"),
                result.deliveries().stream().map(delivery -> delivery.recipientObjectId()).toList());
        assertTrue(result.deliveries().stream()
                .allMatch(delivery -> delivery.outcome() == CommandOutcome.ACCEPTED));
    }

    @Test
    @DisplayName("Состав разных агрегатов не пересекается: чужой узел не виден через группу")
    void aggregatesDoNotShareNodes() {
        TorHarness harness = TorHarness.working();
        assertEquals(List.of("motor-ed62", "bearing-pu14"), harness.object("pump-n3").targets("nodes"));
        assertTrue(!harness.object("pump-n3").targets("nodes").contains("motor-ed41"));
        assertTrue(!harness.object("pump-n1").targets("nodes").contains("motor-ed62"));
        assertEquals(List.of("pump-n3"), harness.object("bearing-pu14").targets("owner"));
    }

    // ------------------------------------------------------------------ негатив

    @Test
    @DisplayName("Узел у двух владельцев — composition_duplicate_owner")
    void nodeOwnedByTwoAggregatesIsRejected() throws IOException {
        Path config = config("duplicate-owner");
        TorHarness.patch(config.resolve("objects.yaml"),
                "        bearing: [bearing-pu14]",
                "        bearing: [bearing-pu14, bearing-pu01]");

        ConfigurationException error = loadFailure(config);
        assertTrue(error.getMessage().contains("composition_duplicate_owner"),
                "код ошибки в сообщении: " + error.getMessage());
        assertTrue(error.getMessage().contains("bearing-pu01"),
                "сообщение называет узел: " + error.getMessage());
    }

    @Test
    @DisplayName("Цикл композиции — composition_cycle")
    void compositionCycleIsRejected() throws IOException {
        Path config = config("cycle");
        // Класс pump начинает (косвенно) входить в собственный состав.
        TorHarness.patch(config.resolve("classes.yaml"),
                "  - id: pump\n    title: Насос жидкой фазы СУГ\n    parent: equipment",
                "  - id: pump\n    title: Насос жидкой фазы СУГ\n    parent: equipment\n"
                        + "    composition:\n"
                        + "      - id: extra\n"
                        + "        owner_reference: assembly\n"
                        + "        parts:\n"
                        + "          - id: self\n"
                        + "            class: pump");

        ConfigurationException error = loadFailure(config);
        assertTrue(error.getMessage().contains("composition_cycle"),
                "код ошибки в сообщении: " + error.getMessage());
    }

    @Test
    @DisplayName("Класс части не соответствует объявлению — composition_class_mismatch")
    void wrongPartClassIsRejected() throws IOException {
        Path config = config("class-mismatch");
        TorHarness.patch(config.resolve("objects.yaml"),
                "        motor: [motor-ed41]",
                "        motor: [bearing-pu01]");

        ConfigurationException error = loadFailure(config);
        assertTrue(error.getMessage().contains("composition_class_mismatch"),
                "код ошибки в сообщении: " + error.getMessage());
        assertTrue(error.getMessage().contains("bearing-pu01"));
    }

    @Test
    @DisplayName("Неизвестная группа в объекте — composition_unknown_part")
    void unknownPartIsRejected() throws IOException {
        Path config = config("unknown-part");
        TorHarness.patch(config.resolve("objects.yaml"),
                "        bearing: [bearing-pu01]",
                "        wheels: [bearing-pu01]");

        ConfigurationException error = loadFailure(config);
        assertTrue(error.getMessage().contains("composition_unknown_part"),
                "код ошибки в сообщении: " + error.getMessage());
    }

    @Test
    @DisplayName("Отсутствует обязательная часть — composition_missing_part")
    void missingRequiredPartIsRejected() throws IOException {
        Path config = config("missing-required");
        // Часть становится обязательной, и одновременно её нет у объекта.
        TorHarness.patch(config.resolve("classes.yaml"),
                "            required: false       # загрузка допускает неполный комплект (spec §4.7)",
                "            required: true");
        TorHarness.patch(config.resolve("objects.yaml"),
                "        motor: [motor-ed41]\n",
                "");

        ConfigurationException error = loadFailure(config);
        assertTrue(error.getMessage().contains("composition_missing_part"),
                "код ошибки в сообщении: " + error.getMessage());
        assertTrue(error.getMessage().contains("motor"));
    }

    @Test
    @DisplayName("Связь дублирует имя группы — composition_link_conflict")
    void linkDuplicatingGroupNameIsRejected() throws IOException {
        Path config = config("link-group");
        TorHarness.patch(config.resolve("objects.yaml"),
                "        motor: [motor-ed41]\n        bearing: [bearing-pu01]",
                "        motor: [motor-ed41]\n        bearing: [bearing-pu01]\n"
                        + "    links:\n"
                        + "      nodes: [motor-ed41]");

        ConfigurationException error = loadFailure(config);
        assertTrue(error.getMessage().contains("composition_link_conflict"),
                "links.nodes дублирует имя группы: " + error.getMessage());
    }

    @Test
    @DisplayName("Обратная ссылка owner задана вручную — composition_link_conflict")
    void manualOwnerLinkIsRejected() throws IOException {
        Path config = config("link-owner");
        TorHarness.patch(config.resolve("objects.yaml"),
                "      insulation_resistance: 21.0",
                "      insulation_resistance: 21.0\n"
                        + "    links:\n"
                        + "      owner: [pump-n1]");

        ConfigurationException error = loadFailure(config);
        assertTrue(error.getMessage().contains("composition_link_conflict"),
                "owner строится ядром: " + error.getMessage());
    }

    @Test
    @DisplayName("Композиция у класса без объявленной группы — composition_unknown_part")
    void compositionOnClassWithoutGroupIsRejected() throws IOException {
        Path config = config("no-group");
        TorHarness.patch(config.resolve("objects.yaml"),
                "      insulation_resistance: 21.0",
                "      insulation_resistance: 21.0\n"
                        + "    composition:\n"
                        + "      nodes:\n"
                        + "        motor: [motor-ed41]");

        ConfigurationException error = loadFailure(config);
        assertTrue(error.getMessage().contains("composition_unknown_part"),
                "код ошибки в сообщении: " + error.getMessage());
    }

    @Test
    @DisplayName("Ссылка на несуществующий объект в составе — composition_class_mismatch")
    void referenceToUnknownObjectIsRejected() throws IOException {
        Path config = config("unknown-object");
        TorHarness.patch(config.resolve("objects.yaml"),
                "        motor: [motor-ed41]",
                "        motor: [motor-edXX]");

        ConfigurationException error = loadFailure(config);
        assertTrue(error.getMessage().contains("composition_class_mismatch"),
                "сообщение называет несуществующий объект: " + error.getMessage());
        assertTrue(error.getMessage().contains("motor-edXX"));
    }

    // ------------------------------------------------------------------ изоляция

    @Test
    @DisplayName("Рабочий config/ не меняется: тесты работают только с копиями")
    void workingConfigIsNotModified() throws IOException {
        List<String> files = List.of("classes.yaml", "objects.yaml", "users.yaml",
                "process_equipment.yaml", "process_drive_motor.yaml",
                "process_bearing_unit.yaml", "demo.yaml");
        List<String> before = new java.util.ArrayList<>();
        for (String file : files) {
            before.add(TorHarness.read(TorHarness.CONFIG_DIR.resolve(file)));
        }

        Path config = config("probe");
        TorHarness.patch(config.resolve("objects.yaml"),
                "        bearing: [bearing-pu01]",
                "        bearing: []");
        new ConfigurationLoader().load(config);

        for (int index = 0; index < files.size(); index++) {
            assertEquals(before.get(index),
                    TorHarness.read(TorHarness.CONFIG_DIR.resolve(files.get(index))),
                    "рабочий файл не изменён: " + files.get(index));
        }
    }

    @Test
    @DisplayName("Ошибка конфигурации фатальна: до исполнения команд дело не доходит")
    void rejectedConfigurationDoesNotCreateProcesses() throws IOException {
        Path config = config("fatal");
        TorHarness.patch(config.resolve("objects.yaml"),
                "        bearing: [bearing-pu14]",
                "        bearing: [bearing-pu14, bearing-pu01]");

        assertThrows(ConfigurationException.class, () -> TorHarness.from(config).start("morozov", "pump-n1"),
                "загрузка падает раньше, чем создаётся процесс");
    }

    @Test
    @DisplayName("Наследование параметров-допусков сохраняется вместе с композицией")
    void parametersStillInheritedAlongsideComposition() {
        TorHarness harness = TorHarness.working();
        Param pumpTolerance = harness.model().classes().param("pump", "max_corpus_temp").orElseThrow();
        Param compressorTolerance = harness.model().classes().param("compressor", "max_corpus_temp").orElseThrow();
        assertEquals(0, new java.math.BigDecimal("60").compareTo(pumpTolerance.max().orElseThrow()));
        assertEquals(0, new java.math.BigDecimal("80").compareTo(compressorTolerance.max().orElseThrow()));
        assertTrue(harness.model().classes().param("pump", "corpus_temp").isPresent(),
                "замер унаследован от базового класса");
        assertEquals(expectedParam(TorHarness.CONFIG_DIR, "pump", "max_corpus_temp"),
                "Param[max_corpus_temp:decimal]");
    }
}
