package ru.etu.mopis.fsm;

/**
 * Объявление обновления параметра на переходе: какой параметр обновить и откуда взять
 * значение — из входов команды ({@code input}) или из константы ({@code value}, только
 * для событийных переходов, у которых нет входов).
 */
public record UpdateSpec(String parameter, String input, Object constValue) {

    public static UpdateSpec fromInput(String parameter, String input) {
        return new UpdateSpec(parameter, input, null);
    }

    public static UpdateSpec fromValue(String parameter, Object value) {
        return new UpdateSpec(parameter, null, value);
    }

    public boolean fromInput() {
        return input != null;
    }

    @Override
    public String toString() {
        return "Update[" + parameter + " <- " + (fromInput() ? "input:" + input : "value:" + constValue) + "]";
    }
}
