package ru.etu.mopis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ru.etu.mopis.support.TestHarness.assertAccepted;
import static ru.etu.mopis.support.TestHarness.assertRejected;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ru.etu.mopis.aggregate.Aggregate;
import ru.etu.mopis.aggregate.AggregateRegistry;
import ru.etu.mopis.command.CommandResult;
import ru.etu.mopis.expr.LinkedProcessPredicate;
import ru.etu.mopis.expr.Not;
import ru.etu.mopis.support.TestHarness;
import ru.etu.mopis.type.Obj;

/**
 * Обязательный сценарий §4.1 {@code docs/task_3-1-2.md}: условия по <b>состоянию</b>
 * и <b>последнему успешному действию</b> связанного процесса.
 *
 * <p>Проверяются: отказ при невыполненном условии и успех после изменения связанного
 * процесса и повторной команды; операторы {@code =} и {@code !=}; агрегаторы {@code all}
 * и {@code any}; пустая и отсутствующая связь; незапущенный связанный процесс;
 * {@code last_action == null} (ложь даже для {@code !=}); отрицание {@code not}.</p>
 *
 * <p>Все данные (связи, состояния, действия, предикаты) приходят из {@code config/};
 * тест не содержит предметных правил в виде Java-кода.</p>
 */
@DisplayName("Проверки состояния и последнего действия связанного процесса")
class LinkedProcessConditionTest {

    @TempDir
    Path tempDir;

    private static Aggregate aggregate(String name) {
        return AggregateRegistry.standard().require(name);
    }

    private static LinkedProcessPredicate linked(String link, String field,
                                                 String operator, String value, String aggregate) {
        return new LinkedProcessPredicate(link, field, operator, value, aggregate(aggregate));
    }

    // ------------------------------------------------------------------ отказ → успех

    @Test
    @DisplayName("Состояние: submit отклонён при checking, принят после approve и повтора команды")
    void stateConditionRejectsThenAcceptsAfterLinkedChange() {
        TestHarness harness = TestHarness.standard();
        assertAccepted(harness.start("morozov", "order-1"), "preparing");
        assertAccepted(harness.start("volkova", "company-1"), "checking");
        assertNull(harness.lastAction("order-1"), "после start действие не задано");
        assertNull(harness.lastAction("company-1"), "после start действие не задано");

        // Заказчик в checking: customer_verified и customer_approved ложны.
        CommandResult rejected = harness.action("morozov", "order-1", "submit");
        assertRejected(rejected, "preparing");
        assertTrue(rejected.reason().contains("условие"),
                "причина отказа — невыполненное условие: " + rejected.reason());
        assertEquals("preparing", harness.state("order-1"), "состояние заказа не изменилось");

        // Меняем связанный процесс и повторяем ту же команду — автоматического повтора нет.
        assertAccepted(harness.action("volkova", "company-1", "approve"), "verified");
        assertEquals("approve", harness.lastAction("company-1"), "принятое решение заказчика");

        CommandResult accepted = harness.action("morozov", "order-1", "submit");
        assertAccepted(accepted, "ready");
        assertEquals("submit", harness.lastAction("order-1"), "решение заказа — submit");
        assertEquals("ready", harness.state("order-1"));

        assertEquals(5, harness.commandEntries().size(), "пять команд — пять записей журнала");
        assertTrue(harness.eventEntries().isEmpty(),
                "переход без emit не порождает записей событий");
    }

    @Test
    @DisplayName("Последнее действие: без approve (last_action = null) submit отклоняется")
    void lastActionConditionRejectsBeforeAnyDecision() throws IOException {
        // Заказчик сразу в verified, но без успешных действий: изолируем last_action.
        // Для этого связь заказа ведёт на фирму, чей процесс можно перевести в verified
        // только действием... поэтому проверяем предикат напрямую на снимке процесса.
        TestHarness harness = TestHarness.standard();
        harness.start("volkova", "company-1");

        Obj order = harness.model().objects().require("order-1");
        assertNull(harness.lastAction("company-1"));

        // Состояние уже проверяемо сразу после start.
        assertTrue(linked("customer", "state", "=", "checking", "all").eval(order, harness.ctx()));
        // Последнее действие не задано — ложь для любого значения и оператора.
        assertFalse(linked("customer", "last_action", "=", "approve", "all").eval(order, harness.ctx()));
        assertFalse(linked("customer", "last_action", "!=", "approve", "all").eval(order, harness.ctx()),
                "last_action == null → ложь даже для '!='");
        assertFalse(linked("customer", "last_action", "!=", "revise", "all").eval(order, harness.ctx()),
                "null не «не равен» конкретному значению — результат тоже ложен");

        harness.action("volkova", "company-1", "approve");
        assertTrue(linked("customer", "last_action", "=", "approve", "all").eval(order, harness.ctx()));
        assertFalse(linked("customer", "last_action", "!=", "approve", "all").eval(order, harness.ctx()),
                "после approve '!=' ложно: значения совпадают");
    }

    @Test
    @DisplayName("Состояние '!=': отмена заказа делает revise заказчика недопустимым")
    void stateNotEqualBlocksRevise() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-2");
        harness.start("volkova", "company-2");
        harness.action("volkova", "company-2", "approve");           // verified
        assertAccepted(harness.action("morozov", "order-2", "submit"), "ready");

        // revise отправляет customer_changed заказу: ready → preparing.
        assertAccepted(harness.action("volkova", "company-2", "revise"), "checking");
        assertEquals("preparing", harness.state("order-2"), "событие вернуло заказ в preparing");

        // cancel из preparing: order_cancelled доставляется заказчику в checking,
        // где обработчика нет — доставка отклонена, решение заказчика сохраняется.
        assertAccepted(harness.action("morozov", "order-2", "cancel"), "cancelled");
        assertEquals("checking", harness.state("company-2"));
        assertEquals("revise", harness.lastAction("company-2"),
                "неудачная доставка не меняет получателя");

        harness.action("volkova", "company-2", "approve");           // снова verified
        assertEquals("approve", harness.lastAction("company-2"));

        // orders_not_cancelled (state != cancelled) ложно → revise отклонён.
        int before = harness.log().size();
        CommandResult rejected = harness.action("volkova", "company-2", "revise");
        assertRejected(rejected, "verified");
        assertTrue(rejected.reason().contains("условие"),
                "причина — невыполненное условие: " + rejected.reason());
        assertEquals("verified", harness.state("company-2"));
        assertEquals("approve", harness.lastAction("company-2"),
                "отказ не меняет принятое решение");
        assertEquals(before + 1, harness.log().size(),
                "отказ по условию не порождает событий — только запись команды");
    }

    // ------------------------------------------------------------------ агрегаторы

    @Test
    @DisplayName("all над двумя связями: второй процесс не запущен → отказ, после запуска — успех")
    void allAggregateRequiresEveryLinkedProcess() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-multi");                     // customer = [company-1, company-2]

        harness.start("volkova", "company-1");
        harness.action("volkova", "company-1", "approve");

        assertRejected(harness.action("morozov", "order-multi", "submit"), "preparing");
        assertEquals("preparing", harness.state("order-multi"),
                "company-2 не запущен → all ложно, состояние не изменилось");

        harness.start("volkova", "company-2");
        assertRejected(harness.action("morozov", "order-multi", "submit"), "preparing");
        harness.action("volkova", "company-2", "approve");

        assertAccepted(harness.action("morozov", "order-multi", "submit"), "ready");
        assertEquals("ready", harness.state("order-multi"));
    }

    @Test
    @DisplayName("any: достаточно одного одобрившего — ускоренный порядок при малой сумме")
    void anyAggregateAcceptsSingleApproval() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-quick");                     // amount = 700, customer = [company-4, company-5]

        assertRejected(harness.action("morozov", "order-quick", "submit"), "preparing");
        assertEquals("preparing", harness.state("order-quick"),
                "ни один связанный процесс не запущен: all и any ложны");

        harness.start("volkova", "company-4");
        harness.action("volkova", "company-4", "approve");
        // company-5 так и не запущен: customer_verified/all ложно, но quick_approved/any истинно.
        assertAccepted(harness.action("morozov", "order-quick", "submit"), "ready");
        assertEquals("ready", harness.state("order-quick"));
    }

    @Test
    @DisplayName("all и any по каждой связи: '=' и '!=' дают согласованный результат")
    void aggregatesAppliedPerLinkedProcess() {
        TestHarness harness = TestHarness.standard();
        Obj order = harness.model().objects().require("order-multi");

        LinkedProcessPredicate verifiedAll = linked("customer", "state", "=", "verified", "all");
        LinkedProcessPredicate verifiedAny = linked("customer", "state", "=", "verified", "any");
        LinkedProcessPredicate notVerifiedAll = linked("customer", "state", "!=", "verified", "all");
        LinkedProcessPredicate notVerifiedAny = linked("customer", "state", "!=", "verified", "any");

        // Ни один связанный процесс не запущен: и '=', и '!=' ложны для обоих агрегаторов.
        assertFalse(verifiedAll.eval(order, harness.ctx()));
        assertFalse(verifiedAny.eval(order, harness.ctx()));
        assertFalse(notVerifiedAll.eval(order, harness.ctx()), "незапущенный процесс ложен и для '!='");
        assertFalse(notVerifiedAny.eval(order, harness.ctx()));

        harness.start("volkova", "company-1");
        harness.action("volkova", "company-1", "approve");           // verified

        assertFalse(verifiedAll.eval(order, harness.ctx()), "company-2 не запущен → all ложно");
        assertTrue(verifiedAny.eval(order, harness.ctx()), "company-1 verified → any истинно");
        assertFalse(notVerifiedAll.eval(order, harness.ctx()));
        assertFalse(notVerifiedAny.eval(order, harness.ctx()),
                "company-2 не запущен → ложь даже для any с '!='");

        harness.start("volkova", "company-2");                       // checking
        assertTrue(verifiedAny.eval(order, harness.ctx()));
        assertTrue(notVerifiedAny.eval(order, harness.ctx()),
                "company-2 в checking → '!=' истинно хотя бы для одного");

        harness.action("volkova", "company-2", "approve");           // verified
        assertTrue(verifiedAll.eval(order, harness.ctx()), "оба процесса verified → all истинно");
        assertFalse(notVerifiedAll.eval(order, harness.ctx()), "оба verified → '!=' ложно");
    }

    // ------------------------------------------------------------------ пустая связь и not

    @Test
    @DisplayName("Отсутствующая и пустая связь: предикат ложен для all и any, not даёт истину")
    void missingOrEmptyLinkIsFalseBeforeNegation() throws IOException {
        Path config = TestHarness.copyInteractionConfig(tempDir.resolve("config"));
        // Объект с явно заданной, но пустой связью customer.
        TestHarness.append(config.resolve("objects.yaml"), String.join("\n",
                "  - id: order-empty-link",
                "    class: order",
                "    values:",
                "      designation: ЗК-110",
                "      amount: 500",
                "    links:",
                "      customer: []",
                ""));
        TestHarness harness = TestHarness.from(config);

        harness.start("morozov", "order-unlinked");
        Obj unlinked = harness.model().objects().require("order-unlinked");
        Obj empty = harness.model().objects().require("order-empty-link");
        assertFalse(unlinked.links().containsKey("customer"), "связь customer не задана");
        assertTrue(empty.links().containsKey("customer"), "связь customer задана явно");
        assertTrue(empty.targets("customer").isEmpty(), "список связи пуст");

        for (Obj order : List.of(unlinked, empty)) {
            for (String aggregate : List.of("all", "any")) {
                assertFalse(linked("customer", "state", "=", "preparing", aggregate)
                        .eval(order, harness.ctx()),
                        "пустая связь → ложь, агрегатор " + aggregate);
                assertFalse(linked("customer", "state", "!=", "preparing", aggregate)
                        .eval(order, harness.ctx()),
                        "пустая связь → ложь и для '!=', агрегатор " + aggregate);
                assertFalse(linked("customer", "last_action", "=", "approve", aggregate)
                        .eval(order, harness.ctx()));
                // Отрицание применяется к итоговому результату.
                assertTrue(new Not(linked("customer", "state", "=", "preparing", aggregate))
                        .eval(order, harness.ctx()),
                        "not от ложного предиката истинен, агрегатор " + aggregate);
            }
        }

        // Через команду: submit заказа без связи отклоняется, состояние не меняется.
        assertRejected(harness.action("morozov", "order-unlinked", "submit"), "preparing");
        assertEquals("preparing", harness.state("order-unlinked"));
    }

    @Test
    @DisplayName("not: заказ готов к confirm, пока заказчик не назначил повторную проверку")
    void notNegatesLinkedPredicate() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-1");
        harness.start("volkova", "company-1");
        harness.action("volkova", "company-1", "approve");
        harness.action("morozov", "order-1", "submit");               // ready, lastAction submit

        Obj order = harness.model().objects().require("order-1");
        LinkedProcessPredicate revised =
                linked("customer", "last_action", "=", "revise", "all");
        assertTrue(new Not(revised).eval(order, harness.ctx()),
                "заказчик ещё не назначал повторную проверку → not истинен");

        // ДНФ перехода confirm содержит not customer_revised — команда принимается.
        assertAccepted(harness.action("morozov", "order-1", "confirm"), "done");
        assertEquals("done", harness.state("order-1"));
        assertEquals("confirm", harness.lastAction("order-1"));

        // После revise заказчика last_action = revise, not ложен, но событие уже вернуло
        // заказ в preparing — состояние ready с «повторной проверкой» недостижимо штатно.
        // Поэтому проверяем сам предикат на снимке процесса-заказчика.
        harness.action("volkova", "company-1", "revise");             // checking, lastAction revise
        assertEquals("revise", harness.lastAction("company-1"));
        assertTrue(revised.eval(order, harness.ctx()), "last_action = revise");
        assertFalse(new Not(revised).eval(order, harness.ctx()),
                "not customer_revised ложно после назначения повторной проверки");
    }

    @Test
    @DisplayName("Незапущенный связанный процесс: предикат ложен, команда отклонена")
    void unstartedLinkedProcessIsFalse() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-orphan");                    // customer = [company-9]

        Obj order = harness.model().objects().require("order-orphan");
        assertFalse(linked("customer", "state", "=", "checking", "all")
                        .eval(order, harness.ctx()),
                "процесс company-9 не запущен");
        assertFalse(linked("customer", "state", "!=", "checking", "all")
                        .eval(order, harness.ctx()),
                "для незапущенного процесса ложь и при '!='");
        assertTrue(harness.engine().instanceOf("company-9").isEmpty());

        assertRejected(harness.action("morozov", "order-orphan", "submit"), "preparing");
        assertEquals("preparing", harness.state("order-orphan"));
    }
}
