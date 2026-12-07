package ru.etu.mopis.error;

/**
 * Машиночитаемые коды причин отказа/ошибки (spec §6.3). Строковые константы, а не enum,
 * чтобы новые причины можно было добавлять без ломки журнала; значение не содержит
 * имён предметной области.
 */
public final class ReasonCode {

    // команда: отказ
    public static final String OBJECT_NOT_FOUND = "object_not_found";
    public static final String USER_NOT_FOUND = "user_not_found";
    public static final String PROCESS_NOT_STARTED = "process_not_started";
    public static final String PROCESS_FINISHED = "process_finished";
    public static final String UNKNOWN_ACTION = "unknown_action";
    public static final String NO_TRANSITION = "no_transition";
    public static final String TEMPLATE_NOT_FOUND = "template_not_found";
    public static final String ROLE_REQUIRED = "role_required";
    public static final String CONDITION_FAILED = "condition_failed";
    public static final String ALREADY_STARTED = "already_started";
    public static final String INVALID_INPUT = "invalid_input";
    public static final String MISSING_INPUT = "missing_input";
    public static final String UNKNOWN_INPUT = "unknown_input";

    // команда: ошибка
    public static final String BAD_COMMAND = "bad_command";
    public static final String AMBIGUOUS_TRANSITION = "ambiguous_transition";
    public static final String EVENT_LIMIT_EXCEEDED = "event_limit_exceeded";

    // событие: отказ
    public static final String TARGET_NOT_FOUND = "target_not_found";
    public static final String NO_EVENT_TRANSITION = "no_event_transition";
    public static final String SOURCE_NOT_ALLOWED = "source_not_allowed";

    // событие: ошибка
    public static final String EVENT_AMBIGUOUS = "event_ambiguous";

    private ReasonCode() {
    }
}
