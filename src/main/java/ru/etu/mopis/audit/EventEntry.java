package ru.etu.mopis.audit;

import java.util.List;

import ru.etu.mopis.error.CommandOutcome;

/**
 * Запись одной попытки доставки события (успех, отказ или ошибка).
 *
 * <p>Расширения 3-2 ({@code reason_code}, {@code object_class}, {@code process},
 * {@code changes}, {@code last_action_before}/{@code last_action_after}) необязательны
 * и выводятся только в полном формате журнала.</p>
 */
public record EventEntry(String eventName,
                         String eventId,
                         String commandId,
                         String causedByEventId,
                         String sourceObjectId,
                         String recipientObjectId,
                         String stateBefore,
                         String stateAfter,
                         CommandOutcome result,
                         String reason,
                         String reasonCode,
                         List<String> emittedEventIds,
                         String objectClass,
                         String process,
                         List<ParamChange> changes,
                         String lastActionBefore,
                         String lastActionAfter) implements AuditEntry {

    public EventEntry {
        emittedEventIds = emittedEventIds == null ? List.of() : List.copyOf(emittedEventIds);
        changes = changes == null ? List.of() : List.copyOf(changes);
    }

    /** Конструктор 3-1-2: без расширений 3-2. */
    public EventEntry(String eventName,
                      String eventId,
                      String commandId,
                      String causedByEventId,
                      String sourceObjectId,
                      String recipientObjectId,
                      String stateBefore,
                      String stateAfter,
                      CommandOutcome result,
                      String reason,
                      List<String> emittedEventIds) {
        this(eventName, eventId, commandId, causedByEventId, sourceObjectId, recipientObjectId,
                stateBefore, stateAfter, result, reason, null, emittedEventIds,
                null, null, List.of(), null, null);
    }

    @Override
    public EntryType entryType() {
        return EntryType.EVENT;
    }

    @Override
    public String objectId() {
        return recipientObjectId;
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
    public String objectClass() {
        return objectClass;
    }

    @Override
    public String process() {
        return process;
    }
}
