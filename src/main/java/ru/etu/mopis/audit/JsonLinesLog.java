package ru.etu.mopis.audit;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Журнал JSONL: один JSON-объект на строку. Файл открывается в режиме перезаписи
 * при старте приложения и пишется с {@code flush()} после каждой записи.
 *
 * <p>Поддерживаются два формата:</p>
 * <ul>
 *   <li><b>компактный</b> (по умолчанию) — формат 3-1-1/3-1-2: семь прежних полей команды,
 *       затем {@code entry_type}, {@code command_id}, {@code emitted_events}; используется
 *       существующими проверками совместимости;</li>
 *   <li><b>расширенный</b> ({@code extended = true}) — полный формат {@code spec.md} §6.2:
 *       дополнительно {@code reason_code}, {@code user_roles}, {@code object_class},
 *       {@code process}, {@code last_action_before/after}, {@code changes}, {@code metadata},
 *       а у события — те же поля, применимые к доставке.</li>
 * </ul>
 *
 * <p>Расширенные поля выводятся после прежних, поэтому порядок и имена обязательных полей
 * 3-1-1 не меняются.</p>
 */
public final class JsonLinesLog implements AuditLog, AutoCloseable {

    private final Path path;
    private final ObjectMapper mapper;
    private final Writer writer;
    private final boolean extended;
    private long seq;

    public JsonLinesLog(Path path, ObjectMapper mapper) {
        this(path, mapper, false);
    }

    public JsonLinesLog(Path path, ObjectMapper mapper, boolean extended) {
        this.path = path;
        this.mapper = mapper;
        this.extended = extended;
        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            this.writer = new BufferedWriter(Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING));
        } catch (IOException e) {
            throw new IllegalStateException("не удалось открыть журнал " + path, e);
        }
    }

    @Override
    public void write(AuditEntry entry) {
        try {
            String json;
            try (java.io.StringWriter buffer = new java.io.StringWriter()) {
                // ORDER_MAP_ENTRIES_BY_KEYS отключён: порядок полей задаётся кодом ниже.
                try (JsonGenerator generator = mapper.getFactory().createGenerator(buffer)) {
                    if (entry instanceof CommandEntry command) {
                        writeCommand(generator, command);
                    } else if (entry instanceof EventEntry event) {
                        writeEvent(generator, event);
                    } else {
                        throw new IllegalStateException("неизвестный вид записи журнала: " + entry);
                    }
                }
                json = buffer.toString();
            }
            writer.write(json);
            writer.write('\n');
            writer.flush();
        } catch (IOException e) {
            throw new IllegalStateException("не удалось записать запись журнала в " + path, e);
        }
    }

    private void writeCommand(JsonGenerator generator, CommandEntry entry) throws IOException {
        generator.writeStartObject();
        writeEnvelopePrefix(generator, EntryType.COMMAND);

        generator.writeFieldName("command");
        generator.writeStartObject();
        generator.writeStringField("type", entry.commandType());
        generator.writeStringField("user", entry.userId());
        generator.writeStringField("object", entry.objectId());
        if ("action".equals(entry.commandType())) {
            generator.writeStringField("action", entry.actionId());
        }
        if (!entry.inputs().isEmpty()) {
            writeObject(generator, "inputs", entry.inputs());
        }
        if (!entry.meta().isEmpty()) {
            writeObject(generator, "meta", entry.meta());
        }
        generator.writeEndObject();

        // Семь полей 3-1-1 сохранены по именам и порядку.
        generator.writeStringField("user", entry.userId());
        generator.writeStringField("object", entry.objectId());
        generator.writeStringField("state_before", entry.stateBefore());
        generator.writeStringField("state_after", entry.stateAfter());
        generator.writeStringField("result", entry.result() == null ? null : entry.result().wireName());
        generator.writeStringField("reason", entry.reason());

        // Новые поля 3-1-2 добавлены в конец записи.
        generator.writeStringField("entry_type", EntryType.COMMAND.wireName());
        generator.writeStringField("command_id", entry.commandId());
        writeStringArray(generator, "emitted_events", entry.emittedEventIds());

        if (extended) {
            generator.writeStringField("reason_code", entry.reasonCode());
            writeStringArray(generator, "user_roles", entry.userRoles());
            generator.writeStringField("object_class", entry.objectClass());
            generator.writeStringField("process", entry.process());
            generator.writeStringField("last_action_before", entry.lastActionBefore());
            generator.writeStringField("last_action_after", entry.lastActionAfter());
            writeChanges(generator, entry.changes());
            writeObject(generator, "metadata", entry.metadata());
        }

        generator.writeEndObject();
    }

    private void writeEvent(JsonGenerator generator, EventEntry entry) throws IOException {
        generator.writeStartObject();
        writeEnvelopePrefix(generator, EntryType.COMMAND);

        generator.writeStringField("entry_type", EntryType.EVENT.wireName());
        generator.writeStringField("event", entry.eventName());
        generator.writeStringField("event_id", entry.eventId());
        generator.writeStringField("command_id", entry.commandId());
        generator.writeStringField("caused_by_event", entry.causedByEventId());
        generator.writeStringField("source", entry.sourceObjectId());
        generator.writeStringField("recipient", entry.recipientObjectId());
        generator.writeStringField("state_before", entry.stateBefore());
        generator.writeStringField("state_after", entry.stateAfter());
        generator.writeStringField("result", entry.result() == null ? null : entry.result().wireName());
        generator.writeStringField("reason", entry.reason());
        writeStringArray(generator, "emitted_events", entry.emittedEventIds());

        if (extended) {
            generator.writeStringField("reason_code", entry.reasonCode());
            generator.writeStringField("object_class", entry.objectClass());
            generator.writeStringField("process", entry.process());
            generator.writeStringField("last_action_before", entry.lastActionBefore());
            generator.writeStringField("last_action_after", entry.lastActionAfter());
            writeChanges(generator, entry.changes());
        }

        generator.writeEndObject();
    }

    /** В расширенном формате запись начинается с {@code seq}, {@code ts} и {@code kind}. */
    private void writeEnvelopePrefix(JsonGenerator generator, EntryType kind) throws IOException {
        if (!extended) {
            return;
        }
        seq++;
        generator.writeNumberField("seq", seq);
        generator.writeStringField("ts", java.time.Instant.now().toString());
        generator.writeStringField("kind", kind.wireName());
    }

    private static void writeChanges(JsonGenerator generator, List<ParamChange> changes)
            throws IOException {
        generator.writeFieldName("changes");
        generator.writeStartArray();
        for (ParamChange change : changes) {
            generator.writeStartObject();
            generator.writeStringField("parameter", change.parameter());
            generator.writeFieldName("before");
            writeScalar(generator, change.before());
            generator.writeFieldName("after");
            writeScalar(generator, change.after());
            generator.writeEndObject();
        }
        generator.writeEndArray();
    }

    private static void writeObject(JsonGenerator generator, String field, Map<String, Object> values)
            throws IOException {
        generator.writeFieldName(field);
        if (values == null) {
            generator.writeNull();
            return;
        }
        generator.writeStartObject();
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            generator.writeFieldName(entry.getKey());
            writeScalar(generator, entry.getValue());
        }
        generator.writeEndObject();
    }

    private static void writeScalar(JsonGenerator generator, Object value) throws IOException {
        if (value == null) {
            generator.writeNull();
        } else if (value instanceof Boolean bool) {
            generator.writeBoolean(bool);
        } else if (value instanceof BigDecimal decimal) {
            generator.writeNumber(decimal);
        } else if (value instanceof Integer || value instanceof Long
                || value instanceof Short || value instanceof Byte) {
            generator.writeNumber(((Number) value).longValue());
        } else if (value instanceof Number number) {
            generator.writeNumber(number.toString());
        } else {
            generator.writeString(String.valueOf(value));
        }
    }

    private static void writeStringArray(JsonGenerator generator, String field, Iterable<String> values)
            throws IOException {
        generator.writeFieldName(field);
        generator.writeStartArray();
        if (values != null) {
            for (String value : values) {
                generator.writeString(value);
            }
        }
        generator.writeEndArray();
    }

    public Path path() {
        return path;
    }

    @Override
    public void close() {
        try {
            writer.close();
        } catch (IOException ignored) {
            // Закрытие журнала не должно влиять на результат команд.
        }
    }
}
