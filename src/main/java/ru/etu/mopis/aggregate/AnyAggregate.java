package ru.etu.mopis.aggregate;

import java.util.List;

/**
 * Стратегия {@code any}: проверку прошёл хотя бы один процесс по связи.
 */
public final class AnyAggregate implements Aggregate {

    @Override
    public String name() {
        return "any";
    }

    @Override
    public boolean combine(List<Boolean> results) {
        for (Boolean result : results) {
            if (Boolean.TRUE.equals(result)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String toString() {
        return "any";
    }
}
