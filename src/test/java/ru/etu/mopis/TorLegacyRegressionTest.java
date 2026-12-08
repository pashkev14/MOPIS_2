package ru.etu.mopis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ru.etu.mopis.support.TestHarness.assertAccepted;
import static ru.etu.mopis.support.TestHarness.assertRejected;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import ru.etu.mopis.audit.AuditEntry;
import ru.etu.mopis.audit.CommandEntry;
import ru.etu.mopis.command.CommandMessage;
import ru.etu.mopis.command.CommandResult;
import ru.etu.mopis.config.ApplicationModel;
import ru.etu.mopis.config.ConfigurationLoader;
import ru.etu.mopis.error.ConfigurationException;
import ru.etu.mopis.support.TestHarness;
import ru.etu.mopis.support.TorHarness;
import ru.etu.mopis.type.Obj;

/**
 * Группа 3 — регрессия 3-1-1 / 3-1-2.
 *
 * <p>Доработки 3-2 (композиция, замеры, метаданные, роли перехода, шаблон для наследников)
 * не должны менять поведение прежних конфигураций. Legacy-фикстура
 * {@code src/test/resources/legacy_312/} загружается тем же загрузчиком и исполняется тем же
 * движком без правок YAML; обязательные инварианты 3-1-1/3-1-2 проверяются здесь явно,
 * чтобы «ослабление» старого набора было заметно.</p>
 *
 * <p>Дополнительно проверяется, что рабочий {@code config/} варианта 3 и legacy-каталог
 * сосуществуют: каталог конфигурации — единственная точка настройки (D1/D8 спецификации).</p>
 */
@DisplayName("Регрессия 3-1-1/3-1-2 на legacy_312")
class TorLegacyRegressionTest {

    private static final Path LEGACY = TestHarness.CONFIG_DIR;

    // ------------------------------------------------------------------ фикстура на месте

    @Test
    @DisplayName("Legacy-фикстура 3-1-1/3-1-2 присутствует и содержит оба набора")
    void legacyFixtureIsPresent() {
        assertTrue(Files.isDirectory(LEGACY), "каталог legacy_312 существует");
        for (String file : List.of("classes.yaml", "objects.yaml", "users.yaml",
                "process.yaml", "process_order.yaml", "process_company.yaml", "demo.yaml")) {
            assertTrue(Files.isRegularFile(LEGACY.resolve(file)),
                    "в фикстуре есть " + file);
        }

        ApplicationModel model = new ConfigurationLoader().load(LEGACY);
        Set<String> classes = model.classes().ids();
        assertTrue(classes.containsAll(Set.of("item", "component", "order", "company")),
                "3-1-1 (item/component) и 3-1-2 (order/company) в одной фикстуре: " + classes);
        assertTrue(model.templates().forClass("component").isPresent(), "шаблон 3-1-1 загружен");
        assertTrue(model.templates().forClass("order").isPresent(), "шаблон 3-1-2 загружен");
        assertTrue(model.templates().forClass("company").isPresent());
        assertEquals(3, model.templates().all().size());
    }

    @Test
    @DisplayName("Legacy-конфигурация не содержит блоков 3-2: композиция не включилась")
    void legacyConfigurationHasNoComposition() throws IOException {
        String objects = TestHarness.read(LEGACY.resolve("objects.yaml"));
        assertFalse(objects.contains("composition:"),
                "фикстура 3-1-1/3-1-2 не переписана под строгую композицию");
        assertTrue(objects.contains("links:"), "связи 3-1-2 сохранены как были");

        ApplicationModel model = new ConfigurationLoader().load(LEGACY);
        for (String classId : model.classes().ids()) {
            assertTrue(model.classes().composition(classId).isEmpty(),
                    "у legacy-класса " + classId + " нет групп композиции");
        }
        // Проверки композиции не срабатывают без объявленной группы.
        Obj order = model.objects().require("order-1");
        assertEquals(List.of("company-1"), order.targets("customer"));
        assertTrue(order.targets("owner").isEmpty(), "обратная ссылка композиции не появилась");
    }

    @Test
    @DisplayName("Legacy-шаблоны имеют applies_to: exact (поведение 3-1-2 по умолчанию)")
    void legacyTemplatesAreExact() {
        ApplicationModel model = new ConfigurationLoader().load(LEGACY);
        assertTrue(model.templates().forClass("item").isEmpty(),
                "шаблон component не распространяется на базовый item");
        assertTrue(model.templates().resolve("item").isEmpty());
        assertEquals("component", model.templates().forClass("component").orElseThrow().classId());
    }

    // ------------------------------------------------------------------ инварианты 3-1-1

    @Test
    @DisplayName("3-1-1: наследование, переопределение параметра, default и явный null")
    void legacyInheritanceInvariantsHold() {
        TestHarness harness = TestHarness.standard();

        assertEquals(0, new java.math.BigDecimal("250").compareTo(
                        harness.model().classes().param("component", "mass").orElseThrow()
                                .max().orElseThrow()),
                "переопределённый диапазон подкласса");
        assertEquals(0, new java.math.BigDecimal("1000").compareTo(
                        harness.model().classes().param("item", "mass").orElseThrow()
                                .max().orElseThrow()),
                "диапазон базового класса не изменился");

        Obj undefined = harness.model().objects().require("cmp-undefined");
        assertEquals("no", undefined.value("supplier_approved"), "default подставлен");
        assertNull(undefined.value("designation"), "без default значение не задано");

        Obj explicitNull = harness.model().objects().require("cmp-explicit-null");
        assertNull(explicitNull.value("suppliers_count"), "явный null сохранён");
    }

    @Test
    @DisplayName("3-1-1: отказ не меняет состояние, каждая команда попадает в журнал")
    void legacyRejectionInvariantsHold() {
        TestHarness harness = TestHarness.standard();
        harness.start("ivanov", "cmp-1");
        harness.action("ivanov", "cmp-1", "declare");

        int before = harness.log().size();
        assertRejected(harness.action("petrov", "cmp-1", "submit"), "editing");
        assertEquals(before + 1, harness.log().size(), "ровно одна запись на отказ");
        AuditEntry entry = harness.lastEntry();
        assertEquals(entry.stateBefore(), entry.stateAfter());
        assertFalse(entry.reason().isBlank());
        assertEquals("editing", harness.state("cmp-1"));
    }

    @Test
    @DisplayName("3-1-1: повторный start отклоняется, процесс не перезапускается")
    void legacyRepeatedStartIsRejected() {
        TestHarness harness = TestHarness.standard();
        harness.start("ivanov", "cmp-1");
        assertRejected(harness.start("ivanov", "cmp-1"), "declared");
        assertEquals("declared", harness.state("cmp-1"));
    }

    @Test
    @DisplayName("3-1-2: событие порождается переходом, доставка меняет только состояние")
    void legacyEventInvariantsHold() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-1");
        harness.start("volkova", "company-1");
        harness.action("volkova", "company-1", "approve");
        harness.action("morozov", "order-1", "submit");

        CommandResult revise = harness.action("volkova", "company-1", "revise");
        assertAccepted(revise, "checking");
        assertEquals(1, revise.deliveries().size());
        assertEquals("preparing", harness.state("order-1"));
        assertEquals("submit", harness.lastAction("order-1"),
                "обработка события не меняет принятое решение получателя");
        assertEquals("revise", harness.lastAction("company-1"));
    }

    @Test
    @DisplayName("3-1-2: отказ доставки не откатывает источник и пишется отдельной записью")
    void legacyDeliveryFailureIsIsolated() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-orphan");

        CommandResult cancel = harness.action("morozov", "order-orphan", "cancel");
        assertAccepted(cancel, "cancelled");
        assertEquals(1, cancel.deliveries().size());
        assertEquals("rejected", cancel.deliveries().getFirst().outcome().wireName());
        assertEquals("cancelled", harness.state("order-orphan"));
        assertEquals(1, harness.eventEntries().size(), "отказ записан отдельной записью");
    }

    @Test
    @DisplayName("3-1-2: неоднозначный переход — ошибка, состояние не меняется")
    void legacyAmbiguityInvariantHolds() {
        // Проверка выполняется на рабочей копии legacy-фикстуры, без правки самой фикстуры
        // (полный сценарий T9 — в AmbiguousTransitionTest на той же фикстуре).
        TestHarness harness = TestHarness.standard();
        harness.start("ivanov", "cmp-1");
        assertAccepted(harness.action("ivanov", "cmp-1", "declare"), "editing");
        assertRejected(harness.action("ivanov", "cmp-1", "allow"), "editing");
        assertEquals("editing", harness.state("cmp-1"));
    }

    @Test
    @DisplayName("3-1-2: демонстрационный сценарий legacy проходит целиком")
    void legacyDemoScenarioStillPasses() {
        TestHarness harness = TestHarness.standard();
        List<CommandMessage> commands = TestHarness.demoCommands();
        assertTrue(commands.size() >= 30, "сценарий 3-1-2 не сокращён: " + commands.size());

        for (CommandMessage command : commands) {
            assertNotNull(harness.send(command));
        }
        assertEquals(commands.size(), harness.commandEntries().size());
        assertEquals("allowed", harness.state("cmp-1"));
        assertEquals("permission", harness.state("cmp-custom"));
        assertEquals("suppliers", harness.state("cmp-explicit-null"));
        assertEquals("declared", harness.state("cmp-undefined"));
        assertEquals("editing", harness.state("cmp-heavy"));
    }

    @Test
    @DisplayName("3-1-1/3-1-2: поля записи журнала сохранены по именам и порядку")
    void legacyLogFieldsAreUnchanged() {
        TestHarness harness = TestHarness.standard();
        harness.start("ivanov", "cmp-1");
        AuditEntry start = harness.lastEntry();

        assertEquals(CommandMessage.TYPE_START, start.commandType());
        assertEquals("ivanov", start.userId());
        assertEquals("cmp-1", start.objectId());
        assertNull(start.stateBefore());
        assertEquals("declared", start.stateAfter());
        assertEquals("accepted", start.result().wireName());
        assertNull(start.reason());
        // Расширения 3-2 аддитивны: у legacy-команды они заполняются, но старые поля не ломаются.
        assertNotNull(((CommandEntry) start).commandId());
        assertTrue(((CommandEntry) start).emittedEventIds().isEmpty());

        // Legacy-команда не имеет замеров и метаданных.
        assertTrue(start.changes().isEmpty());
        assertNull(start.metadata());
    }

    @Test
    @DisplayName("3-1-1: коды причин legacy-отказов не подменены расширениями 3-2")
    void legacyReasonCodesAreStable() {
        TestHarness harness = TestHarness.standard();
        harness.start("ivanov", "cmp-1");
        harness.action("ivanov", "cmp-1", "declare");

        // Отказ по роли в 3-1-1/3-1-2 не имел reason_code; расширение 3-2 его добавляет.
        harness.action("petrov", "cmp-1", "submit");
        assertEquals("role_required", ((CommandEntry) harness.lastEntry()).reasonCode());

        // Действие над незапущенным процессом.
        harness.action("ivanov", "cmp-2", "declare");
        assertEquals("process_not_started", ((CommandEntry) harness.lastEntry()).reasonCode());
    }

    // ------------------------------------------------------------------ сосуществование

    @Test
    @DisplayName("Каталог конфигурации — единственная точка настройки: оба набора грузятся одним кодом")
    void bothConfigurationsLoadWithSameLoader() {
        ApplicationModel legacy = new ConfigurationLoader().load(LEGACY);
        ApplicationModel tor = new ConfigurationLoader().load(TorHarness.CONFIG_DIR);

        assertEquals(Set.of("item", "component", "order", "company"), legacy.classes().ids());
        assertEquals(Set.of("equipment", "pump", "compressor", "drive_motor", "bearing_unit"),
                tor.classes().ids());

        // Legacy не знает композиции, вариант 3 — знает: механизм включается данными.
        assertTrue(legacy.classes().composition("component").isEmpty());
        assertFalse(tor.classes().composition("equipment").isEmpty());
    }

    @Test
    @DisplayName("Рабочий config/ варианта 3 не содержит legacy-классов и наоборот")
    void configurationsDoNotLeakIntoEachOther() {
        ApplicationModel legacy = new ConfigurationLoader().load(LEGACY);
        ApplicationModel tor = new ConfigurationLoader().load(TorHarness.CONFIG_DIR);

        Set<String> legacyObjects = legacy.objects().all().stream()
                .map(Obj::id).collect(Collectors.toSet());
        Set<String> torObjects = tor.objects().all().stream()
                .map(Obj::id).collect(Collectors.toSet());
        assertTrue(java.util.Collections.disjoint(legacyObjects, torObjects),
                "наборы объектов не пересекаются");

        ConfigurationException legacyError = null;
        try {
            new ConfigurationLoader().load(LEGACY.resolve("no-such-dir"));
        } catch (ConfigurationException e) {
            legacyError = e;
        }
        assertNotNull(legacyError, "несуществующий каталог — понятная ошибка конфигурации");
    }
}
