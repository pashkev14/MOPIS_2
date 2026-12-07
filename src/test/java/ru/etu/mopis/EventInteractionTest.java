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

import ru.etu.mopis.audit.EntryType;
import ru.etu.mopis.audit.EventEntry;
import ru.etu.mopis.command.CommandResult;
import ru.etu.mopis.error.CommandOutcome;
import ru.etu.mopis.event.EventDelivery;
import ru.etu.mopis.support.TestHarness;

/**
 * Обязательные сценарии §4.2–§4.4 {@code docs/task_3-1-2.md}: порождение события успешным
 * переходом и автоматический переход получателя; отсутствие событий при отказе источника;
 * отказ доставки без отката источника.
 *
 * <p>Проверка {@code source} выполняется по связи <b>у получателя</b>, поэтому отправитель,
 * отсутствующий в этой связи, не может изменить чужой процесс.</p>
 */
@DisplayName("События: порождение, автоматический переход и отказ доставки")
class EventInteractionTest {

    @TempDir
    Path tempDir;

    /** Готовит order-1 в ready и company-1 в verified — исходное состояние для события. */
    private static TestHarness orderReadyAndCompanyVerified() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-1");
        harness.start("volkova", "company-1");
        harness.action("volkova", "company-1", "approve");           // verified
        harness.action("morozov", "order-1", "submit");              // ready
        assertEquals("ready", harness.state("order-1"));
        assertEquals("verified", harness.state("company-1"));
        return harness;
    }

    // ------------------------------------------------------------------ §4.2 порождение события

    @Test
    @DisplayName("revise порождает customer_changed и автоматически возвращает заказ в preparing")
    void successfulTransitionEmitsEventAndRecipientMoves() {
        TestHarness harness = orderReadyAndCompanyVerified();
        int entriesBefore = harness.log().size();

        CommandResult revise = harness.action("volkova", "company-1", "revise");

        // Источник: переход зафиксирован, решение пользователя обновилось.
        assertAccepted(revise, "checking");
        assertEquals("verified", revise.stateBefore());
        assertEquals("checking", harness.state("company-1"));
        assertEquals("revise", harness.lastAction("company-1"));

        // Создано ровно одно сообщение — на единственного получателя из связи orders.
        assertEquals(1, revise.emittedEventIds().size(), "одно сообщение на получателя");
        assertEquals(1, revise.deliveries().size(), "одна попытка доставки");
        EventDelivery delivery = revise.deliveries().getFirst();
        assertEquals("customer_changed", delivery.eventName());
        assertEquals("company-1", delivery.sourceObjectId());
        assertEquals("order-1", delivery.recipientObjectId());
        assertEquals(CommandOutcome.ACCEPTED, delivery.outcome());
        assertNull(delivery.reason());
        assertEquals(delivery.eventId(), revise.emittedEventIds().getFirst(),
                "result и deliveries согласованы по идентификатору сообщения");

        // Получатель: автоматический переход ready → preparing без команды пользователя.
        assertEquals("preparing", harness.state("order-1"));
        assertEquals("submit", harness.lastAction("order-1"),
                "обработка события не меняет принятое решение получателя");

        // Журнал: запись команды + запись события, одинаковый command_id.
        assertEquals(entriesBefore + 2, harness.log().size());
        List<EventEntry> events = harness.eventEntries();
        assertEquals(1, events.size());
        EventEntry event = events.getFirst();
        assertEquals(EntryType.EVENT, event.entryType());
        assertEquals("customer_changed", event.eventName());
        assertEquals("company-1", event.sourceObjectId());
        assertEquals("order-1", event.recipientObjectId());
        assertEquals("ready", event.stateBefore(), "состояние получателя до доставки");
        assertEquals("preparing", event.stateAfter(), "состояние получателя после доставки");
        assertEquals(CommandOutcome.ACCEPTED, event.result());
        assertNull(event.reason());
        assertNull(event.causedByEventId(), "сообщение порождено командой, а не событием");
    }

    @Test
    @DisplayName("source проверяется по связи получателя: отправитель вне связи не меняет заказ")
    void sourceLinkIsCheckedAtRecipient() {
        // company-2 отправляет customer_changed по связи orders = [order-2], а не order-1.
        TestHarness harness = orderReadyAndCompanyVerified();
        harness.start("volkova", "company-2");
        harness.start("morozov", "order-2");
        harness.action("volkova", "company-2", "approve");
        harness.action("morozov", "order-2", "submit");
        assertEquals("ready", harness.state("order-2"));

        CommandResult revise = harness.action("volkova", "company-2", "revise");
        assertAccepted(revise, "checking");

        // Сообщение ушло только order-2 (связь направленная, обратной связи нет).
        assertEquals(1, revise.deliveries().size());
        assertEquals("order-2", revise.deliveries().getFirst().recipientObjectId());
        assertEquals("preparing", harness.state("order-2"), "свой получатель обработан");
        assertEquals("ready", harness.state("order-1"),
                "заказ другого заказчика не изменился: связь направленная");
    }

    @Test
    @DisplayName("Цепочка: order_cancelled → обработчик заказчика → customer_changed (FIFO)")
    void eventChainIsProcessedFifo() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-3");
        harness.start("volkova", "company-3");
        harness.action("volkova", "company-3", "approve");           // verified
        assertEquals("verified", harness.state("company-3"));

        CommandResult cancel = harness.action("morozov", "order-3", "cancel");
        assertAccepted(cancel, "cancelled");

        // 1) order_cancelled принят заказчиком; 2) порождённый customer_changed отвергнут:
        // заказ уже в конечном состоянии cancelled.
        assertEquals(2, cancel.deliveries().size(), "два сообщения обработаны по порядку");
        EventDelivery first = cancel.deliveries().get(0);
        EventDelivery second = cancel.deliveries().get(1);
        assertEquals("order_cancelled", first.eventName());
        assertEquals("company-3", first.recipientObjectId());
        assertEquals(CommandOutcome.ACCEPTED, first.outcome());
        assertEquals("customer_changed", second.eventName());
        assertEquals("order-3", second.recipientObjectId());
        assertEquals(CommandOutcome.REJECTED, second.outcome());
        assertEquals(first.eventId(), second.causedByEventId(),
                "второе сообщение порождено доставкой первого");
        assertEquals("cancelled", cancel.stateAfter(), "источник не откатывается");

        // last_action заказчика обновлён командой cancel; событие решение не меняет.
        assertEquals("cancel", harness.lastAction("order-3"));
        assertEquals("cancelled", harness.state("order-3"));
        assertEquals("checking", harness.state("company-3"),
                "получатель выполнил свой событийный переход");
        assertEquals("approve", harness.lastAction("company-3"),
                "обработка события не меняет решение заказчика");
    }

    // ------------------------------------------------------------------ §4.3 нет событий при отказе

    @Test
    @DisplayName("Отказ по роли не порождает событий")
    void rejectedByRoleEmitsNothing() {
        TestHarness harness = orderReadyAndCompanyVerified();       // company-1 verified
        int before = harness.log().size();

        // Роль developer не может выполнять revise в состоянии verified.
        CommandResult rejected = harness.action("ivanov", "company-1", "revise");
        assertRejected(rejected, "verified");
        assertTrue(rejected.emittedEventIds().isEmpty(), "сообщений нет");
        assertTrue(rejected.deliveries().isEmpty(), "доставок нет");
        assertTrue(harness.eventEntries().isEmpty(), "записей событий нет");
        assertEquals(before + 1, harness.log().size(), "только запись команды");
        assertEquals("verified", harness.state("company-1"));
        assertEquals("ready", harness.state("order-1"), "получатель не тронут");
        assertTrue(rejected.reason().contains("inspector"),
                "причина указывает роль: " + rejected.reason());
    }

    @Test
    @DisplayName("Отказ по условию не порождает событий")
    void rejectedByConditionEmitsNothing() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-heavy");                     // amount вне диапазона
        int before = harness.log().size();

        CommandResult rejected = harness.action("morozov", "order-heavy", "submit");
        assertRejected(rejected, "preparing");
        assertTrue(rejected.emittedEventIds().isEmpty());
        assertTrue(harness.eventEntries().isEmpty(), "нет записей событий");
        assertEquals(before + 1, harness.log().size());
        assertTrue(rejected.reason().contains("условие"));
    }

    @Test
    @DisplayName("Пустая/отсутствующая связь emit.to отклоняет исходный переход без событий")
    void emptyEmitLinkRejectsSourceTransition() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-unlinked");                  // связи customer нет
        int before = harness.log().size();

        CommandResult rejected = harness.action("morozov", "order-unlinked", "cancel");
        assertRejected(rejected, "preparing");
        assertTrue(rejected.reason().contains("customer"),
                "причина называет связь emit: " + rejected.reason());
        assertTrue(rejected.emittedEventIds().isEmpty(), "сообщения не созданы");
        assertTrue(rejected.deliveries().isEmpty());
        assertTrue(harness.eventEntries().isEmpty(), "нет записей событий");
        assertEquals(before + 1, harness.log().size());
        assertEquals("preparing", harness.state("order-unlinked"),
                "переход с emit отклонён целиком");
        assertNull(harness.lastAction("order-unlinked"),
                "отказ не меняет принятое решение");
    }

    @Test
    @DisplayName("Пустая связь emit.to (явный пустой список) — тоже отказ без событий")
    void explicitlyEmptyEmitLinkRejects() throws IOException {
        Path config = TestHarness.copyInteractionConfig(tempDir.resolve("config"));
        TestHarness.append(config.resolve("objects.yaml"), String.join("\n",
                "  - id: order-empty-emit",
                "    class: order",
                "    values:",
                "      designation: ЗК-111",
                "      amount: 500",
                "    links:",
                "      customer: []",
                ""));
        TestHarness harness = TestHarness.from(config);
        harness.start("morozov", "order-empty-emit");

        assertRejected(harness.action("morozov", "order-empty-emit", "cancel"), "preparing");
        assertTrue(harness.eventEntries().isEmpty());
        assertEquals("preparing", harness.state("order-empty-emit"));
    }

    // ------------------------------------------------------------------ §4.4 отказ доставки

    @Test
    @DisplayName("Незапущенный получатель: источник зафиксирован, получатель не изменён, причина в логе")
    void deliveryToUnstartedRecipientIsRejected() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-orphan");                    // customer = [company-9]
        int before = harness.log().size();

        CommandResult cancel = harness.action("morozov", "order-orphan", "cancel");

        // Источник не откатывается.
        assertAccepted(cancel, "cancelled");
        assertEquals("cancelled", harness.state("order-orphan"));
        assertEquals("cancel", harness.lastAction("order-orphan"));

        assertEquals(1, cancel.emittedEventIds().size(), "сообщение создано");
        EventDelivery delivery = cancel.deliveries().getFirst();
        assertEquals(CommandOutcome.REJECTED, delivery.outcome());
        assertEquals("company-9", delivery.recipientObjectId());
        assertNull(delivery.stateBefore(), "процесса получателя не было");
        assertNull(delivery.stateAfter());
        assertTrue(delivery.reason().contains("не запущен"),
                "причина отказа: " + delivery.reason());

        // Получатель не изменился: процесса по-прежнему нет.
        assertNull(harness.state("company-9"));

        // Причина записана отдельной записью события.
        assertEquals(before + 2, harness.log().size(), "команда + попытка доставки");
        EventEntry event = harness.eventEntries().getFirst();
        assertEquals(CommandOutcome.REJECTED, event.result());
        assertEquals("company-9", event.recipientObjectId());
        assertEquals("order-orphan", event.sourceObjectId());
        assertTrue(event.reason().contains("не запущен"));
        assertNull(event.stateBefore());
        assertEquals(CommandOutcome.ACCEPTED, harness.commandEntries().getLast().result(),
                "успех источника и отказ получателя — разные записи");
    }

    @Test
    @DisplayName("Получатель в конечном состоянии: доставка отклонена, состояние done сохраняется")
    void deliveryToFinalRecipientIsRejected() {
        TestHarness harness = orderReadyAndCompanyVerified();
        assertEquals("ready", harness.state("order-1"));

        // Завершаем заказ: ready → done.
        assertAccepted(harness.action("morozov", "order-1", "confirm"), "done");
        assertEquals("done", harness.state("order-1"));

        CommandResult revise = harness.action("volkova", "company-1", "revise");
        assertAccepted(revise, "checking");
        EventDelivery delivery = revise.deliveries().getFirst();
        assertEquals(CommandOutcome.REJECTED, delivery.outcome());
        assertTrue(delivery.reason().contains("завершён"),
                "причина: процесс получателя завершён: " + delivery.reason());
        assertEquals("done", delivery.stateBefore());
        assertEquals("done", delivery.stateAfter());

        assertEquals("done", harness.state("order-1"));
        assertEquals("confirm", harness.lastAction("order-1"));
        assertEquals("checking", harness.state("company-1"),
                "источник остаётся в новом состоянии после отказа получателя");
    }

    @Test
    @DisplayName("Получатель без обработчика события в текущем состоянии — отказ с записью в лог")
    void deliveryWithoutHandlerIsRejected() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-2");
        harness.start("volkova", "company-2");                       // checking

        int before = harness.log().size();
        CommandResult cancel = harness.action("morozov", "order-2", "cancel");
        assertAccepted(cancel, "cancelled");
        assertEquals("cancelled", harness.state("order-2"));
        assertEquals("checking", harness.state("company-2"),
                "получатель не изменился: в checking нет обработчика order_cancelled");

        assertEquals(1, cancel.deliveries().size());
        EventDelivery delivery = cancel.deliveries().getFirst();
        assertEquals("order_cancelled", delivery.eventName());
        assertEquals(CommandOutcome.REJECTED, delivery.outcome());
        assertTrue(delivery.reason().contains("нет подходящего обработчика"),
                "причина отказа: " + delivery.reason());
        assertEquals("checking", delivery.stateBefore());
        assertEquals("checking", delivery.stateAfter());

        assertEquals(before + 2, harness.log().size(), "команда + попытка доставки");
        EventEntry event = harness.eventEntries().getFirst();
        assertEquals(CommandOutcome.REJECTED, event.result());
        assertFalse(event.reason().isBlank());
    }

    @Test
    @DisplayName("Отказ доставки не мешает доставке остальным получателям")
    void failedDeliveryDoesNotBlockOtherRecipients() throws IOException {
        Path config = TestHarness.copyInteractionConfig(tempDir.resolve("config"));
        // Второй заказчик того же заказа: company-10 запущен, company-9 — нет.
        TestHarness.append(config.resolve("objects.yaml"), String.join("\n",
                "  - id: order-fanout",
                "    class: order",
                "    values:",
                "      designation: ЗК-112",
                "      amount: 500",
                "    links:",
                "      customer: [company-9, company-10]",
                "  - id: company-10",
                "    class: company",
                "    values:",
                "      name: Заказчик № 10",
                "    links:",
                "      orders: [order-fanout]",
                ""));
        TestHarness harness = TestHarness.from(config);
        harness.start("morozov", "order-fanout");
        harness.start("volkova", "company-10");
        harness.action("volkova", "company-10", "approve");          // verified

        CommandResult cancel = harness.action("morozov", "order-fanout", "cancel");
        assertAccepted(cancel, "cancelled");
        assertEquals(2, cancel.emittedEventIds().size(), "по сообщению каждому получателю");
        assertEquals(3, cancel.deliveries().size(),
                "две доставки order_cancelled + порождённый customer_changed");

        EventDelivery first = cancel.deliveries().get(0);
        EventDelivery second = cancel.deliveries().get(1);
        EventDelivery chained = cancel.deliveries().get(2);
        assertEquals("company-9", first.recipientObjectId());
        assertEquals(CommandOutcome.REJECTED, first.outcome(), "незапущенный получатель");
        assertEquals("company-10", second.recipientObjectId());
        assertEquals(CommandOutcome.ACCEPTED, second.outcome(),
                "отказ первому получателю не блокирует второго");
        assertEquals("checking", harness.state("company-10"),
                "обработчик order_cancelled выполнен");
        assertEquals("customer_changed", chained.eventName());
        assertEquals("order-fanout", chained.recipientObjectId());
        assertEquals(CommandOutcome.REJECTED, chained.outcome(),
                "получатель уже отменён — цепочка завершается отказом");
        assertEquals(second.eventId(), chained.causedByEventId());
        assertEquals("cancelled", harness.state("order-fanout"));
    }

    @Test
    @DisplayName("Отказ/ошибка доставки не меняют исход команды источника")
    void deliveryOutcomeDoesNotChangeCommandOutcome() {
        TestHarness harness = TestHarness.standard();
        harness.start("morozov", "order-orphan");

        CommandResult cancel = harness.action("morozov", "order-orphan", "cancel");
        assertEquals(CommandOutcome.ACCEPTED, cancel.outcome(),
                "outcome команды — это исход перехода источника");
        assertEquals(CommandOutcome.REJECTED, cancel.deliveries().getFirst().outcome());
        assertEquals("cancelled", cancel.stateAfter());
        assertNull(cancel.reason(), "успешная команда не имеет причины отказа");
    }

    @Test
    @DisplayName("Отправитель не входит в связь source получателя — доставка отклонена")
    void senderOutsideRecipientSourceLinkIsRejected() throws IOException {
        Path config = TestHarness.copyInteractionConfig(tempDir.resolve("config"));
        // company-20 отправляет события и заказу order-4 и «чужому» order-1,
        // но у order-1 связь customer указывает только на company-1.
        TestHarness.append(config.resolve("objects.yaml"), String.join("\n",
                "  - id: order-4",
                "    class: order",
                "    values:",
                "      designation: ЗК-113",
                "      amount: 500",
                "    links:",
                "      customer: [company-20]",
                "  - id: company-20",
                "    class: company",
                "    values:",
                "      name: Заказчик № 20",
                "    links:",
                "      orders: [order-4, order-1]",
                ""));
        TestHarness harness = TestHarness.from(config);

        harness.start("morozov", "order-1");
        harness.start("volkova", "company-1");
        harness.action("volkova", "company-1", "approve");
        harness.action("morozov", "order-1", "submit");               // ready

        harness.start("morozov", "order-4");
        harness.start("volkova", "company-20");
        harness.action("volkova", "company-20", "approve");           // verified
        assertAccepted(harness.action("morozov", "order-4", "submit"), "ready");

        CommandResult revise = harness.action("volkova", "company-20", "revise");
        assertAccepted(revise, "checking");
        assertEquals(2, revise.deliveries().size(), "два адресата из связи orders");

        EventDelivery own = revise.deliveries().get(0);
        EventDelivery foreign = revise.deliveries().get(1);
        assertEquals("order-4", own.recipientObjectId());
        assertEquals(CommandOutcome.ACCEPTED, own.outcome(), "свой заказ обработан");
        assertEquals("preparing", harness.state("order-4"));

        assertEquals("order-1", foreign.recipientObjectId());
        assertEquals(CommandOutcome.REJECTED, foreign.outcome(),
                "company-4 не входит в связь customer заказа order-1");
        assertTrue(foreign.reason().contains("не входит"),
                "причина указывает несовпадение source: " + foreign.reason());
        assertEquals("ready", foreign.stateBefore());
        assertEquals("ready", foreign.stateAfter());
        assertEquals("ready", harness.state("order-1"), "чужой заказ не изменён");

        // Запись об отказе доставки есть в журнале и относится к той же команде.
        EventEntry rejectedEvent = harness.eventEntries().stream()
                .filter(entry -> "order-1".equals(entry.recipientObjectId()))
                .findFirst()
                .orElseThrow();
        assertEquals(CommandOutcome.REJECTED, rejectedEvent.result());
        assertFalse(rejectedEvent.reason().isBlank());
    }
}
