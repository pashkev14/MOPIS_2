package ru.etu.mopis.expr;

import java.util.Optional;

/**
 * Поиск запущенных процессов для интерпретатора условий. Движок реализует этот
 * интерфейс, поэтому выражения не имеют доступа к мутациям.
 */
@FunctionalInterface
public interface ProcessLookup {

    /** Снимок процесса над объектом или пусто, если процесс не запущен. */
    Optional<ProcessSnapshot> snapshot(String objectId);

    /** Пустой поиск: все предикаты связей ложны (конструктор 3-1-1). */
    ProcessLookup NONE = objectId -> Optional.empty();
}
