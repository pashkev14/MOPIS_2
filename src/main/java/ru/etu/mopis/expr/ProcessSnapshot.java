package ru.etu.mopis.expr;

/**
 * Неизменяемый снимок запущенного процесса: состояние и последнее успешное
 * пользовательское действие. Предикат не может изменить процесс через снимок.
 */
public record ProcessSnapshot(String objectId, String stateId, String lastActionId) {
}
