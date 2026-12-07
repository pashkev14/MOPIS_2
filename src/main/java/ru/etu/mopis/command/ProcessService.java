package ru.etu.mopis.command;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import ru.etu.mopis.audit.AuditEntry;
import ru.etu.mopis.audit.AuditLog;
import ru.etu.mopis.audit.CommandEntry;
import ru.etu.mopis.audit.EventEntry;
import ru.etu.mopis.audit.ParamChange;
import ru.etu.mopis.error.CommandException;
import ru.etu.mopis.error.CommandOutcome;
import ru.etu.mopis.error.ReasonCode;
import ru.etu.mopis.error.RejectedException;
import ru.etu.mopis.event.EventDelivery;
import ru.etu.mopis.fsm.ProcessEngine;
import ru.etu.mopis.fsm.ProcessInstance;
import ru.etu.mopis.type.Obj;

/**
 * Единственная точка обработки команд и записи в журнал.
 *
 * <p>На каждую команду пишется ровно одна {@link CommandEntry} (успех, отказ, ошибка),
 * затем по одной {@link EventEntry} на каждую попытку доставки, вызванную этой командой,
 * в порядке FIFO. Все записи цепочки имеют общий {@code command_id}.</p>
 *
 * <p>Запись команды обогащается расширениями 3-2: машиночитаемый код причины, роли
 * пользователя, класс и шаблон процесса, {@code changes} замеров и {@code metadata}
 * команды. Расширения не влияют на исход и на обязательные поля 3-1-1.</p>
 */
public final class ProcessService {

    private final ProcessEngine engine;
    private final AuditLog audit;

    public ProcessService(ProcessEngine engine, AuditLog audit) {
        this.engine = engine;
        this.audit = audit;
    }

    public CommandResult send(CommandMessage message) {
        String commandId = newCommandId();
        String objectId = message == null ? null : message.objectId();
        String stateBefore = engine.stateOf(objectId);
        String lastActionBefore = lastActionOf(objectId);

        CommandResult result;
        String reasonCode = null;
        ActSnapshot act = ActSnapshot.EMPTY;
        try {
            Command command = createCommand(message, commandId);
            result = command.execute();
            if (command instanceof ActionCommand actionCommand && actionCommand.lastResult() != null) {
                act = new ActSnapshot(actionCommand.lastResult().changes(),
                        actionCommand.lastResult().metadata());
            }
        } catch (CommandException e) {
            reasonCode = e.reasonCode();
            result = failure(objectId, e.outcome(), e.reason(), stateBefore);
        } catch (RuntimeException e) {
            result = failure(objectId, CommandOutcome.ERROR,
                    "ошибка обработки команды: " + describe(e), stateBefore);
        }

        Optional<ProcessInstance> instance = engine.instanceOf(objectId);
        String objectClass = objectId == null ? null
                : engine.objects().find(objectId).map(Obj::classId).orElse(null);
        String processId = instance.map(ProcessInstance::processId).orElse(null);
        String lastActionAfter = instance.map(ProcessInstance::lastActionId)
                .orElse(lastActionBefore);
        List<String> userRoles = message == null ? List.of()
                : engine.users().find(message.userId())
                        .map(user -> List.copyOf(user.roles()))
                        .orElse(List.of());

        audit.write(new CommandEntry(
                message == null ? null : message.type(),
                message == null ? null : message.userId(),
                objectId,
                message == null ? null : message.actionId(),
                result.stateBefore(),
                result.stateAfter(),
                result.outcome(),
                result.reason(),
                commandId,
                result.emittedEventIds(),
                reasonCode,
                userRoles,
                objectClass,
                processId,
                act.changes(),
                metadataOf(message, act),
                message == null ? Map.of() : message.inputs(),
                message == null ? Map.of() : message.meta(),
                lastActionBefore,
                lastActionAfter));

        publish(result, commandId);
        return result;
    }

    private record ActSnapshot(List<ParamChange> changes, Map<String, Object> metadata) {
        static final ActSnapshot EMPTY = new ActSnapshot(List.of(), null);
    }

    /** Метаданные команды переносятся в журнал без интерпретации, в том числе при отказе. */
    private static Map<String, Object> metadataOf(CommandMessage message, ActSnapshot act) {
        if (act.metadata() != null && !act.metadata().isEmpty()) {
            return act.metadata();
        }
        if (message == null || !message.hasMeta()) {
            return null;
        }
        return message.meta();
    }

    /** Пишет запись на каждую попытку доставки события в порядке обработки. */
    private void publish(CommandResult result, String commandId) {
        for (EventDelivery delivery : result.deliveries()) {
            String recipientId = delivery.recipientObjectId();
            String objectClass = recipientId == null ? null
                    : engine.objects().find(recipientId).map(Obj::classId).orElse(null);
            String processId = recipientId == null ? null
                    : engine.instanceOf(recipientId).map(ProcessInstance::processId).orElse(null);
            String lastAction = lastActionOf(recipientId);
            audit.write(new EventEntry(
                    delivery.eventName(),
                    delivery.eventId(),
                    commandId,
                    delivery.causedByEventId(),
                    delivery.sourceObjectId(),
                    recipientId,
                    delivery.stateBefore(),
                    delivery.stateAfter(),
                    delivery.outcome(),
                    delivery.reason(),
                    delivery.reasonCode(),
                    delivery.emittedEventIds(),
                    objectClass,
                    processId,
                    delivery.changes(),
                    lastAction,
                    lastAction));
        }
    }

    private String lastActionOf(String objectId) {
        return objectId == null ? null
                : engine.instanceOf(objectId).map(ProcessInstance::lastActionId).orElse(null);
    }

    private Command createCommand(CommandMessage message, String commandId) {
        if (message == null) {
            throw new RejectedException(ReasonCode.BAD_COMMAND, "команда не задана");
        }
        if (message.userId() == null || message.userId().isBlank()) {
            throw new RejectedException(ReasonCode.BAD_COMMAND, "не задан пользователь команды");
        }
        if (message.objectId() == null || message.objectId().isBlank()) {
            throw new RejectedException(ReasonCode.BAD_COMMAND, "не задан объект команды");
        }
        if (message.isStart()) {
            if (message.hasInputs() || message.hasMeta()) {
                throw new RejectedException(ReasonCode.BAD_COMMAND,
                        "inputs и meta допустимы только у команды action");
            }
            return new StartCommand(engine, message.userId(), message.objectId());
        }
        if (message.isAction()) {
            if (message.actionId() == null || message.actionId().isBlank()) {
                throw new RejectedException(ReasonCode.BAD_COMMAND, "не задано действие команды");
            }
            return new ActionCommand(engine, message.userId(), message.objectId(),
                    message.actionId(), message.inputs(), message.meta(), commandId);
        }
        throw new CommandException(CommandOutcome.ERROR, ReasonCode.BAD_COMMAND,
                "неизвестный тип команды: " + message.type());
    }

    /**
     * Отказ/ошибка не меняет состояние: {@code state_after} совпадает с {@code state_before}.
     */
    private CommandResult failure(String objectId, CommandOutcome outcome, String reason, String stateBefore) {
        String current = engine.stateOf(objectId);
        String stateAfter = current != null ? current : stateBefore;
        return new CommandResult(outcome, stateBefore, stateAfter, reason, reason);
    }

    private static String describe(RuntimeException e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private static String newCommandId() {
        return "cmd-" + java.util.UUID.randomUUID().toString().replace("-", "");
    }

    public ProcessEngine engine() {
        return engine;
    }

    /** Запись журнала — для отладки и тестов, использующих единый тип {@link AuditEntry}. */
    public AuditLog audit() {
        return audit;
    }
}
