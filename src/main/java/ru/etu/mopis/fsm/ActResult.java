package ru.etu.mopis.fsm;

import java.util.List;
import java.util.Map;

import ru.etu.mopis.audit.MapCopy;
import ru.etu.mopis.audit.ParamChange;
import ru.etu.mopis.event.EventDelivery;

/**
 * Внутренний результат {@link ProcessEngine#act}: состояние до/после, принятое решение,
 * изменения технических замеров, журнальные метаданные команды, идентификаторы созданных
 * сообщений и все попытки доставки, порождённые командой.
 */
public record ActResult(String stateBefore,
                        String stateAfter,
                        String lastActionId,
                        List<String> emittedEventIds,
                        List<EventDelivery> deliveries,
                        List<ParamChange> changes,
                        Map<String, Object> metadata) {

    public ActResult {
        emittedEventIds = emittedEventIds == null ? List.of() : List.copyOf(emittedEventIds);
        deliveries = deliveries == null ? List.of() : List.copyOf(deliveries);
        changes = changes == null ? List.of() : List.copyOf(changes);
        metadata = metadata == null || metadata.isEmpty() ? null : MapCopy.of(metadata);
    }

    public ActResult(String stateBefore,
                     String stateAfter,
                     String lastActionId,
                     List<String> emittedEventIds,
                     List<EventDelivery> deliveries) {
        this(stateBefore, stateAfter, lastActionId, emittedEventIds, deliveries, List.of(), null);
    }
}
