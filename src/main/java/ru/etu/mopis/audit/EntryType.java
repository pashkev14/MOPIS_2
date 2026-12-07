package ru.etu.mopis.audit;

/**
 * Разновидность записи журнала: пользовательская команда или попытка доставки события.
 */
public enum EntryType {

    COMMAND("command"),
    EVENT("event");

    private final String wireName;

    EntryType(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }
}
