package ru.etu.mopis.aggregate;

import java.util.List;

/**
 * Стратегия {@code all}: проверку прошли все процессы по связи.
 */
public final class AllAggregate implements Aggregate {

    @Override
    public String name() {
        return "all";
    }

    @Override
    public boolean combine(List<Boolean> results) {
        for (Boolean result : results) {
            if (!Boolean.TRUE.equals(result)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String toString() {
        return "all";
    }
}
