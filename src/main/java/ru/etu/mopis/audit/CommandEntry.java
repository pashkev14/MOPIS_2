package ru.etu.mopis.audit;

import java.util.List;
import java.util.Map;

import ru.etu.mopis.error.CommandOutcome;

/**
 * Запись обработанной пользовательской команды.
 *
 * <p>Семь полей 3-1-1 ({@code command}, {@code user}, {@code object}, {@code state_before},
 * {@code state_after}, {@code result}, {@code reason}) сохранены по именам и порядку;
 * {@code entry_type}, {@code command_id} и {@code emitted_events} добавлены в конец записи.
 * Расширения 3-2 ({@code reason_code}, {@code user_roles}, {@code object_class},
 * {@code process}, {@code changes}, {@code metadata}) необязательны и выводятся только
 * в полном формате журнала.</p>
 *
 * @param commandType     тип команды: {@code start} или {@code action}
 * @param userId          пользователь из команды
 * @param objectId        объект из команды
 * @param actionId        действие (только для {@code action}), иначе {@code null}
 * @param stateBefore     состояние до обработки или {@code null}
 * @param stateAfter      состояние после обработки
 * @param result          исход обработки
 * @param reason          причина отказа/ошибки, {@code null} при успехе
 * @param commandId       идентификатор корреляции команды ({@code cmd-...})
 * @param emittedEventIds id сообщений, непосредственно созданных переходом команды
 * @param reasonCode      машиночитаемый код причины или {@code null}
 * @param userRoles       роли пользователя на момент команды
 * @param objectClass     эффективный класс объекта
 * @param process         идентификатор шаблона процесса
 * @param changes         изменения технических замеров {@code before → after}
 * @param metadata        журнальные метаданные команды без интерпретации
 * @param inputs          входы команды (значения замеров) или пустая карта
 * @param meta            исходные метаданные команды или пустая карта
 * @param lastActionBefore последнее действие до команды
 * @param lastActionAfter  последнее действие после команды
 */
public record CommandEntry(String commandType,
                           String userId,
                           String objectId,
                           String actionId,
                           String stateBefore,
                           String stateAfter,
                           CommandOutcome result,
                           String reason,
                           String commandId,
                           List<String> emittedEventIds,
                           String reasonCode,
                           List<String> userRoles,
                           String objectClass,
                           String process,
                           List<ParamChange> changes,
                           Map<String, Object> metadata,
                           Map<String, Object> inputs,
                           Map<String, Object> meta,
                           String lastActionBefore,
                           String lastActionAfter) implements AuditEntry {

    public CommandEntry {
        emittedEventIds = emittedEventIds == null ? List.of() : List.copyOf(emittedEventIds);
        userRoles = userRoles == null ? List.of() : List.copyOf(userRoles);
        changes = changes == null ? List.of() : List.copyOf(changes);
        metadata = metadata == null || metadata.isEmpty() ? null : Map.copyOf(metadata);
        inputs = inputs == null ? Map.of() : Map.copyOf(inputs);
        meta = meta == null ? Map.of() : Map.copyOf(meta);
    }

    /** Конструктор 3-1-1: идентификаторы корреляции генерируются. */
    public CommandEntry(String commandType,
                        String userId,
                        String objectId,
                        String actionId,
                        String stateBefore,
                        String stateAfter,
                        CommandOutcome result,
                        String reason) {
        this(commandType, userId, objectId, actionId, stateBefore, stateAfter, result, reason,
                "cmd-" + java.util.UUID.randomUUID().toString().replace("-", ""), List.of());
    }

    /** Конструктор 3-1-2: корреляция без расширений 3-2. */
    public CommandEntry(String commandType,
                        String userId,
                        String objectId,
                        String actionId,
                        String stateBefore,
                        String stateAfter,
                        CommandOutcome result,
                        String reason,
                        String commandId,
                        List<String> emittedEventIds) {
        this(commandType, userId, objectId, actionId, stateBefore, stateAfter, result, reason,
                commandId, emittedEventIds, null, List.of(), null, null, List.of(), null,
                Map.of(), Map.of(), null, null);
    }

    @Override
    public EntryType entryType() {
        return EntryType.COMMAND;
    }

    @Override
    public String reasonCode() {
        return reasonCode;
    }

    @Override
    public List<ParamChange> changes() {
        return changes;
    }

    @Override
    public Map<String, Object> metadata() {
        return metadata;
    }

    @Override
    public String objectClass() {
        return objectClass;
    }

    @Override
    public String process() {
        return process;
    }

    @Override
    public List<String> userRoles() {
        return userRoles;
    }
}
