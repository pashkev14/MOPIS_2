package ru.etu.mopis.fsm;

import ru.etu.mopis.expr.EvalContext;
import ru.etu.mopis.expr.Expression;
import ru.etu.mopis.type.Obj;

import java.util.List;

/**
 * Общий контракт двух видов переходов: исходное состояние, целевое состояние,
 * условие в ДНФ, список исходящих событий {@code emit} и объявления обновления
 * технических замеров {@code update}.
 *
 * <p>Условие компилируется один раз при загрузке; при команде только вычисляется.
 * Переход ничего не пишет в объект сам: проверку входов и применение обновлений
 * выполняет движок отдельным шагом конвейера.</p>
 */
public abstract sealed class TransitionRule permits Transition, EventTransition {

    private final String sourceId;
    private final String targetId;
    private final Expression condition;
    private final List<EmitSpec> emissions;
    private final List<UpdateSpec> updates;

    protected TransitionRule(String sourceId,
                             String targetId,
                             Expression condition,
                             List<EmitSpec> emissions,
                             List<UpdateSpec> updates) {
        this.sourceId = sourceId;
        this.targetId = targetId;
        this.condition = condition;
        this.emissions = emissions == null ? List.of() : List.copyOf(emissions);
        this.updates = updates == null ? List.of() : List.copyOf(updates);
    }

    public String sourceId() {
        return sourceId;
    }

    public String targetId() {
        return targetId;
    }

    public Expression condition() {
        return condition;
    }

    public List<EmitSpec> emissions() {
        return emissions;
    }

    /** Что и из чего обновить в объекте при успешном переходе. */
    public List<UpdateSpec> updates() {
        return updates;
    }

    public boolean isApplicable(Obj obj, EvalContext ctx) {
        return condition.eval(obj, ctx);
    }
}
