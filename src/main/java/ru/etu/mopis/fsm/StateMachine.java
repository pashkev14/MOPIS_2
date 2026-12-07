package ru.etu.mopis.fsm;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import ru.etu.mopis.error.ConfigurationException;
import ru.etu.mopis.user.User;

/**
 * Шаблон процесса (табличный автомат). Общие неизменяемые данные: создаётся один раз
 * при загрузке конфигурации и <b>не хранит</b> текущее состояние — его хранит
 * {@link ProcessInstance}.
 *
 * <p>Переходы индексируются двумя таблицами: по паре (состояние, действие) и по паре
 * (состояние, событие).</p>
 */
public final class StateMachine {

    private final String processId;
    private final String title;
    private final String classId;
    private final AppliesTo appliesTo;
    private final Set<String> createRoles;
    private final Map<String, State> states;
    private final Map<String, ActionDef> actions;
    private final List<Transition> transitions;
    private final List<EventTransition> eventTransitions;
    private final Map<String, List<Transition>> table;
    private final Map<String, List<EventTransition>> eventTable;
    private final Map<String, State> initialStates;

    public StateMachine(String processId,
                        String title,
                        String classId,
                        Set<String> createRoles,
                        Map<String, State> states,
                        Map<String, ActionDef> actions,
                        List<Transition> transitions) {
        this(processId, title, classId, AppliesTo.EXACT, createRoles,
                states, actions, transitions, List.of());
    }

    public StateMachine(String processId,
                        String title,
                        String classId,
                        Set<String> createRoles,
                        Map<String, State> states,
                        Map<String, ActionDef> actions,
                        List<Transition> transitions,
                        List<EventTransition> eventTransitions) {
        this(processId, title, classId, AppliesTo.EXACT, createRoles,
                states, actions, transitions, eventTransitions);
    }

    public StateMachine(String processId,
                        String title,
                        String classId,
                        AppliesTo appliesTo,
                        Set<String> createRoles,
                        Map<String, State> states,
                        Map<String, ActionDef> actions,
                        List<Transition> transitions,
                        List<EventTransition> eventTransitions) {
        this.processId = processId;
        this.title = title;
        this.classId = classId;
        this.appliesTo = appliesTo == null ? AppliesTo.EXACT : appliesTo;
        this.createRoles = Collections.unmodifiableSet(new LinkedHashSet<>(createRoles));
        this.states = Collections.unmodifiableMap(new LinkedHashMap<>(states));
        this.actions = Collections.unmodifiableMap(new LinkedHashMap<>(actions));
        this.transitions = List.copyOf(transitions);
        this.eventTransitions = List.copyOf(eventTransitions);

        Map<String, List<Transition>> actionIndex = new LinkedHashMap<>();
        for (Transition transition : transitions) {
            actionIndex.computeIfAbsent(key(transition.sourceId(), transition.actionId()),
                    ignored -> new ArrayList<>()).add(transition);
        }
        this.table = freeze(actionIndex);

        Map<String, List<EventTransition>> eventIndex = new LinkedHashMap<>();
        for (EventTransition transition : eventTransitions) {
            eventIndex.computeIfAbsent(key(transition.sourceId(), transition.eventName()),
                    ignored -> new ArrayList<>()).add(transition);
        }
        this.eventTable = freeze(eventIndex);

        Map<String, State> initial = new LinkedHashMap<>();
        for (State state : this.states.values()) {
            if (state.isInitial()) {
                initial.put(state.id(), state);
            }
        }
        if (initial.size() != 1) {
            throw new ConfigurationException("шаблон '" + processId
                    + "' должен иметь ровно одно начальное состояние, найдено: " + initial.size());
        }
        this.initialStates = Collections.unmodifiableMap(initial);
    }

    public String processId() {
        return processId;
    }

    public String title() {
        return title;
    }

    /** Класс объекта, к которому привязан шаблон. */
    public String classId() {
        return classId;
    }

    /** Область действия шаблона: точный класс или также его наследники. */
    public AppliesTo appliesTo() {
        return appliesTo;
    }

    public Set<String> createRoles() {
        return createRoles;
    }

    public Map<String, State> states() {
        return states;
    }

    public Map<String, ActionDef> actions() {
        return actions;
    }

    public List<Transition> transitions() {
        return transitions;
    }

    public List<EventTransition> eventTransitions() {
        return eventTransitions;
    }

    public State initialState() {
        return initialStates.values().iterator().next();
    }

    public State state(String stateId) {
        State state = states.get(stateId);
        if (state == null) {
            throw new ConfigurationException("неизвестное состояние шаблона '" + processId + "': " + stateId);
        }
        return state;
    }

    public Optional<ActionDef> action(String actionId) {
        return Optional.ofNullable(actions.get(actionId));
    }

    /** Кандидаты по паре (состояние, действие) — ещё без проверки условий. */
    public List<Transition> transitionsFrom(String stateId, String actionId) {
        return table.getOrDefault(key(stateId, actionId), List.of());
    }

    /** Кандидаты по паре (состояние, событие) — ещё без проверки источника и условия. */
    public List<EventTransition> eventTransitionsFrom(String stateId, String eventName) {
        return eventTable.getOrDefault(key(stateId, eventName), List.of());
    }

    /** Может ли пользователь создать процесс по этому шаблону. */
    public boolean canCreate(User user) {
        return user != null && user.hasAnyRole(createRoles);
    }

    private static <T> Map<String, List<T>> freeze(Map<String, List<T>> index) {
        Map<String, List<T>> frozen = new LinkedHashMap<>();
        index.forEach((k, v) -> frozen.put(k, List.copyOf(v)));
        return Collections.unmodifiableMap(frozen);
    }

    private static String key(String stateId, String triggerId) {
        return stateId + '\u0000' + triggerId;
    }

    @Override
    public String toString() {
        return "StateMachine[" + processId + ":" + classId + "]";
    }
}
