package ru.etu.mopis.audit;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Неизменяемая копия плоского словаря, <b>допускающая {@code null}-значения</b>.
 *
 * <p>{@link Map#copyOf(Map)} и {@link Map#of()} отвергают {@code null} в ключах и значениях
 * ({@link NullPointerException}), а входы и журнальные метаданные команды приходят из
 * внешнего источника и могут содержать {@code null} (spec §5.3/§3.4: такое значение —
 * отказ {@code invalid_input}, а не сбой обработки). Копия сохраняет порядок ключей и
 * запрещает изменение, поэтому запись журнала остаётся иммутабельной.</p>
 */
public final class MapCopy {

    private MapCopy() {
    }

    /**
     * @param source исходный словарь или {@code null}
     * @return неизменяемая копия с сохранением порядка ключей; пустая карта для {@code null}
     */
    public static Map<String, Object> of(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }
}
