package ru.etu.mopis.command;

import java.util.Map;

import ru.etu.mopis.error.CommandOutcome;
import ru.etu.mopis.error.ReasonCode;
import ru.etu.mopis.error.RejectedException;
import ru.etu.mopis.fsm.ActResult;
import ru.etu.mopis.fsm.ProcessEngine;
import ru.etu.mopis.user.User;

/**
 * Команда выполнения действия над запущенным процессом.
 * Переносит поля {@link ActResult} в {@link CommandResult}, дополняя исходом и сообщением.
 * Входы ({@code inputs}) и журнальные метаданные ({@code meta}) передаются движку как есть.
 */
public final class ActionCommand implements Command {

    private final ProcessEngine engine;
    private final String userId;
    private final String objectId;
    private final String actionId;
    private final Map<String, Object> inputs;
    private final Map<String, Object> meta;
    private final String commandId;
    private ActResult lastResult;

    public ActionCommand(ProcessEngine engine, String userId, String objectId, String actionId) {
        this(engine, userId, objectId, actionId, Map.of(), Map.of(), null);
    }

    public ActionCommand(ProcessEngine engine, String userId, String objectId,
                         String actionId, String commandId) {
        this(engine, userId, objectId, actionId, Map.of(), Map.of(), commandId);
    }

    public ActionCommand(ProcessEngine engine,
                         String userId,
                         String objectId,
                         String actionId,
                         Map<String, Object> inputs,
                         Map<String, Object> meta,
                         String commandId) {
        this.engine = engine;
        this.userId = userId;
        this.objectId = objectId;
        this.actionId = actionId;
        this.inputs = inputs == null ? Map.of() : inputs;
        this.meta = meta == null ? Map.of() : meta;
        this.commandId = commandId;
    }

    public String userId() {
        return userId;
    }

    public String objectId() {
        return objectId;
    }

    public String actionId() {
        return actionId;
    }

    /** Результат последнего успешного выполнения (для обогащения записи журнала). */
    public ActResult lastResult() {
        return lastResult;
    }

    @Override
    public CommandResult execute() {
        String stateBefore = engine.stateOf(objectId);
        User user = engine.users().find(userId).orElseThrow(
                () -> new RejectedException(ReasonCode.USER_NOT_FOUND,
                        "пользователь не найден: " + userId));
        ActResult result = engine.act(user, objectId, actionId, inputs, meta,
                commandId == null ? "cmd-" + java.util.UUID.randomUUID().toString().replace("-", "")
                        : commandId);
        this.lastResult = result;
        return new CommandResult(CommandOutcome.ACCEPTED, stateBefore, result.stateAfter(), null,
                "переход выполнен", result.emittedEventIds(), result.deliveries(),
                result.changes(), result.metadata());
    }
}
