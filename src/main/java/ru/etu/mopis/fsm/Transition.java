package ru.etu.mopis.fsm;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import ru.etu.mopis.expr.Always;
import ru.etu.mopis.expr.Expression;
import ru.etu.mopis.user.User;

/**
 * Переход шаблона по пользовательскому действию: исходное состояние, действие,
 * целевое состояние, необязательные роли перехода (сужение ролей состояния),
 * условие в ДНФ, исходящие события и обновления замеров.
 *
 * <p>Если {@link #roles()} пуст, действуют роли состояния (поведение 3-1-2).</p>
 */
public final class Transition extends TransitionRule {

    private final String actionId;
    private final Set<String> roles;

    public Transition(String sourceId, String actionId, String targetId, Expression condition) {
        this(sourceId, actionId, targetId, null, condition, List.of(), List.of());
    }

    public Transition(String sourceId, String actionId, String targetId, Expression condition,
                      List<EmitSpec> emissions) {
        this(sourceId, actionId, targetId, null, condition, emissions, List.of());
    }

    public Transition(String sourceId,
                      String actionId,
                      String targetId,
                      Collection<String> roles,
                      Expression condition,
                      List<EmitSpec> emissions,
                      List<UpdateSpec> updates) {
        super(sourceId, targetId, condition == null ? new Always() : condition, emissions, updates);
        this.actionId = actionId;
        this.roles = roles == null
                ? Set.of()
                : Collections.unmodifiableSet(new LinkedHashSet<>(roles));
    }

    public String actionId() {
        return actionId;
    }

    /** Роли перехода; пустой набор означает «действуют роли состояния». */
    public Set<String> roles() {
        return roles;
    }

    public boolean hasRoles() {
        return !roles.isEmpty();
    }

    /**
     * Действующие роли перехода: собственные роли, если заданы, иначе роли состояния.
     */
    public Set<String> effectiveRoles(State state) {
        return hasRoles() ? roles : (state == null ? Set.of() : state.roles());
    }

    /** Достаточно одной роли из действующего набора. */
    public boolean allows(User user, State state) {
        return user != null && user.hasAnyRole(effectiveRoles(state));
    }

    public Optional<String> rolesDescription(State state) {
        return Optional.of(String.join(", ", effectiveRoles(state)));
    }

    @Override
    public String toString() {
        return sourceId() + " --" + actionId + "--> " + targetId() + " if " + condition()
                + (hasRoles() ? " roles " + roles : "")
                + (emissions().isEmpty() ? "" : " emit " + emissions())
                + (updates().isEmpty() ? "" : " update " + updates());
    }
}
