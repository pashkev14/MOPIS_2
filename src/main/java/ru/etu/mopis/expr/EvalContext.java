package ru.etu.mopis.expr;

import ru.etu.mopis.type.ClassRegistry;
import ru.etu.mopis.type.ObjectRepository;

/**
 * Контекст вычисления предиката: доступ к описаниям классов (действующие параметры
 * после наследования), готовым объектам и снимкам запущенных процессов.
 *
 * <p>Конструктор из двух аргументов сохранён ради совместимости 3-1-1: при нём
 * поиск процессов пуст и все предикаты связей ложны.</p>
 */
public final class EvalContext {

    private final ClassRegistry classes;
    private final ObjectRepository objects;
    private final ProcessLookup processes;

    public EvalContext(ClassRegistry classes, ObjectRepository objects) {
        this(classes, objects, ProcessLookup.NONE);
    }

    public EvalContext(ClassRegistry classes, ObjectRepository objects, ProcessLookup processes) {
        this.classes = classes;
        this.objects = objects;
        this.processes = processes == null ? ProcessLookup.NONE : processes;
    }

    public ClassRegistry classes() {
        return classes;
    }

    public ObjectRepository objects() {
        return objects;
    }

    public ProcessLookup processes() {
        return processes;
    }
}
