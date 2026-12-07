package ru.etu.mopis.fsm;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import ru.etu.mopis.audit.ParamChange;
import ru.etu.mopis.error.AmbiguousTransitionException;
import ru.etu.mopis.error.CommandOutcome;
import ru.etu.mopis.error.ConfigurationException;
import ru.etu.mopis.error.ReasonCode;
import ru.etu.mopis.error.RejectedException;
import ru.etu.mopis.event.EventDelivery;
import ru.etu.mopis.event.EventMessage;
import ru.etu.mopis.expr.EvalContext;
import ru.etu.mopis.expr.ProcessLookup;
import ru.etu.mopis.expr.ProcessSnapshot;
import ru.etu.mopis.type.ClassRegistry;
import ru.etu.mopis.type.Obj;
import ru.etu.mopis.type.ObjectRepository;
import ru.etu.mopis.type.Param;
import ru.etu.mopis.user.User;
import ru.etu.mopis.user.UserDirectory;

/**
 * Исполнитель процессов: общий механизм, не содержащий ни одного идентификатора
 * класса, состояния, действия, роли, связи, события или предиката конкретного варианта.
 *
 * <p>Порядок диагностики зафиксирован {@code spec.md} §5.3 для воспроизводимости.
 * Состояние процесса и значения технических замеров изменяются <b>только</b> при
 * единственном подходящем переходе и только после всех проверок, поэтому отказ по
 * построению ничего не меняет. События создаются после фиксации перехода источника
 * и доставляются из FIFO-очереди до возврата управления.</p>
 *
 * <p>Механизмы 3-2, реализованные здесь как общие правила:</p>
 * <ul>
 *   <li>шаблон процесса разрешается для фактического класса объекта (наследники);</li>
 *   <li>роли перехода сужают роли состояния;</li>
 *   <li>входы команды проверяются и атомарно применяются к параметрам ({@code before → after});</li>
 *   <li>журнальные метаданные команды проходят в результат без интерпретации.</li>
 * </ul>
 */
public final class ProcessEngine implements ProcessLookup {

    /** Защита от зацикливания: не более стольких попыток доставки на одну команду. */
    public static final int MAX_DELIVERIES_PER_COMMAND = 1000;

    private final ClassRegistry classes;
    private final ObjectRepository objects;
    private final UserDirectory users;
    private final TemplateCatalog templates;
    private final EvalContext evalContext;
    private final Map<String, ProcessInstance> running = new LinkedHashMap<>();
    private final Deque<EventMessage> queue = new ArrayDeque<>();

    public ProcessEngine(ClassRegistry classes,
                         ObjectRepository objects,
                         UserDirectory users,
                         TemplateCatalog templates) {
        this.classes = classes;
        this.objects = objects;
        this.users = users;
        this.templates = templates;
        this.evalContext = new EvalContext(classes, objects, this);
    }

    /**
     * Запуск процесса над существующим объектом.
     * Проверки: пользователь → объект → шаблон класса (с учётом наследников) → роль запуска →
     * отсутствие процесса.
     */
    public ProcessInstance start(User user, String objectId) {
        if (user == null || users.find(user.id()).isEmpty()) {
            throw new RejectedException(ReasonCode.USER_NOT_FOUND,
                    "пользователь не найден: " + (user == null ? "null" : user.id()));
        }
        Obj obj = objects.find(objectId).orElseThrow(
                () -> new RejectedException(ReasonCode.OBJECT_NOT_FOUND, "объект не найден: " + objectId));
        StateMachine machine = templates.resolve(obj.classId()).orElseThrow(
                () -> new RejectedException(ReasonCode.TEMPLATE_NOT_FOUND,
                        "нет шаблона процесса для класса " + obj.classId()));
        if (!machine.canCreate(user)) {
            throw new RejectedException(ReasonCode.ROLE_REQUIRED, "требуется роль " + join(machine.createRoles())
                    + " для запуска процесса " + machine.processId());
        }
        if (running.containsKey(obj.id())) {
            throw new RejectedException(ReasonCode.ALREADY_STARTED, "процесс уже запущен");
        }

        ProcessInstance instance = new ProcessInstance(
                obj.id(), obj.classId(), machine.processId(), machine.initialState().id());
        running.put(obj.id(), instance);
        return instance;
    }

    /**
     * Выполнение действия над запущенным процессом без входов и метаданных (3-1-2).
     */
    public ActResult act(User user, String objectId, String actionId) {
        return act(user, objectId, actionId, Map.of(), Map.of(), newCommandId());
    }

    /** Вариант с внешним идентификатором корреляции команды. */
    public ActResult act(User user, String objectId, String actionId, String commandId) {
        return act(user, objectId, actionId, Map.of(), Map.of(), commandId);
    }

    /**
     * Полный конвейер команды действия: входы и метаданные команды проверяются и
     * применяются вместе с переходом.
     */
    public ActResult act(User user,
                         String objectId,
                         String actionId,
                         Map<String, Object> inputs,
                         Map<String, Object> meta,
                         String commandId) {
        String stateBefore = stateOf(objectId);
        if (user == null || users.find(user.id()).isEmpty()) {
            throw new RejectedException(ReasonCode.USER_NOT_FOUND,
                    "пользователь не найден: " + (user == null ? "null" : user.id()));
        }
        ProcessInstance instance = running.get(objectId);
        if (instance == null) {
            throw new RejectedException(ReasonCode.PROCESS_NOT_STARTED,
                    "процесс не запущен для объекта " + objectId);
        }
        Obj obj = objects.require(objectId);
        StateMachine machine = templates.requireForClass(instance.classId());
        State current = machine.state(instance.stateId());

        if (current.isFinal()) {
            throw new RejectedException(ReasonCode.PROCESS_FINISHED,
                    "процесс завершён: из конечного состояния действия не выполняются");
        }
        if (machine.action(actionId).isEmpty()) {
            throw new RejectedException(ReasonCode.UNKNOWN_ACTION, "неизвестное действие: " + actionId);
        }

        List<Transition> candidates = machine.transitionsFrom(current.id(), actionId);
        if (candidates.isEmpty()) {
            throw new RejectedException(ReasonCode.NO_TRANSITION,
                    "нет перехода по действию " + actionId + " из состояния " + current.id());
        }

        // Действующие роли перехода: собственные роли перехода, иначе роли состояния (M5).
        List<Transition> byRole = new ArrayList<>();
        for (Transition candidate : candidates) {
            if (candidate.allows(user, current)) {
                byRole.add(candidate);
            }
        }
        if (byRole.isEmpty()) {
            throw new RejectedException(ReasonCode.ROLE_REQUIRED,
                    "требуется роль " + join(effectiveRoles(candidates, current))
                    + " в состоянии " + current.id());
        }

        List<Transition> matched = new ArrayList<>();
        for (Transition candidate : byRole) {
            if (candidate.isApplicable(obj, evalContext)) {
                matched.add(candidate);
            }
        }
        if (matched.isEmpty()) {
            throw new RejectedException(ReasonCode.CONDITION_FAILED, "условие перехода не выполнено");
        }

        // Проверка входов и обновлений ДО мутации (M3). Выполняется раньше проверки
        // неоднозначности: порядок диагностики зафиксирован spec §5.3 (входы — 7, неоднозначность — 8).
        Map<Transition, List<ParamChange>> planned = new LinkedHashMap<>();
        for (Transition candidate : matched) {
            planned.put(candidate, validateAndCollect(obj, candidate.updates(), inputs));
        }
        if (matched.size() > 1) {
            throw new AmbiguousTransitionException("неоднозначный переход: из состояния " + current.id()
                    + " по действию " + actionId + " подходит " + matched.size() + " перехода ("
                    + matched.stream().map(t -> t.sourceId() + "->" + t.targetId())
                            .collect(Collectors.joining(", ")) + ")");
        }

        Transition chosen = matched.getFirst();
        List<ParamChange> changes = planned.get(chosen);

        // Проверка emit-связей ДО мутации: провал → отказ без изменения состояния и событий.
        requireEmitLinks(obj, chosen.emissions());

        // Применение: состояние, решение, затем значения (before уже захвачен).
        instance.applyUserAction(chosen.targetId(), actionId);
        for (ParamChange change : changes) {
            obj.setValue(change.parameter(), change.after());
        }

        // Постановка сообщений в конец очереди и последовательная обработка.
        List<String> emitted = enqueue(obj, chosen.emissions(), commandId, null);
        List<EventDelivery> deliveries = drainQueue(commandId);

        return new ActResult(stateBefore, instance.stateId(), instance.lastActionId(),
                emitted, deliveries, changes, meta);
    }

    public Optional<ProcessInstance> instanceOf(String objectId) {
        return Optional.ofNullable(running.get(objectId));
    }

    /** Текущее состояние процесса или {@code null}, если процесса нет. */
    public String stateOf(String objectId) {
        ProcessInstance instance = running.get(objectId);
        return instance == null ? null : instance.stateId();
    }

    /** Снимок процесса для интерпретатора условий (без доступа к мутациям). */
    @Override
    public Optional<ProcessSnapshot> snapshot(String objectId) {
        ProcessInstance instance = objectId == null ? null : running.get(objectId);
        if (instance == null) {
            return Optional.empty();
        }
        return Optional.of(new ProcessSnapshot(
                instance.objectId(), instance.stateId(), instance.lastActionId()));
    }

    /** Сколько сообщений ещё ожидает доставки. */
    public int pendingEvents() {
        return queue.size();
    }

    // ------------------------------------------------------------------ обновления замеров

    /**
     * Проверка входов и обновлений и вычисление списка изменений без мутации объекта.
     *
     * <p>Правила (spec §3.4/§5.3): неизвестный ключ в {@code inputs} — {@code unknown_input};
     * отсутствующий вход — {@code missing_input}; значение не приводится к типу параметра или
     * выходит за физические {@code min/max} — {@code invalid_input}. Допуск не проверяется:
     * дефектный замер должен быть зарегистрирован.</p>
     */
    private List<ParamChange> validateAndCollect(Obj obj,
                                                 List<UpdateSpec> updates,
                                                 Map<String, Object> inputs) {
        Map<String, Object> safeInputs = inputs == null ? Map.of() : inputs;
        if (updates.isEmpty()) {
            if (!safeInputs.isEmpty()) {
                throw new RejectedException(ReasonCode.UNKNOWN_INPUT,
                        "команда не объявляет обновлений, но передаёт входы: "
                                + String.join(", ", safeInputs.keySet()));
            }
            return List.of();
        }

        // Неизвестный ключ в inputs — отказ, чтобы опечатка не терялась.
        Set<String> declaredInputs = new LinkedHashSet<>();
        for (UpdateSpec update : updates) {
            if (update.fromInput()) {
                declaredInputs.add(update.input());
            }
        }
        for (String provided : safeInputs.keySet()) {
            if (!declaredInputs.contains(provided)) {
                throw new RejectedException(ReasonCode.UNKNOWN_INPUT,
                        "неизвестный вход команды '" + provided + "'");
            }
        }

        List<ParamChange> changes = new ArrayList<>();
        for (UpdateSpec update : updates) {
            Param param = classes.param(obj.classId(), update.parameter())
                    .orElseThrow(() -> new ConfigurationException("update_unknown_parameter: параметр '"
                            + update.parameter() + "' не объявлен у класса '" + obj.classId() + "'"));
            Object raw;
            if (update.fromInput()) {
                String input = update.input();
                if (!safeInputs.containsKey(input)) {
                    throw new RejectedException(ReasonCode.MISSING_INPUT, "не передан вход '"
                            + input + "' для параметра '" + update.parameter() + "'");
                }
                raw = safeInputs.get(input);
            } else {
                raw = update.constValue();
            }
            Object coerced = coerceInput(param, raw);
            requirePhysicalRange(param, coerced);
            changes.add(new ParamChange(update.parameter(), obj.value(update.parameter()), coerced));
        }

        return changes;
    }

    private static Object coerceInput(Param param, Object raw) {
        if (raw == null) {
            throw new RejectedException(ReasonCode.INVALID_INPUT,
                    "не задано значение параметра '" + param.id() + "'");
        }
        if (raw instanceof Map<?, ?> || raw instanceof List<?>) {
            throw new RejectedException(ReasonCode.INVALID_INPUT, "значение параметра '"
                    + param.id() + "' должно быть скаляром");
        }
        try {
            return param.coerce(raw);
        } catch (ConfigurationException e) {
            throw new RejectedException(ReasonCode.INVALID_INPUT, "значение '" + raw
                    + "' не соответствует типу " + param.type().wireName()
                    + " параметра '" + param.id() + "'");
        }
    }

    private static void requirePhysicalRange(Param param, Object value) {
        if (!(value instanceof Number number) || !param.type().isNumeric()) {
            return;
        }
        BigDecimal decimal = number instanceof BigDecimal bd ? bd : new BigDecimal(number.toString());
        if (param.min().isPresent() && decimal.compareTo(param.min().get()) < 0
                || param.max().isPresent() && decimal.compareTo(param.max().get()) > 0) {
            throw new RejectedException(ReasonCode.INVALID_INPUT, "значение "
                    + decimal.toPlainString() + " параметра '" + param.id()
                    + "' вне допустимого диапазона "
                    + param.min().map(BigDecimal::toPlainString).orElse("…") + "…"
                    + param.max().map(BigDecimal::toPlainString).orElse("…"));
        }
    }

    // ------------------------------------------------------------------ события

    /**
     * Проверка непустоты всех связей {@code emit.to} у объекта-источника.
     *
     * @throws RejectedException если хотя бы одна связь отсутствует или пуста
     */
    private void requireEmitLinks(Obj sourceObj, List<EmitSpec> emissions) {
        for (EmitSpec emission : emissions) {
            if (!sourceObj.hasLink(emission.linkName())) {
                throw new RejectedException("связь " + emission.linkName()
                        + " для emit " + emission.eventName() + " отсутствует или пуста");
            }
        }
    }

    /**
     * Ставит по одному сообщению на каждого получателя из связи {@code emit.to}.
     *
     * @return идентификаторы созданных сообщений в порядке постановки
     */
    private List<String> enqueue(Obj sourceObj,
                                 List<EmitSpec> emissions,
                                 String commandId,
                                 String causedByEventId) {
        List<String> ids = new ArrayList<>();
        for (EmitSpec emission : emissions) {
            for (String recipientId : sourceObj.targets(emission.linkName())) {
                EventMessage message = new EventMessage(
                        newEventId(), emission.eventName(), sourceObj.id(), recipientId,
                        commandId, causedByEventId);
                queue.addLast(message);
                ids.add(message.messageId());
            }
        }
        return ids;
    }

    /** Обрабатывает очередь до пустоты (FIFO) с защитой от зацикливания. */
    private List<EventDelivery> drainQueue(String commandId) {
        List<EventDelivery> deliveries = new ArrayList<>();
        int attempts = 0;
        while (!queue.isEmpty()) {
            if (attempts >= MAX_DELIVERIES_PER_COMMAND) {
                EventMessage dropped = queue.pollFirst();
                deliveries.add(new EventDelivery(dropped.messageId(), dropped.eventName(),
                        dropped.commandId(), dropped.causedByEventId(), dropped.sourceObjectId(),
                        dropped.recipientObjectId(), stateOf(dropped.recipientObjectId()),
                        stateOf(dropped.recipientObjectId()), CommandOutcome.ERROR,
                        "превышен предел доставки событий (возможен цикл)",
                        ReasonCode.EVENT_LIMIT_EXCEEDED, List.of(), List.of()));
                queue.clear();
                break;
            }
            attempts++;
            EventMessage message = queue.pollFirst();
            deliveries.add(deliver(message));
        }
        return deliveries;
    }

    /**
     * Одна попытка доставки события в соответствии с {@code spec.md} §5.4.
     * Отказ/ошибка не меняют получателя и не порождают новых сообщений.
     */
    private EventDelivery deliver(EventMessage message) {
        String recipientId = message.recipientObjectId();
        ProcessInstance recipient = running.get(recipientId);
        if (recipient == null) {
            return delivery(message, null, null, CommandOutcome.REJECTED,
                    ReasonCode.PROCESS_NOT_STARTED, "процесс получателя не запущен",
                    List.of(), List.of());
        }
        String stateBefore = recipient.stateId();
        StateMachine machine = templates.requireForClass(recipient.classId());
        State current = machine.state(recipient.stateId());
        if (current.isFinal()) {
            return delivery(message, stateBefore, stateBefore, CommandOutcome.REJECTED,
                    ReasonCode.PROCESS_FINISHED, "процесс получателя завершён",
                    List.of(), List.of());
        }

        Obj recipientObj = objects.require(recipientId);

        List<EventTransition> candidates = machine.eventTransitionsFrom(
                recipient.stateId(), message.eventName());
        if (candidates.isEmpty()) {
            return delivery(message, stateBefore, stateBefore, CommandOutcome.REJECTED,
                    ReasonCode.NO_EVENT_TRANSITION,
                    "нет подходящего обработчика события " + message.eventName()
                            + " в состоянии " + stateBefore, List.of(), List.of());
        }

        // Проверка источника: идентификатор отправителя должен входить в связь у получателя.
        List<EventTransition> bySource = new ArrayList<>();
        for (EventTransition candidate : candidates) {
            if (candidate.allowsSender(recipientObj, message.sourceObjectId())) {
                bySource.add(candidate);
            }
        }
        if (bySource.isEmpty()) {
            String reason = recipientObj.targets(candidates.getFirst().sourceLinkId()).isEmpty()
                    ? "у получателя отсутствует связь " + candidates.getFirst().sourceLinkId()
                    : "отправитель " + message.sourceObjectId() + " не входит в связь "
                            + candidates.getFirst().sourceLinkId();
            return delivery(message, stateBefore, stateBefore, CommandOutcome.REJECTED,
                    ReasonCode.SOURCE_NOT_ALLOWED, reason, List.of(), List.of());
        }

        // Необязательное условие вычисляется относительно объекта-получателя.
        List<EventTransition> matched = new ArrayList<>();
        for (EventTransition candidate : bySource) {
            if (candidate.isApplicable(recipientObj, evalContext)) {
                matched.add(candidate);
            }
        }
        if (matched.isEmpty()) {
            return delivery(message, stateBefore, stateBefore, CommandOutcome.REJECTED,
                    ReasonCode.CONDITION_FAILED, "условие перехода не выполнено",
                    List.of(), List.of());
        }
        if (matched.size() > 1) {
            return delivery(message, stateBefore, stateBefore, CommandOutcome.ERROR,
                    ReasonCode.EVENT_AMBIGUOUS,
                    "неоднозначный переход по событию: подходит " + matched.size() + " перехода",
                    List.of(), List.of());
        }

        EventTransition chosen = matched.getFirst();

        // Проверка обновлений и emit-связей у получателя до мутации.
        List<ParamChange> changes;
        try {
            changes = validateAndCollect(recipientObj, chosen.updates(), Map.of());
        } catch (RejectedException e) {
            return delivery(message, stateBefore, stateBefore, CommandOutcome.REJECTED,
                    e.reasonCode(), e.reason(), List.of(), List.of());
        }
        try {
            requireEmitLinks(recipientObj, chosen.emissions());
        } catch (RejectedException e) {
            return delivery(message, stateBefore, stateBefore, CommandOutcome.REJECTED,
                    e.reasonCode(), e.reason(), List.of(), List.of());
        }

        recipient.applyEvent(chosen.targetId());
        for (ParamChange change : changes) {
            recipientObj.setValue(change.parameter(), change.after());
        }
        List<String> emitted = enqueue(recipientObj, chosen.emissions(),
                message.commandId(), message.messageId());
        return delivery(message, stateBefore, recipient.stateId(), CommandOutcome.ACCEPTED,
                null, null, emitted, changes);
    }

    private static EventDelivery delivery(EventMessage message,
                                          String stateBefore,
                                          String stateAfter,
                                          CommandOutcome outcome,
                                          String reasonCode,
                                          String reason,
                                          List<String> emitted,
                                          List<ParamChange> changes) {
        return new EventDelivery(message.messageId(), message.eventName(), message.commandId(),
                message.causedByEventId(), message.sourceObjectId(), message.recipientObjectId(),
                stateBefore, stateAfter, outcome, reason, reasonCode, emitted, changes);
    }

    private static Set<String> effectiveRoles(List<Transition> transitions, State state) {
        Set<String> roles = new LinkedHashSet<>();
        for (Transition transition : transitions) {
            roles.addAll(transition.effectiveRoles(state));
        }
        return roles;
    }

    private static String newCommandId() {
        return "cmd-" + UUID.randomUUID().toString().replace("-", "");
    }

    private static String newEventId() {
        return "evt-" + UUID.randomUUID().toString().replace("-", "");
    }

    public ClassRegistry classes() {
        return classes;
    }

    public ObjectRepository objects() {
        return objects;
    }

    public UserDirectory users() {
        return users;
    }

    public TemplateCatalog templates() {
        return templates;
    }

    public EvalContext evalContext() {
        return evalContext;
    }

    private static String join(Iterable<String> values) {
        List<String> list = new ArrayList<>();
        values.forEach(list::add);
        return String.join(", ", list);
    }
}
