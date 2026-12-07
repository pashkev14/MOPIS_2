package ru.etu.mopis.type;

import java.util.Optional;

/**
 * Часть группы строгой композиции: имя, класс объектов-частей и границы количества.
 *
 * <p>Границы {@code quantityMin}/{@code quantityMax} описывают допустимую комплектность
 * и проверяются предикатом {@code in_range} по группе, а не при загрузке. Флаг
 * {@code required} требует наличия хотя бы одной части уже при загрузке.</p>
 */
public record CompositionPart(String id,
                              String title,
                              String classId,
                              int quantityMin,
                              int quantityMax,
                              boolean required,
                              boolean allowSubclasses) {

    public CompositionPart {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("не задан id части композиции");
        }
        if (classId == null || classId.isBlank()) {
            throw new IllegalArgumentException("не задан класс части композиции: " + id);
        }
        if (quantityMin < 0 || quantityMax < quantityMin) {
            throw new IllegalArgumentException("некорректные границы количества части '" + id
                    + "': " + quantityMin + ".." + quantityMax);
        }
    }

    public Optional<String> titleOptional() {
        return Optional.ofNullable(title);
    }

    @Override
    public String toString() {
        return "Part[" + id + ":" + classId + " " + quantityMin + ".." + quantityMax + "]";
    }
}
