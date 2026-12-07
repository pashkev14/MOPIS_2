package ru.etu.mopis.type;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Группа строгой композиции класса: имя (адресат {@code emit.to}/{@code source} и источник
 * предикатов), имя обратной ссылки у частей и типизированные части.
 *
 * <p>Группа объявляется только в описании класса и наследуется подклассами; в объекте
 * задаётся лишь фактический состав «группа → часть → список id».</p>
 */
public record CompositionGroup(String id,
                               String title,
                               String ownerReference,
                               Map<String, CompositionPart> parts) {

    public CompositionGroup {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("не задан id группы композиции");
        }
        if (ownerReference == null || ownerReference.isBlank()) {
            throw new IllegalArgumentException("не задана обратная ссылка группы '" + id + "'");
        }
        Map<String, CompositionPart> copy = new LinkedHashMap<>();
        if (parts != null) {
            copy.putAll(parts);
        }
        parts = Collections.unmodifiableMap(copy);
    }

    public CompositionPart requirePart(String partId) {
        CompositionPart part = parts.get(partId);
        if (part == null) {
            throw new IllegalArgumentException("неизвестная часть '" + partId + "' группы '" + id + "'");
        }
        return part;
    }

    @Override
    public String toString() {
        return "Group[" + id + ":" + parts.keySet() + "]";
    }
}
