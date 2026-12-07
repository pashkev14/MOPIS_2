package ru.etu.mopis.fsm;

/**
 * Описание исходящего события перехода: имя события и имя связи у объекта-источника,
 * из которой берутся получатели.
 */
public record EmitSpec(String eventName, String linkName) {
}
