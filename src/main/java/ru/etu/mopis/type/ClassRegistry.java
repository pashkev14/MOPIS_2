package ru.etu.mopis.type;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import ru.etu.mopis.error.ConfigurationException;

/**
 * Реестр описаний классов и единственное место, где вычисляется наследование параметров
 * и групп строгой композиции.
 *
 * <p>Действующий набор параметров класса = параметры родителя (рекурсивно, с сохранением
 * порядка объявления) + собственные параметры. Собственный параметр с тем же {@code id}
 * полностью заменяет унаследованный, но обязан сохранить его тип — иначе
 * {@link ConfigurationException} при загрузке.</p>
 *
 * <p>Действующие группы композиции разрешаются так же: группа подкласса с тем же {@code id}
 * целиком заменяет унаследованную. Имена групп, частей и обратных ссылок не должны
 * пересекаться с именами параметров и между собой.</p>
 */
public final class ClassRegistry {

    private final Map<String, ObjectClass> classes;
    private final Map<String, Map<String, Param>> effectiveParams;
    private final Map<String, Map<String, CompositionGroup>> effectiveComposition;

    public ClassRegistry(Map<String, ObjectClass> classes) {
        this.classes = Collections.unmodifiableMap(new LinkedHashMap<>(classes));
        this.effectiveParams = resolveAll(this.classes);
        this.effectiveComposition = resolveComposition(this.classes, this.effectiveParams);
    }

    public ObjectClass require(String classId) {
        ObjectClass objectClass = classes.get(classId);
        if (objectClass == null) {
            throw new ConfigurationException("неизвестный класс: " + classId);
        }
        return objectClass;
    }

    public Optional<ObjectClass> find(String classId) {
        return Optional.ofNullable(classes.get(classId));
    }

    public Set<String> ids() {
        return classes.keySet();
    }

    /** Действующие параметры класса с учётом наследования, в порядке объявления. */
    public Map<String, Param> params(String classId) {
        Map<String, Param> params = effectiveParams.get(classId);
        if (params == null) {
            throw new ConfigurationException("неизвестный класс: " + classId);
        }
        return params;
    }

    public Optional<Param> param(String classId, String paramId) {
        return Optional.ofNullable(params(classId).get(paramId));
    }

    /** Действующие группы композиции класса с учётом наследования, в порядке объявления. */
    public Map<String, CompositionGroup> composition(String classId) {
        Map<String, CompositionGroup> groups = effectiveComposition.get(classId);
        if (groups == null) {
            throw new ConfigurationException("неизвестный класс: " + classId);
        }
        return groups;
    }

    public Optional<CompositionGroup> compositionGroup(String classId, String groupId) {
        return Optional.ofNullable(composition(classId).get(groupId));
    }

    /** Есть ли у класса (с учётом наследования) хотя бы одна группа композиции. */
    public boolean hasComposition(String classId) {
        return !composition(classId).isEmpty();
    }

    /** Все имена, занятые композицией у класса: группы, части и обратные ссылки. */
    public Set<String> compositionNames(String classId) {
        Set<String> names = new LinkedHashSet<>();
        for (CompositionGroup group : composition(classId).values()) {
            names.add(group.id());
            names.add(group.ownerReference());
            names.addAll(group.parts().keySet());
        }
        return names;
    }

    /**
     * Проверка принадлежности классу: совпадение или подкласс (рефлексивно).
     */
    public boolean isInstanceOf(String classId, String targetClassId) {
        if (classId == null || targetClassId == null) {
            return false;
        }
        if (!classes.containsKey(targetClassId)) {
            throw new ConfigurationException("неизвестный класс: " + targetClassId);
        }
        String current = classId;
        Set<String> guard = new LinkedHashSet<>();
        while (current != null && guard.add(current)) {
            if (current.equals(targetClassId)) {
                return true;
            }
            ObjectClass objectClass = classes.get(current);
            if (objectClass == null) {
                return false;
            }
            current = objectClass.parentId().orElse(null);
        }
        return false;
    }

    /** Строгий подкласс (без рефлексивности). */
    public boolean isSubclass(String classId, String targetClassId) {
        if (classId == null || targetClassId == null || classId.equals(targetClassId)) {
            return false;
        }
        return isInstanceOf(classId, targetClassId);
    }

    /** Цепочка классов от самого класса вверх по {@code parent} (включая сам класс). */
    public List<String> ancestry(String classId) {
        List<String> chain = new ArrayList<>();
        String current = classId;
        Set<String> guard = new LinkedHashSet<>();
        while (current != null && guard.add(current)) {
            require(current);
            chain.add(current);
            current = classes.get(current).parentId().orElse(null);
        }
        return chain;
    }

    private static Map<String, Map<String, Param>> resolveAll(Map<String, ObjectClass> classes) {
        Map<String, Map<String, Param>> resolved = new LinkedHashMap<>();
        for (String classId : classes.keySet()) {
            resolve(classId, classes, resolved, new LinkedHashSet<>());
        }
        return Collections.unmodifiableMap(resolved);
    }

    private static Map<String, Param> resolve(String classId,
                                              Map<String, ObjectClass> classes,
                                              Map<String, Map<String, Param>> resolved,
                                              Set<String> path) {
        Map<String, Param> cached = resolved.get(classId);
        if (cached != null) {
            return cached;
        }
        ObjectClass objectClass = classes.get(classId);
        if (objectClass == null) {
            throw new ConfigurationException("неизвестный класс: " + classId);
        }
        if (!path.add(classId)) {
            throw new ConfigurationException("циклическое наследование классов: " + String.join(" -> ", path));
        }

        Map<String, Param> params = new LinkedHashMap<>();
        Optional<String> parentId = objectClass.parentId();
        if (parentId.isPresent()) {
            String parent = parentId.get();
            if (parent.equals(classId)) {
                throw new ConfigurationException("класс '" + classId + "' не может наследовать сам себя");
            }
            Map<String, Param> parentParams = resolve(parent, classes, resolved, path);
            params.putAll(parentParams);
            for (Param own : objectClass.ownParams().values()) {
                Param inherited = parentParams.get(own.id());
                if (inherited != null && inherited.type() != own.type()) {
                    throw new ConfigurationException("параметр '" + own.id() + "' класса '" + classId
                            + "' переопределён с другим типом: " + inherited.type().wireName()
                            + " -> " + own.type().wireName());
                }
            }
        }
        for (Param own : objectClass.ownParams().values()) {
            // Переопределение полностью заменяет описание, но сохраняет позицию объявления родителя.
            params.put(own.id(), own);
        }

        path.remove(classId);
        Map<String, Param> frozen = Collections.unmodifiableMap(params);
        resolved.put(classId, frozen);
        return frozen;
    }

    private static Map<String, Map<String, CompositionGroup>> resolveComposition(
            Map<String, ObjectClass> classes,
            Map<String, Map<String, Param>> params) {
        Map<String, Map<String, CompositionGroup>> resolved = new LinkedHashMap<>();
        for (String classId : classes.keySet()) {
            resolveComposition(classId, classes, params, resolved, new LinkedHashSet<>());
        }
        return Collections.unmodifiableMap(resolved);
    }

    private static Map<String, CompositionGroup> resolveComposition(
            String classId,
            Map<String, ObjectClass> classes,
            Map<String, Map<String, Param>> params,
            Map<String, Map<String, CompositionGroup>> resolved,
            Set<String> path) {
        Map<String, CompositionGroup> cached = resolved.get(classId);
        if (cached != null) {
            return cached;
        }
        ObjectClass objectClass = classes.get(classId);
        if (objectClass == null) {
            throw new ConfigurationException("неизвестный класс: " + classId);
        }
        if (!path.add(classId)) {
            throw new ConfigurationException("циклическое наследование классов: " + String.join(" -> ", path));
        }

        Map<String, CompositionGroup> groups = new LinkedHashMap<>();
        objectClass.parentId().ifPresent(parent ->
                groups.putAll(resolveComposition(parent, classes, params, resolved, path)));
        for (CompositionGroup own : objectClass.ownComposition().values()) {
            groups.put(own.id(), own);
        }

        validateNames(classId, groups, params.getOrDefault(classId, Map.of()));

        path.remove(classId);
        Map<String, CompositionGroup> frozen = Collections.unmodifiableMap(groups);
        resolved.put(classId, frozen);
        return frozen;
    }

    private static void validateNames(String classId,
                                      Map<String, CompositionGroup> groups,
                                      Map<String, Param> params) {
        Set<String> occupied = new LinkedHashSet<>(params.keySet());
        for (CompositionGroup group : groups.values()) {
            requireFree(occupied, group.id(), classId, "группа композиции");
            requireFree(occupied, group.ownerReference(), classId, "обратная ссылка композиции");
            for (CompositionPart part : group.parts().values()) {
                requireFree(occupied, part.id(), classId, "часть композиции");
            }
        }
    }

    private static void requireFree(Set<String> occupied, String name, String classId, String what) {
        if (!occupied.add(name)) {
            throw new ConfigurationException("composition_name_conflict: класс '" + classId + "': имя '" + name
                    + "' (" + what + ") пересекается с параметром, группой или частью композиции");
        }
    }
}
