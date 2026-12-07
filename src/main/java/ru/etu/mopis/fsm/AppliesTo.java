package ru.etu.mopis.fsm;

import ru.etu.mopis.error.ConfigurationException;

/**
 * Область действия шаблона процесса: только точный класс ({@code exact}, поведение
 * 3-1-2 по умолчанию) или также его наследники ({@code subclasses}).
 */
public enum AppliesTo {

    EXACT("exact"),
    SUBCLASSES("subclasses");

    private final String wireName;

    AppliesTo(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    public static AppliesTo fromWire(String raw) {
        if (raw == null || raw.isBlank()) {
            return EXACT;
        }
        String normalized = raw.trim().toLowerCase(java.util.Locale.ROOT);
        for (AppliesTo value : values()) {
            if (value.wireName.equals(normalized)) {
                return value;
            }
        }
        throw new ConfigurationException("неизвестное значение applies_to: " + raw
                + " (допустимо: exact, subclasses)");
    }
}
