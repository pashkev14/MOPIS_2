package ru.etu.mopis.type;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Готовый объект предметной области: ссылка на описание класса, значения параметров
 * и направленные именованные связи с другими объектами.
 *
 * <p>Незаданное значение и явный {@code null} неразличимы: оба означают «значение не задано».</p>
 *
 * <p>Связи хранятся отдельно от параметров: {@code links} — словарь «имя связи → список
 * идентификаторов объектов». Именованные связи, объявленные в конфигурации, после загрузки
 * неизменяемы. Строгая композиция добавляет сюда же имена групп, частей и обратную ссылку
 * владельца: загрузчик строит их сам, поэтому в {@code objects.yaml} связи не дублируются.</p>
 *
 * <p>Значения параметров — единственная изменяемая часть объекта: команда с {@code inputs}
 * обновляет технические замеры атомарно с переходом процесса. История изменений живёт
 * в JSONL-журнале, а не в объекте.</p>
 */
public final class Obj {

    private final String id;
    private final String classId;
    private final Map<String, Object> values;
    private final Map<String, List<String>> links;

    public Obj(String id, String classId, Map<String, Object> values) {
        this(id, classId, values, Map.of());
    }

    public Obj(String id, String classId, Map<String, Object> values, Map<String, List<String>> links) {
        this.id = id;
        this.classId = classId;
        this.values = new LinkedHashMap<>(values);
        this.links = freeze(links);
    }

    public String id() {
        return id;
    }

    public String classId() {
        return classId;
    }

    /** Текущие значения параметров: только для чтения. */
    public Map<String, Object> values() {
        return Collections.unmodifiableMap(values);
    }

    /** Все именованные связи объекта (неизменяемые списки идентификаторов). */
    public Map<String, List<String>> links() {
        return links;
    }

    /**
     * Идентификаторы объектов по имени связи. Отсутствующее имя эквивалентно пустому
     * списку: возвращается неизменяемый пустой список. Имена групп и частей композиции
     * доступны наравне с именованными связями.
     */
    public List<String> targets(String linkName) {
        List<String> targetIds = linkName == null ? null : links.get(linkName);
        return targetIds == null ? List.of() : targetIds;
    }

    /** Есть ли у объекта непустая связь с указанным именем. */
    public boolean hasLink(String linkName) {
        return !targets(linkName).isEmpty();
    }

    /** Значение параметра или {@code null}, если значение не задано. */
    public Object value(String paramId) {
        return values.get(paramId);
    }

    public Optional<Object> valueOptional(String paramId) {
        return Optional.ofNullable(values.get(paramId));
    }

    /**
     * Изменение значения параметра (технического замера). Вызывается ядром только после
     * всех проверок перехода; прежнее значение захватывается до вызова.
     */
    public void setValue(String paramId, Object newValue) {
        values.put(paramId, newValue);
    }

    private static Map<String, List<String>> freeze(Map<String, List<String>> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> frozen = new LinkedHashMap<>();
        source.forEach((name, targets) -> {
            // Дубликаты удаляются с сохранением первого вхождения; null → пустой список.
            Set<String> unique = new LinkedHashSet<>();
            if (targets != null) {
                for (String target : targets) {
                    if (target != null) {
                        unique.add(target);
                    }
                }
            }
            frozen.put(name, List.copyOf(new ArrayList<>(unique)));
        });
        return Collections.unmodifiableMap(frozen);
    }

    @Override
    public String toString() {
        return "Obj[" + id + ":" + classId + "]";
    }
}
