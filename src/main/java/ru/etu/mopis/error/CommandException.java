package ru.etu.mopis.error;

/**
 * Исключение обработки команды: несёт исход, необязательный машиночитаемый код причины
 * и понятное человеку сообщение для журнала.
 */
public class CommandException extends RuntimeException {

    private final CommandOutcome outcome;
    private final String reasonCode;

    public CommandException(CommandOutcome outcome, String reason) {
        this(outcome, null, reason);
    }

    public CommandException(CommandOutcome outcome, String reasonCode, String reason) {
        super(reason);
        this.outcome = outcome;
        this.reasonCode = reasonCode;
    }

    public CommandException(CommandOutcome outcome, String reason, Throwable cause) {
        super(reason, cause);
        this.outcome = outcome;
        this.reasonCode = null;
    }

    public CommandOutcome outcome() {
        return outcome;
    }

    /** Код причины из {@link ReasonCode} или {@code null}, если код не задан. */
    public String reasonCode() {
        return reasonCode;
    }

    public String reason() {
        return getMessage();
    }
}
