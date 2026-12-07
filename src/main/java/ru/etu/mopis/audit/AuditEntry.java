package ru.etu.mopis.audit;

import java.util.List;
import java.util.Map;

import ru.etu.mopis.error.CommandOutcome;

/**
 * Одна запись журнала. Две разновидности — {@link CommandEntry} и {@link EventEntry}.
 *
 * <p>Общие методы позволяют единообразно читать журнал (в том числе из {@link MemoryLog}).
 * Поля, неприменимые к виду записи, равны {@code null} или пустому списку/карте.</p>
 */
public sealed interface AuditEntry permits CommandEntry, EventEntry {

    EntryType entryType();

    /** Тип команды: {@code start}/{@code action} (только у записи команды). */
    default String commandType() {
        return null;
    }

    /** Пользователь (только у записи команды). */
    default String userId() {
        return null;
    }

    default String objectId() {
        return null;
    }

    default String actionId() {
        return null;
    }

    String stateBefore();

    String stateAfter();

    CommandOutcome result();

    String reason();

    List<String> emittedEventIds();

    /** Машиночитаемый код причины (spec §6.3) или {@code null}. */
    default String reasonCode() {
        return null;
    }

    /** Изменения технических замеров {@code before → after}; при отказе пусто. */
    default List<ParamChange> changes() {
        return List.of();
    }

    /** Журнальные метаданные команды без интерпретации или {@code null}. */
    default Map<String, Object> metadata() {
        return null;
    }

    /** Эффективный класс объекта или {@code null}. */
    default String objectClass() {
        return null;
    }

    /** Идентификатор шаблона процесса или {@code null}. */
    default String process() {
        return null;
    }

    /** Роли пользователя на момент команды (пусто у события). */
    default List<String> userRoles() {
        return List.of();
    }
}
