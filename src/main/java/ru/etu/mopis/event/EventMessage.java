package ru.etu.mopis.event;

/**
 * Внутреннее сообщение о выполненном переходе: имя события, источник, получатель
 * и идентификаторы корреляции.
 *
 * @param messageId        уникальный идентификатор сообщения ({@code evt-...})
 * @param eventName        имя события
 * @param sourceObjectId   объект, чей переход выполнился
 * @param recipientObjectId объект-получатель из связи {@code emit.to}
 * @param commandId        команда, породившая цепочку
 * @param causedByEventId  id родительского события или {@code null}, если порождено командой
 */
public record EventMessage(String messageId,
                           String eventName,
                           String sourceObjectId,
                           String recipientObjectId,
                           String commandId,
                           String causedByEventId) {
}
