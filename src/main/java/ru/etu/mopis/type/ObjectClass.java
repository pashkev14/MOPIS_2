package ru.etu.mopis.type;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Описание класса объектов. Владеет только собственными объявлениями параметров
 * и групп композиции: унаследованные остаются у родителя, действующий набор
 * собирает {@link ClassRegistry}.
 */
public final class ObjectClass {

    private final String id;
    private final String title;
    private final String parentId;
    private final Map<String, Param> ownParams;
    private final Map<String, CompositionGroup> ownComposition;

    public ObjectClass(String id, String title, String parentId, Map<String, Param> ownParams) {
        this(id, title, parentId, ownParams, Map.of());
    }

    public ObjectClass(String id,
                       String title,
                       String parentId,
                       Map<String, Param> ownParams,
                       Map<String, CompositionGroup> ownComposition) {
        this.id = id;
        this.title = title;
        this.parentId = parentId;
        this.ownParams = Collections.unmodifiableMap(new LinkedHashMap<>(ownParams));
        this.ownComposition = Collections.unmodifiableMap(new LinkedHashMap<>(
                ownComposition == null ? Map.of() : ownComposition));
    }

    public String id() {
        return id;
    }

    public String title() {
        return title;
    }

    public Optional<String> parentId() {
        return Optional.ofNullable(parentId);
    }

    /** Собственные параметры класса в порядке объявления. */
    public Map<String, Param> ownParams() {
        return ownParams;
    }

    public Optional<Param> ownParam(String paramId) {
        return Optional.ofNullable(ownParams.get(paramId));
    }

    /** Собственные группы композиции класса в порядке объявления. */
    public Map<String, CompositionGroup> ownComposition() {
        return ownComposition;
    }

    public Optional<CompositionGroup> ownCompositionGroup(String groupId) {
        return Optional.ofNullable(ownComposition.get(groupId));
    }

    @Override
    public String toString() {
        return "ObjectClass[" + id + "]";
    }
}
