package ru.etu.mopis.aggregate;

import java.util.List;

/**
 * Стратегия объединения результатов проверки по связи объекта (паттерн Strategy).
 *
 * <p>Список результатов всегда непуст: пустая связь отсекается предикатом
 * {@code LinkedProcessPredicate} до вызова стратегии, поэтому «вакуумная истинность»
 * здесь не возникает.</p>
 */
public interface Aggregate {

    /** Имя стратегии из конфигурации: {@code all}, {@code any}, ... */
    String name();

    /** Объединение непустого списка результатов. */
    boolean combine(List<Boolean> results);
}
