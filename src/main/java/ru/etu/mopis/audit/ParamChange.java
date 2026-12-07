package ru.etu.mopis.audit;

/**
 * Изменение значения параметра объекта в записи журнала: {@code before → after}.
 *
 * <p>Пишется и при {@code before == after} — для полноты аудита. При отказе команды
 * список изменений пуст.</p>
 */
public record ParamChange(String parameter, Object before, Object after) {
}
