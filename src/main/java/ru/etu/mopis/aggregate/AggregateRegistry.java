package ru.etu.mopis.aggregate;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import ru.etu.mopis.error.ConfigurationException;

/**
 * Словарь «имя → стратегия агрегирования». Выбор выполняется только по полю
 * {@code aggregate} из конфигурации; неизвестное имя — ошибка загрузки.
 */
public final class AggregateRegistry {

    private final Map<String, Aggregate> byName;

    public AggregateRegistry() {
        this.byName = new LinkedHashMap<>();
    }

    /** Стандартный набор: {@code all} и {@code any}. */
    public static AggregateRegistry standard() {
        AggregateRegistry registry = new AggregateRegistry();
        registry.register(new AllAggregate());
        registry.register(new AnyAggregate());
        return registry;
    }

    public void register(Aggregate aggregate) {
        byName.put(aggregate.name(), aggregate);
    }

    public Aggregate require(String name) {
        Aggregate aggregate = name == null ? null : byName.get(name);
        if (aggregate == null) {
            throw new ConfigurationException("неизвестный агрегатор: " + name
                    + " (доступны: " + String.join(", ", names()) + ")");
        }
        return aggregate;
    }

    public Set<String> names() {
        return Collections.unmodifiableSet(byName.keySet());
    }

    public Map<String, Aggregate> all() {
        return Collections.unmodifiableMap(byName);
    }
}
