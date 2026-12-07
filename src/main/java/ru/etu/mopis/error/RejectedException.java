package ru.etu.mopis.error;

/**
 * Отказ: команда недопустима, состояние процесса не изменяется.
 */
public class RejectedException extends CommandException {

    public RejectedException(String reason) {
        super(CommandOutcome.REJECTED, null, reason);
    }

    public RejectedException(String reasonCode, String reason) {
        super(CommandOutcome.REJECTED, reasonCode, reason);
    }
}
