package ru.etu.mopis.command;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Команда, поступившая на обработку: тип ({@code start}/{@code action}), пользователь,
 * объект, действие (только для {@code action}), а также необязательные входы команды
 * ({@code inputs} — значения технических замеров) и журнальные метаданные ({@code meta}).
 *
 * <p>{@code inputs} и {@code meta} — плоские словари скалярных значений; ядро не
 * интерпретирует {@code meta} и не использует его в условиях. Конструктор из четырёх
 * аргументов сохранён ради совместимости 3-1-2.</p>
 */
public record CommandMessage(String type,
                             String userId,
                             String objectId,
                             String actionId,
                             Map<String, Object> inputs,
                             Map<String, Object> meta) {

    public static final String TYPE_START = "start";
    public static final String TYPE_ACTION = "action";

    public CommandMessage {
        inputs = freeze(inputs);
        meta = freeze(meta);
    }

    public CommandMessage(String type, String userId, String objectId, String actionId) {
        this(type, userId, objectId, actionId, Map.of(), Map.of());
    }

    public static CommandMessage start(String userId, String objectId) {
        return new CommandMessage(TYPE_START, userId, objectId, null);
    }

    public static CommandMessage action(String userId, String objectId, String actionId) {
        return new CommandMessage(TYPE_ACTION, userId, objectId, actionId);
    }

    public static CommandMessage action(String userId,
                                        String objectId,
                                        String actionId,
                                        Map<String, Object> inputs,
                                        Map<String, Object> meta) {
        return new CommandMessage(TYPE_ACTION, userId, objectId, actionId, inputs, meta);
    }

    public boolean isStart() {
        return TYPE_START.equals(type);
    }

    public boolean isAction() {
        return TYPE_ACTION.equals(type);
    }

    public boolean hasInputs() {
        return !inputs.isEmpty();
    }

    public boolean hasMeta() {
        return !meta.isEmpty();
    }

    private static Map<String, Object> freeze(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            if (key != null) {
                copy.put(key, value);
            }
        });
        return Collections.unmodifiableMap(copy);
    }
}
