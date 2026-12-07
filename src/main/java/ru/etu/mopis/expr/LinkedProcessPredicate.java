package ru.etu.mopis.expr;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import ru.etu.mopis.aggregate.Aggregate;
import ru.etu.mopis.error.ConfigurationException;
import ru.etu.mopis.type.Obj;

/**
 * Предикат связанного процесса: проверяет состояние или последнее успешное действие
 * процессов объектов из именованной связи текущего объекта.
 *
 * <p>Семантика ({@code spec.md} §5.3):</p>
 * <ol>
 *   <li>берётся связь {@code linkName} у объекта;</li>
 *   <li>если объекта нет или связь пуста — весь предикат {@code false} (до применения {@code not});</li>
 *   <li>для каждого объекта связи: незапущенный процесс → {@code false}; поле {@code last_action}
 *       при {@code lastActionId == null} → {@code false} (даже для {@code !=});</li>
 *   <li>результаты объединяются стратегией {@link Aggregate}.</li>
 * </ol>
 *
 * <p>Предикат — чистая функция: не бросает исключений из-за данных и не меняет процессы.</p>
 */
public final class LinkedProcessPredicate implements Expression {

    public static final String FIELD_STATE = "state";
    public static final String FIELD_LAST_ACTION = "last_action";

    public static final String OP_EQ = "=";
    public static final String OP_NE = "!=";

    private static final Set<String> FIELDS = Set.of(FIELD_STATE, FIELD_LAST_ACTION);
    private static final Set<String> OPERATORS = Set.of(OP_EQ, OP_NE);

    private final String linkName;
    private final String field;
    private final String operator;
    private final String value;
    private final Aggregate aggregate;

    public LinkedProcessPredicate(String linkName,
                                  String field,
                                  String operator,
                                  String value,
                                  Aggregate aggregate) {
        this.linkName = requireText(linkName, "имя связи предиката");
        this.field = normalize(field, FIELDS, "поле предиката связанного процесса");
        this.operator = normalize(operator, OPERATORS, "оператор предиката связанного процесса");
        this.value = requireText(value, "значение предиката связанного процесса");
        if (aggregate == null) {
            throw new ConfigurationException("не задан агрегатор предиката связи '" + linkName + "'");
        }
        this.aggregate = aggregate;
    }

    public String linkName() {
        return linkName;
    }

    public String field() {
        return field;
    }

    public String operator() {
        return operator;
    }

    public String value() {
        return value;
    }

    public Aggregate aggregate() {
        return aggregate;
    }

    @Override
    public boolean eval(Obj obj, EvalContext ctx) {
        if (obj == null || ctx == null) {
            return false;
        }
        List<String> targetIds = obj.targets(linkName);
        if (targetIds.isEmpty()) {
            // Пустая связь: весь предикат ложен, в том числе с агрегатором all.
            return false;
        }

        List<Boolean> results = new ArrayList<>(targetIds.size());
        for (String targetId : targetIds) {
            Optional<ProcessSnapshot> snapshot = ctx.processes().snapshot(targetId);
            if (snapshot.isEmpty()) {
                // Процесс адресата не запущен — проверка для этого объекта ложна.
                results.add(false);
                continue;
            }
            ProcessSnapshot process = snapshot.get();
            String current;
            if (FIELD_STATE.equals(field)) {
                current = process.stateId();
            } else {
                current = process.lastActionId();
                if (current == null) {
                    // Решения ещё нет: ложь даже для оператора "!=".
                    results.add(false);
                    continue;
                }
            }
            boolean equal = value.equals(current);
            results.add(OP_EQ.equals(operator) ? equal : !equal);
        }
        return aggregate.combine(results);
    }

    private static String normalize(String raw, Set<String> supported, String where) {
        if (raw == null || raw.isBlank()) {
            throw new ConfigurationException("не задано " + where);
        }
        String normalized = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (!supported.contains(normalized)) {
            throw new ConfigurationException("неподдерживаемое " + where + ": " + raw);
        }
        return normalized;
    }

    private static String requireText(String raw, String where) {
        if (raw == null || raw.isBlank()) {
            throw new ConfigurationException("не задано " + where);
        }
        return raw.trim();
    }

    @Override
    public String toString() {
        return "link(" + linkName + ")." + field + " " + operator + " " + value
                + " [" + aggregate.name() + "]";
    }
}
