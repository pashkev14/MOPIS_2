package ru.etu.mopis.fsm;

import java.util.List;

import ru.etu.mopis.expr.Always;
import ru.etu.mopis.expr.Expression;
import ru.etu.mopis.type.Obj;

/**
 * Переход шаблона по событию: исходное состояние, имя события, имя связи у получателя
 * с допустимыми отправителями, целевое состояние, необязательное условие, {@code emit}
 * и обновления замеров.
 *
 * <p>Роли не проверяются: переход выполняется не от имени пользователя.</p>
 */
public final class EventTransition extends TransitionRule {

    private final String eventName;
    private final String sourceLinkId;

    public EventTransition(String sourceId, String eventName, String sourceLinkId,
                           String targetId, Expression condition, List<EmitSpec> emissions) {
        this(sourceId, eventName, sourceLinkId, targetId, condition, emissions, List.of());
    }

    public EventTransition(String sourceId, String eventName, String sourceLinkId,
                           String targetId, Expression condition, List<EmitSpec> emissions,
                           List<UpdateSpec> updates) {
        super(sourceId, targetId, condition == null ? new Always() : condition, emissions, updates);
        this.eventName = eventName;
        this.sourceLinkId = sourceLinkId;
    }

    public String eventName() {
        return eventName;
    }

    public String sourceLinkId() {
        return sourceLinkId;
    }

    /**
     * Допустим ли отправитель: в связи {@code sourceLinkId} у объекта-получателя
     * должен присутствовать идентификатор объекта-источника.
     */
    public boolean allowsSender(Obj recipientObj, String sourceObjectId) {
        return recipientObj != null && recipientObj.targets(sourceLinkId).contains(sourceObjectId);
    }

    @Override
    public String toString() {
        return sourceId() + " --on " + eventName + " from " + sourceLinkId + "--> " + targetId()
                + " if " + condition() + (emissions().isEmpty() ? "" : " emit " + emissions());
    }
}
