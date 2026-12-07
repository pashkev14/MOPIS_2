package ru.etu.mopis.fsm;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import ru.etu.mopis.error.ConfigurationException;
import ru.etu.mopis.type.ClassRegistry;

/**
 * Каталог шаблонов процессов и единственное место, где живёт правило разрешения
 * шаблона для класса объекта (механизм «общий шаблон для наследников»).
 *
 * <p>Не более одного шаблона на класс. Для объекта шаблон ищется от его класса вверх
 * по {@code parent}: на первом уровне, где есть шаблон с {@code class = уровень} и при
 * {@code уровень = класс объекта} или {@code applies_to = subclasses}, поиск
 * останавливается. Два шаблона на один класс — ошибка конфигурации.</p>
 *
 * <p>{@link #forClass(String)} сохраняет поведение 3-1-2 — только точное совпадение;
 * отсутствие шаблона у класса не является ошибкой загрузки (процесс просто не запустить).</p>
 */
public final class TemplateCatalog {

    private final Map<String, StateMachine> byClass = new LinkedHashMap<>();
    private final ClassRegistry classes;

    public TemplateCatalog() {
        this(null);
    }

    public TemplateCatalog(ClassRegistry classes) {
        this.classes = classes;
    }

    public TemplateCatalog(ClassRegistry classes, Map<String, StateMachine> byClass) {
        this(classes);
        byClass.values().forEach(this::register);
    }

    public void register(StateMachine machine) {
        if (classes != null && classes.find(machine.classId()).isEmpty()) {
            throw new ConfigurationException("template_class_unknown: шаблон '" + machine.processId()
                    + "' ссылается на неизвестный класс: " + machine.classId());
        }
        StateMachine previous = byClass.putIfAbsent(machine.classId(), machine);
        if (previous != null) {
            throw new ConfigurationException("template_duplicate: более одного шаблона процесса для класса " + machine.classId()
                    + ": '" + previous.processId() + "' и '" + machine.processId() + "'");
        }
    }

    /** Только точное совпадение класса: поведение 3-1-2. */
    public Optional<StateMachine> forClass(String classId) {
        return Optional.ofNullable(byClass.get(classId));
    }

    /**
     * Разрешение шаблона для класса объекта: ближайший класс вверх по {@code parent},
     * у которого есть подходящий шаблон ({@code exact} для себя или {@code subclasses}
     * для предка).
     */
    public Optional<StateMachine> resolve(String classId) {
        if (classId == null) {
            return Optional.empty();
        }
        List<String> chain = classes != null
                ? classes.ancestry(classId)
                : List.of(classId);
        for (String level : chain) {
            StateMachine machine = byClass.get(level);
            if (machine == null) {
                continue;
            }
            if (level.equals(classId) || machine.appliesTo() == AppliesTo.SUBCLASSES) {
                return Optional.of(machine);
            }
        }
        return Optional.empty();
    }

    public StateMachine requireForClass(String classId) {
        return resolve(classId).orElseThrow(() -> new ConfigurationException(
                "нет шаблона процесса для класса " + classId));
    }

    public Map<String, StateMachine> all() {
        return Collections.unmodifiableMap(byClass);
    }
}
