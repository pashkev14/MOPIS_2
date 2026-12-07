package ru.etu.mopis.fsm;

/**
 * Экземпляр процесса — единственный носитель изменяемого состояния процесса:
 * текущее состояние и идентификатор последнего успешного пользовательского действия.
 */
public final class ProcessInstance {

    private final String objectId;
    private final String classId;
    private final String processId;
    private String stateId;
    private String lastActionId;

    public ProcessInstance(String objectId, String classId, String processId, String stateId) {
        this(objectId, classId, processId, stateId, null);
    }

    public ProcessInstance(String objectId, String classId, String processId,
                           String stateId, String lastActionId) {
        this.objectId = objectId;
        this.classId = classId;
        this.processId = processId;
        this.stateId = stateId;
        this.lastActionId = lastActionId;
    }

    public String objectId() {
        return objectId;
    }

    public String classId() {
        return classId;
    }

    public String processId() {
        return processId;
    }

    public String stateId() {
        return stateId;
    }

    /** Идентификатор последнего успешного пользовательского действия или {@code null}. */
    public String lastActionId() {
        return lastActionId;
    }

    /** Единственная мутация состояния процесса (совместимость 3-1-1, без изменения решения). */
    public void moveTo(String stateId) {
        this.stateId = stateId;
    }

    /** Успешное пользовательское действие: меняются и состояние, и принятое решение. */
    public void applyUserAction(String targetStateId, String actionId) {
        this.stateId = targetStateId;
        this.lastActionId = actionId;
    }

    /** Успешная обработка события: меняется только состояние, решение сохраняется. */
    public void applyEvent(String targetStateId) {
        this.stateId = targetStateId;
    }

    @Override
    public String toString() {
        return "ProcessInstance[" + objectId + "@" + processId + ":" + stateId
                + ", lastAction=" + lastActionId + "]";
    }
}
