package ru.etu.mopis.config;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import ru.etu.mopis.aggregate.AggregateRegistry;
import ru.etu.mopis.error.ConfigurationException;
import ru.etu.mopis.expr.ClassPredicate;
import ru.etu.mopis.expr.Expression;
import ru.etu.mopis.expr.LinkedProcessPredicate;
import ru.etu.mopis.expr.ParamPredicate;
import ru.etu.mopis.fsm.ActionDef;
import ru.etu.mopis.fsm.AppliesTo;
import ru.etu.mopis.fsm.EmitSpec;
import ru.etu.mopis.fsm.EventTransition;
import ru.etu.mopis.fsm.State;
import ru.etu.mopis.fsm.StateMachine;
import ru.etu.mopis.fsm.TemplateCatalog;
import ru.etu.mopis.fsm.Transition;
import ru.etu.mopis.fsm.UpdateSpec;
import ru.etu.mopis.type.ClassRegistry;
import ru.etu.mopis.type.CompositionGroup;
import ru.etu.mopis.type.CompositionPart;
import ru.etu.mopis.type.Obj;
import ru.etu.mopis.type.ObjectClass;
import ru.etu.mopis.type.ObjectRepository;
import ru.etu.mopis.type.Param;
import ru.etu.mopis.type.ParamType;
import ru.etu.mopis.user.User;
import ru.etu.mopis.user.UserDirectory;

/**
 * Загрузчик YAML-конфигурации ({@code classes.yaml}, {@code objects.yaml}, {@code users.yaml},
 * шаблоны процессов {@code process*.yaml}). Ошибки структуры и неизвестные ссылки —
 * {@link ConfigurationException} (fail-fast, понятное сообщение).
 *
 * <p>В Java-коде нет ни одного идентификатора предметной области: всё приходит из файлов.
 * Расширения 3-2 — строгая композиция, общий шаблон для наследников, роли перехода,
 * обновление замеров и параметр-допуск — разбираются как данные и проверяются общими
 * механизмами.</p>
 */
public final class ConfigurationLoader {

    private static final String CLASSES = "classes.yaml";
    private static final String OBJECTS = "objects.yaml";
    private static final String USERS = "users.yaml";
    private static final String PROCESS = "process.yaml";
    private static final String PROCESS_GLOB = "process*.yaml";

    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory());
    private final AggregateRegistry aggregates = AggregateRegistry.standard();

    public ApplicationModel load(Path configDir) {
        if (configDir == null || !Files.isDirectory(configDir)) {
            throw new ConfigurationException("каталог конфигурации не найден: " + configDir);
        }
        ClassRegistry classes = loadClasses(configDir.resolve(CLASSES));
        UserDirectory users = loadUsers(configDir.resolve(USERS));
        ObjectRepository objects = loadObjects(configDir.resolve(OBJECTS), classes);
        TemplateCatalog templates = loadTemplates(configDir, classes, users, objects);
        return new ApplicationModel(classes, objects, users, templates);
    }

    // ------------------------------------------------------------------ classes

    private ClassRegistry loadClasses(Path file) {
        JsonNode root = read(file);
        JsonNode list = requireArray(root, "classes", file);

        Map<String, ObjectClass> classes = new LinkedHashMap<>();
        for (JsonNode node : list) {
            String id = requireText(node, "id", file);
            String title = optionalText(node, "title", id);
            String parent = optionalText(node, "parent", null);
            if (parent != null) {
                rejectDottedPath(parent, "parent класса '" + id + "'");
            }
            Map<String, Param> own = new LinkedHashMap<>();
            JsonNode params = node.get("parameters");
            if (params != null && !params.isNull()) {
                if (!params.isArray()) {
                    throw new ConfigurationException(file + ": classes[].parameters должен быть списком");
                }
                for (JsonNode paramNode : params) {
                    Param param = parseParam(paramNode, file, id);
                    if (own.putIfAbsent(param.id(), param) != null) {
                        throw new ConfigurationException("дублирующийся параметр '" + param.id()
                                + "' в классе '" + id + "'");
                    }
                }
            }
            Map<String, CompositionGroup> composition = parseComposition(node.get("composition"), file, id);
            ObjectClass objectClass = new ObjectClass(id, title, parent, own, composition);
            if (classes.putIfAbsent(id, objectClass) != null) {
                throw new ConfigurationException("дублирующийся id класса: " + id);
            }
        }
        if (classes.isEmpty()) {
            throw new ConfigurationException(file + ": не описано ни одного класса");
        }

        // ClassRegistry разрешает наследование и проверяет ссылки/циклы/типы.
        ClassRegistry registry = new ClassRegistry(classes);
        for (ObjectClass objectClass : classes.values()) {
            objectClass.parentId().ifPresent(parent -> registry.require(parent));
        }
        return registry;
    }

    private Param parseParam(JsonNode node, Path file, String classId) {
        String id = requireText(node, "id", file);
        rejectDottedPath(id, "параметр класса '" + classId + "'");
        rejectComposition(node, file, "параметр '" + id + "' класса '" + classId + "'");
        String title = optionalText(node, "title", id);
        ParamType type = ParamType.fromWire(requireText(node, "type", file));

        BigDecimal min = numeric(node, "min", file);
        BigDecimal max = numeric(node, "max", file);
        if (!type.isNumeric()) {
            // Границы определены только для чисел; для строк они не применяются.
            min = null;
            max = null;
        }

        JsonNode defaultNode = node.get("default");
        boolean hasDefault = defaultNode != null && !defaultNode.isNull();
        Object defaultValue = hasDefault ? scalar(defaultNode) : null;
        return new Param(id, title, type, min, max, defaultValue, hasDefault);
    }

    /** Группы строгой композиции класса (M1). Отсутствие блока — пустая карта. */
    private Map<String, CompositionGroup> parseComposition(JsonNode node, Path file, String classId) {
        Map<String, CompositionGroup> groups = new LinkedHashMap<>();
        if (node == null || node.isNull()) {
            return groups;
        }
        if (!node.isArray()) {
            throw new ConfigurationException(file + ": composition класса '" + classId + "' должен быть списком");
        }
        for (JsonNode groupNode : node) {
            String groupId = requireText(groupNode, "id", file);
            String title = optionalText(groupNode, "title", groupId);
            String ownerRef = optionalText(groupNode, "owner_reference", "owner");
            JsonNode partList = groupNode.get("parts");
            if (partList == null || !partList.isArray() || partList.isEmpty()) {
                throw new ConfigurationException(file + ": группа композиции '" + groupId
                        + "' класса '" + classId + "' не содержит частей");
            }
            Map<String, CompositionPart> parts = new LinkedHashMap<>();
            for (JsonNode partNode : partList) {
                String partId = requireText(partNode, "id", file);
                String partTitle = optionalText(partNode, "title", partId);
                String partClass = requireText(partNode, "class", file);
                int qMin = partNode.path("quantity_min").asInt(1);
                int qMax = partNode.path("quantity_max").asInt(1);
                boolean required = partNode.path("required").asBoolean(false);
                boolean allowSubclasses = partNode.path("allow_subclasses").asBoolean(true);
                CompositionPart part = new CompositionPart(
                        partId, partTitle, partClass, qMin, qMax, required, allowSubclasses);
                if (parts.putIfAbsent(partId, part) != null) {
                    throw new ConfigurationException(file + ": дублирующаяся часть '" + partId
                            + "' группы '" + groupId + "'");
                }
            }
            CompositionGroup group = new CompositionGroup(groupId, title, ownerRef, parts);
            if (groups.putIfAbsent(groupId, group) != null) {
                throw new ConfigurationException(file + ": дублирующаяся группа композиции: " + groupId);
            }
        }
        return groups;
    }

    // ------------------------------------------------------------------ users

    private UserDirectory loadUsers(Path file) {
        JsonNode root = read(file);

        Map<String, String> roles = new LinkedHashMap<>();
        for (JsonNode node : requireArray(root, "roles", file)) {
            String id = requireText(node, "id", file);
            String title = optionalText(node, "title", id);
            if (roles.putIfAbsent(id, title) != null) {
                throw new ConfigurationException("дублирующаяся роль: " + id);
            }
        }
        if (roles.isEmpty()) {
            throw new ConfigurationException(file + ": не описано ни одной роли");
        }

        Map<String, User> users = new LinkedHashMap<>();
        for (JsonNode node : requireArray(root, "users", file)) {
            String id = requireText(node, "id", file);
            String name = optionalText(node, "name", id);
            JsonNode rolesNode = node.get("roles");
            if (rolesNode == null || !rolesNode.isArray() || rolesNode.isEmpty()) {
                throw new ConfigurationException("у пользователя '" + id + "' не задан непустой список ролей");
            }
            Set<String> userRoles = new LinkedHashSet<>();
            for (JsonNode roleNode : rolesNode) {
                String roleId = roleNode.asText();
                if (!roles.containsKey(roleId)) {
                    throw new ConfigurationException("у пользователя '" + id + "' неизвестная роль: " + roleId);
                }
                userRoles.add(roleId);
            }
            User user = new User(id, name, userRoles);
            if (users.putIfAbsent(id, user) != null) {
                throw new ConfigurationException("дублирующийся пользователь: " + id);
            }
        }
        return new UserDirectory(roles, users);
    }

    // ------------------------------------------------------------------ objects

    /** Сырое описание объекта до построения композиции. */
    private record RawObject(String id,
                             String classId,
                             Map<String, Object> values,
                             Map<String, List<String>> links,
                             Map<String, Map<String, List<String>>> composition) {
    }

    private ObjectRepository loadObjects(Path file, ClassRegistry classes) {
        JsonNode root = read(file);
        Map<String, RawObject> raw = new LinkedHashMap<>();

        for (JsonNode node : requireArray(root, "objects", file)) {
            String id = requireText(node, "id", file);
            if (raw.containsKey(id)) {
                throw new ConfigurationException("дублирующийся id объекта: " + id);
            }
            String classId = requireText(node, "class", file);
            classes.require(classId);
            Map<String, Param> params = classes.params(classId);

            Map<String, Object> rawValues = new LinkedHashMap<>();
            JsonNode values = node.get("values");
            if (values != null && !values.isNull()) {
                if (!values.isObject()) {
                    throw new ConfigurationException(file + ": objects[].values должен быть словарём");
                }
                Iterator<Map.Entry<String, JsonNode>> fields = values.fields();
                while (fields.hasNext()) {
                    Map.Entry<String, JsonNode> entry = fields.next();
                    JsonNode valueNode = entry.getValue();
                    rawValues.put(entry.getKey(), valueNode.isNull() ? null : scalar(valueNode));
                }
            }

            Map<String, Object> resolvedValues = new LinkedHashMap<>();
            for (Param param : params.values()) {
                if (rawValues.containsKey(param.id())) {
                    // Присутствующий ключ берётся как есть, включая явный null.
                    resolvedValues.put(param.id(), param.coerce(rawValues.get(param.id())));
                } else if (param.hasDefault()) {
                    resolvedValues.put(param.id(), param.effectiveDefault());
                } else {
                    resolvedValues.put(param.id(), null);
                }
            }

            Map<String, List<String>> links = readLinks(node.get("links"), file, id);
            Map<String, Map<String, List<String>>> composition =
                    readObjectComposition(node.get("composition"), file, id);
            raw.put(id, new RawObject(id, classId, resolvedValues, links, composition));
        }

        CompositionIndex index = buildComposition(raw, classes, file);
        List<Obj> objects = new ArrayList<>();
        for (RawObject object : raw.values()) {
            Map<String, List<String>> links = new LinkedHashMap<>(object.links());
            index.extraLinks().getOrDefault(object.id(), Map.of())
                    .forEach((name, targets) -> links.put(name, targets));
            objects.add(new Obj(object.id(), object.classId(), object.values(), links));
        }
        return new ObjectRepository(objects);
    }

    private record CompositionIndex(Map<String, Map<String, List<String>>> extraLinks) {
    }

    /**
     * Проверки строгой композиции (spec §4.2/§4.7) и построение обратных ссылок.
     * Состав статичен: связи групп и частей, как и {@code owner}, добавляются к объектам
     * автоматически и в {@code objects.yaml} не дублируются.
     */
    private CompositionIndex buildComposition(Map<String, RawObject> raw,
                                              ClassRegistry classes,
                                              Path file) {
        Map<String, Map<String, List<String>>> extra = new LinkedHashMap<>();
        // Владелец каждого объекта-части: id узла → карта «имя обратной ссылки → владелец».
        Map<String, Map<String, List<String>>> owners = new LinkedHashMap<>();

        for (RawObject object : raw.values()) {
            if (object.composition().isEmpty()) {
                continue;
            }
            Map<String, CompositionGroup> declared = classes.composition(object.classId());
            if (declared.isEmpty()) {
                throw new ConfigurationException("composition_unknown_part: у класса '"
                        + object.classId() + "' объекта '" + object.id() + "' нет групп композиции");
            }
            checkLinkConflicts(object, declared, classes, file);

            for (Map.Entry<String, Map<String, List<String>>> groupEntry : object.composition().entrySet()) {
                String groupId = groupEntry.getKey();
                CompositionGroup group = declared.get(groupId);
                if (group == null) {
                    throw new ConfigurationException("composition_unknown_part: объект '" + object.id()
                            + "' ссылается на неизвестную группу композиции '" + groupId + "'");
                }
                for (Map.Entry<String, List<String>> partEntry : groupEntry.getValue().entrySet()) {
                    String partId = partEntry.getKey();
                    CompositionPart part = group.parts().get(partId);
                    if (part == null) {
                        throw new ConfigurationException("composition_unknown_part: объект '" + object.id()
                                + "' ссылается на неизвестную часть '" + partId
                                + "' группы '" + groupId + "'");
                    }
                    List<String> partObjects = partEntry.getValue();
                    for (String partObjectId : partObjects) {
                        RawObject target = raw.get(partObjectId);
                        if (target == null) {
                            throw new ConfigurationException("composition_class_mismatch: объект '"
                                    + object.id() + "' ссылается на несуществующий объект '"
                                    + partObjectId + "' части '" + partId + "'");
                        }
                        boolean classOk = part.allowSubclasses()
                                ? classes.isInstanceOf(target.classId(), part.classId())
                                : target.classId().equals(part.classId());
                        if (!classOk) {
                            throw new ConfigurationException("composition_class_mismatch: объект '"
                                    + partObjectId + "' класса '" + target.classId()
                                    + "' не подходит для части '" + partId
                                    + "' (ожидается '" + part.classId() + "')");
                        }
                        Map<String, List<String>> ownerLinks =
                                owners.computeIfAbsent(partObjectId, ignored -> new LinkedHashMap<>());
                        if (ownerLinks.containsKey(group.ownerReference())) {
                            throw new ConfigurationException("composition_duplicate_owner: объект '"
                                    + partObjectId + "' уже принадлежит агрегату '"
                                    + ownerLinks.get(group.ownerReference()).getFirst()
                                    + "' и повторно указан у '" + object.id() + "'");
                        }
                        ownerLinks.put(group.ownerReference(), List.of(object.id()));

                        Map<String, List<String>> ownLinks =
                                extra.computeIfAbsent(object.id(), ignored -> new LinkedHashMap<>());
                        appendUnique(ownLinks, groupId, partObjectId);
                        appendUnique(ownLinks, partId, partObjectId);
                    }
                }
                // Обязательная часть должна присутствовать в объекте, даже если о ней
                // не упомянуто в composition.
                for (CompositionPart part : group.parts().values()) {
                    if (!part.required()) {
                        continue;
                    }
                    List<String> actual = groupEntry.getValue().getOrDefault(part.id(), List.of());
                    if (actual.size() < Math.max(1, part.quantityMin())) {
                        throw new ConfigurationException("composition_missing_part: у объекта '"
                                + object.id() + "' не указана обязательная часть '" + part.id()
                                + "' группы '" + groupId + "'");
                    }
                }
            }
        }

        // Обратные ссылки владельца добавляются к объектам-частям.
        for (Map.Entry<String, Map<String, List<String>>> entry : owners.entrySet()) {
            RawObject partObject = raw.get(entry.getKey());
            for (Map.Entry<String, List<String>> ownerEntry : entry.getValue().entrySet()) {
                if (partObject.links().containsKey(ownerEntry.getKey())) {
                    throw new ConfigurationException("composition_link_conflict: объект '"
                            + partObject.id() + "' задаёт ссылку '" + ownerEntry.getKey()
                            + "', которая является обратной ссылкой композиции");
                }
                extra.computeIfAbsent(partObject.id(), ignored -> new LinkedHashMap<>())
                        .put(ownerEntry.getKey(), ownerEntry.getValue());
            }
        }

        checkClassCycles(classes);
        checkCycles(raw, classes);
        return new CompositionIndex(extra);
    }

    private void checkLinkConflicts(RawObject object,
                                    Map<String, CompositionGroup> declared,
                                    ClassRegistry classes,
                                    Path file) {
        Set<String> reserved = new LinkedHashSet<>();
        for (CompositionGroup group : declared.values()) {
            reserved.add(group.id());
            reserved.add(group.ownerReference());
            reserved.addAll(group.parts().keySet());
        }
        for (String linkName : object.links().keySet()) {
            if (reserved.contains(linkName)) {
                throw new ConfigurationException("composition_link_conflict: объект '" + object.id()
                        + "' задаёт links.'" + linkName + "', совпадающую с именем группы, части"
                        + " или обратной ссылки композиции");
            }
        }
    }

    /**
     * Ацикличность графа композиции на уровне классов: класс не может прямо или косвенно
     * входить в свой собственный состав. Проверяется объявление, а не конкретные объекты.
     */
    private void checkClassCycles(ClassRegistry classes) {
        for (String classId : classes.ids()) {
            Set<String> path = new LinkedHashSet<>();
            detectClassCycle(classId, classes, path);
        }
    }

    private void detectClassCycle(String classId, ClassRegistry classes, Set<String> path) {
        if (!path.add(classId)) {
            throw new ConfigurationException("composition_cycle: цикл композиции классов: "
                    + String.join(" -> ", path) + " -> " + classId);
        }
        for (CompositionGroup group : classes.composition(classId).values()) {
            for (CompositionPart part : group.parts().values()) {
                if (classes.find(part.classId()).isEmpty()) {
                    throw new ConfigurationException("composition_class_mismatch: часть '"
                            + part.id() + "' группы '" + group.id() + "' класса '" + classId
                            + "' ссылается на неизвестный класс '" + part.classId() + "'");
                }
                detectClassCycle(part.classId(), classes, path);
            }
        }
        path.remove(classId);
    }

    /** Ацикличность графа «агрегат → часть → …». */
    private void checkCycles(Map<String, RawObject> raw, ClassRegistry classes) {
        for (RawObject object : raw.values()) {
            Set<String> path = new LinkedHashSet<>();
            detectCycle(object.id(), raw, path);
        }
    }

    private void detectCycle(String objectId, Map<String, RawObject> raw, Set<String> path) {
        if (!path.add(objectId)) {
            throw new ConfigurationException("composition_cycle: цикл композиции: "
                    + String.join(" -> ", path) + " -> " + objectId);
        }
        RawObject object = raw.get(objectId);
        if (object != null) {
            for (List<String> ids : object.composition().values().stream()
                    .flatMap(parts -> parts.values().stream()).toList()) {
                for (String child : ids) {
                    detectCycle(child, raw, path);
                }
            }
        }
        path.remove(objectId);
    }

    private static void appendUnique(Map<String, List<String>> links, String name, String value) {
        List<String> targets = links.computeIfAbsent(name, ignored -> new ArrayList<>());
        if (!targets.contains(value)) {
            targets.add(value);
        }
    }

    /**
     * Фактический состав объекта: словарь «группа → часть → список идентификаторов».
     */
    private Map<String, Map<String, List<String>>> readObjectComposition(JsonNode node,
                                                                         Path file,
                                                                         String objectId) {
        Map<String, Map<String, List<String>>> composition = new LinkedHashMap<>();
        if (node == null || node.isNull()) {
            return composition;
        }
        if (!node.isObject()) {
            throw new ConfigurationException(file + ": objects[].composition у объекта '" + objectId
                    + "' должен быть словарём группа → часть → список идентификаторов");
        }
        Iterator<Map.Entry<String, JsonNode>> groups = node.fields();
        while (groups.hasNext()) {
            Map.Entry<String, JsonNode> groupEntry = groups.next();
            JsonNode partsNode = groupEntry.getValue();
            if (partsNode == null || !partsNode.isObject()) {
                throw new ConfigurationException(file + ": composition." + groupEntry.getKey()
                        + " объекта '" + objectId + "' должен быть словарём часть → список id");
            }
            Map<String, List<String>> parts = new LinkedHashMap<>();
            Iterator<Map.Entry<String, JsonNode>> partFields = partsNode.fields();
            while (partFields.hasNext()) {
                Map.Entry<String, JsonNode> partEntry = partFields.next();
                JsonNode targetsNode = partEntry.getValue();
                List<String> targets = new ArrayList<>();
                if (targetsNode != null && !targetsNode.isNull()) {
                    if (!targetsNode.isArray()) {
                        throw new ConfigurationException(file + ": composition." + groupEntry.getKey()
                                + "." + partEntry.getKey() + " объекта '" + objectId
                                + "' должен быть списком идентификаторов");
                    }
                    for (JsonNode targetNode : targetsNode) {
                        targets.add(targetNode.asText().trim());
                    }
                }
                parts.put(partEntry.getKey(), targets);
            }
            composition.put(groupEntry.getKey(), parts);
        }
        return composition;
    }

    /**
     * Направленные связи объекта: имя связи → список идентификаторов. Пропуск или {@code null}
     * даёт пустой словарь; дубликаты удаляются с сохранением первого вхождения; существование
     * адресатов не проверяется. Удаление дубликатов выполняет {@link Obj}.
     */
    private Map<String, List<String>> readLinks(JsonNode linksNode, Path file, String objectId) {
        Map<String, List<String>> links = new LinkedHashMap<>();
        if (linksNode == null || linksNode.isNull()) {
            return links;
        }
        if (!linksNode.isObject()) {
            throw new ConfigurationException(file + ": objects[].links у объекта '" + objectId
                    + "' должен быть словарём имя-связи → список идентификаторов");
        }
        Iterator<Map.Entry<String, JsonNode>> fields = linksNode.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String linkName = entry.getKey();
            if (linkName == null || linkName.isBlank()) {
                throw new ConfigurationException(file + ": у объекта '" + objectId
                        + "' задано пустое имя связи");
            }
            JsonNode targetsNode = entry.getValue();
            if (targetsNode == null || targetsNode.isNull()) {
                links.put(linkName, List.of());
                continue;
            }
            if (!targetsNode.isArray()) {
                throw new ConfigurationException(file + ": связь '" + linkName + "' объекта '"
                        + objectId + "' должна быть списком идентификаторов");
            }
            List<String> targets = new ArrayList<>();
            for (JsonNode targetNode : targetsNode) {
                if (targetNode.isNull()) {
                    throw new ConfigurationException(file + ": связь '" + linkName + "' объекта '"
                            + objectId + "' содержит пустой идентификатор");
                }
                targets.add(targetNode.asText().trim());
            }
            links.put(linkName, targets);
        }
        return links;
    }

    // ------------------------------------------------------------------ processes

    /**
     * Загружает все файлы каталога по маске {@code process*.yaml}: сначала {@code process.yaml}
     * (если есть), затем остальные в лексикографическом порядке. Каждый файл содержит ровно
     * один шаблон; все регистрируются в одном {@link TemplateCatalog}.
     */
    private TemplateCatalog loadTemplates(Path configDir, ClassRegistry classes,
                                          UserDirectory users, ObjectRepository objects) {
        List<Path> files;
        try (Stream<Path> stream = Files.list(configDir)) {
            files = stream
                    .filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.startsWith("process") && name.endsWith(".yaml");
                    })
                    .sorted((left, right) -> {
                        String l = left.getFileName().toString();
                        String r = right.getFileName().toString();
                        boolean lPrimary = l.equals(PROCESS);
                        boolean rPrimary = r.equals(PROCESS);
                        if (lPrimary != rPrimary) {
                            return lPrimary ? -1 : 1;
                        }
                        return l.compareTo(r);
                    })
                    .toList();
        } catch (IOException e) {
            throw new ConfigurationException("не удалось прочитать каталог конфигурации " + configDir, e);
        }
        if (files.isEmpty()) {
            throw new ConfigurationException("в каталоге " + configDir
                    + " не найдено ни одного шаблона процесса (" + PROCESS_GLOB + ")");
        }

        Set<String> referenceNames = knownReferenceNames(classes, objects);
        TemplateCatalog catalog = new TemplateCatalog(classes);
        for (Path file : files) {
            catalog.register(loadTemplate(file, classes, users, referenceNames));
        }
        return catalog;
    }

    /**
     * Известные имена ссылок для статической проверки {@code emit.to}/{@code source}:
     * все именованные связи объектов плюс группы, части и обратные ссылки композиции всех классов.
     */
    private static Set<String> knownReferenceNames(ClassRegistry classes, ObjectRepository objects) {
        Set<String> names = new LinkedHashSet<>();
        for (Obj obj : objects.all()) {
            names.addAll(obj.links().keySet());
        }
        for (String classId : classes.ids()) {
            names.addAll(classes.compositionNames(classId));
        }
        return names;
    }

    private StateMachine loadTemplate(Path file, ClassRegistry classes, UserDirectory users,
                                      Set<String> referenceNames) {
        JsonNode root = read(file);

        String processId = requireText(root, "process", file);
        String title = optionalText(root, "title", processId);
        String classId = requireText(root, "class", file);
        classes.require(classId);
        AppliesTo appliesTo = AppliesTo.fromWire(optionalText(root, "applies_to", null));

        Set<String> createRoles = readRoles(root.get("create_roles"), users, file,
                "create_roles шаблона '" + processId + "'");

        Map<String, ActionDef> actions = new LinkedHashMap<>();
        for (JsonNode node : requireArray(root, "actions", file)) {
            String id = requireText(node, "id", file);
            String actionTitle = optionalText(node, "title", id);
            if (actions.putIfAbsent(id, new ActionDef(id, actionTitle)) != null) {
                throw new ConfigurationException("дублирующееся действие: " + id);
            }
        }
        if (actions.isEmpty()) {
            throw new ConfigurationException(file + ": не описано ни одного действия");
        }

        Map<String, Expression> predicates = loadPredicates(root, file, classes, classId);

        Map<String, State> states = new LinkedHashMap<>();
        for (JsonNode node : requireArray(root, "states", file)) {
            String id = requireText(node, "id", file);
            String stateTitle = optionalText(node, "title", id);
            boolean initial = node.path("initial").asBoolean(false);
            boolean isFinal = node.path("final").asBoolean(false);
            // Роли состояния необязательны, если каждый переход из него задаёт свои роли;
            // это проверяется ниже, после разбора переходов (rule state_roles_missing).
            Set<String> roles = isFinal || !node.hasNonNull("roles")
                    ? Set.of()
                    : readRoles(node.get("roles"), users, file, "состояние '" + id + "'");
            State state = new State(id, stateTitle, initial, isFinal, roles);
            if (states.putIfAbsent(id, state) != null) {
                throw new ConfigurationException("дублирующееся состояние: " + id);
            }
        }
        if (states.isEmpty()) {
            throw new ConfigurationException(file + ": не описано ни одного состояния");
        }

        ConditionCompiler compiler = new ConditionCompiler(predicates);
        List<Transition> transitions = new ArrayList<>();
        List<EventTransition> eventTransitions = new ArrayList<>();
        JsonNode transitionsNode = root.get("transitions");
        if (transitionsNode != null && !transitionsNode.isNull()) {
            if (!transitionsNode.isArray()) {
                throw new ConfigurationException(file + ": transitions должен быть списком");
            }
            for (JsonNode node : transitionsNode) {
                String from = requireText(node, "from", file);
                String to = requireText(node, "to", file);
                if (!states.containsKey(from)) {
                    throw new ConfigurationException("transition_unknown_state: переход ссылается "
                            + "на неизвестное состояние: " + from);
                }
                if (!states.containsKey(to)) {
                    throw new ConfigurationException("transition_unknown_state: переход ссылается "
                            + "на неизвестное состояние: " + to);
                }

                boolean hasAction = node.hasNonNull("action");
                boolean hasEvent = node.hasNonNull("on_event");
                if (hasAction == hasEvent) {
                    throw new ConfigurationException(file + ": переход должен задавать ровно одно из полей "
                            + "action / on_event");
                }

                Expression condition = compiler.compile(node.get("condition"));
                List<EmitSpec> emissions = readEmissions(node.get("emit"), file, referenceNames);
                List<UpdateSpec> updates = readUpdates(node.get("update"), file, classId, classes);

                if (hasAction) {
                    if (node.hasNonNull("source")) {
                        throw new ConfigurationException(file + ": поле source допустимо только при on_event");
                    }
                    String action = requireText(node, "action", file);
                    if (!actions.containsKey(action)) {
                        throw new ConfigurationException("transition_unknown_action: переход ссылается "
                                + "на неизвестное действие: " + action);
                    }
                    Set<String> transitionRoles = node.hasNonNull("roles")
                            ? readRoles(node.get("roles"), users, file,
                                    "переход " + from + " --" + action + "-->")
                            : Set.of();
                    transitions.add(new Transition(from, action, to, transitionRoles,
                            condition, emissions, updates));
                } else {
                    String eventName = requireText(node, "on_event", file);
                    String source = requireText(node, "source", file);
                    if (!referenceNames.contains(source)) {
                        throw new ConfigurationException("predicate_unknown_ref: source '" + source
                                + "' перехода по событию '" + eventName
                                + "' не является связью, группой или частью композиции");
                    }
                    if (node.hasNonNull("roles")) {
                        throw new ConfigurationException(file + ": роли на событийном переходе "
                                + "не проверяются: " + eventName);
                    }
                    for (UpdateSpec update : updates) {
                        if (update.fromInput()) {
                            throw new ConfigurationException(file + ": событийный переход "
                                    + "не может обновлять параметр из входов команды: "
                                    + update.parameter());
                        }
                    }
                    eventTransitions.add(new EventTransition(
                            from, eventName, source, to, condition, emissions, updates));
                }
            }
        }

        validateStateRoles(states, transitions, file, processId);
        return new StateMachine(processId, title, classId, appliesTo, createRoles,
                states, actions, transitions, eventTransitions);
    }

    /**
     * У неконечного состояния либо заданы роли состояния, либо каждый переход по действию
     * из него задаёт собственные роли (механизм M5). Иначе — {@code state_roles_missing}.
     */
    private static void validateStateRoles(Map<String, State> states,
                                           List<Transition> transitions,
                                           Path file,
                                           String processId) {
        for (State state : states.values()) {
            if (state.isFinal() || !state.roles().isEmpty()) {
                continue;
            }
            for (Transition transition : transitions) {
                if (!transition.sourceId().equals(state.id())) {
                    continue;
                }
                if (!transition.hasRoles()) {
                    throw new ConfigurationException("state_roles_missing: " + file + ": шаблон '"
                            + processId + "', состояние '" + state.id()
                            + "' не задаёт роли, а переход по действию '"
                            + transition.actionId() + "' их не переопределяет");
                }
            }
        }
    }

    private List<EmitSpec> readEmissions(JsonNode emitNode, Path file, Set<String> referenceNames) {
        if (emitNode == null || emitNode.isNull()) {
            return List.of();
        }
        if (!emitNode.isArray()) {
            throw new ConfigurationException(file + ": emit должен быть списком");
        }
        List<EmitSpec> emissions = new ArrayList<>();
        for (JsonNode node : emitNode) {
            String eventName = requireText(node, "event", file);
            String linkName = requireText(node, "to", file);
            if (!referenceNames.contains(linkName)) {
                throw new ConfigurationException("predicate_unknown_ref: emit.to '" + linkName
                        + "' события '" + eventName
                        + "' не является связью, группой или частью композиции");
            }
            emissions.add(new EmitSpec(eventName, linkName));
        }
        return emissions;
    }

    /** Объявления обновления замеров (M3): {@code parameter} + {@code input} или {@code value}. */
    private List<UpdateSpec> readUpdates(JsonNode updateNode, Path file,
                                         String classId, ClassRegistry classes) {
        if (updateNode == null || updateNode.isNull()) {
            return List.of();
        }
        if (!updateNode.isArray()) {
            throw new ConfigurationException(file + ": update должен быть списком");
        }
        List<UpdateSpec> updates = new ArrayList<>();
        for (JsonNode node : updateNode) {
            String parameter = requireText(node, "parameter", file);
            if (classes.param(classId, parameter).isEmpty()) {
                throw new ConfigurationException("update_unknown_parameter: параметр '" + parameter
                        + "' не объявлен у класса '" + classId + "' или его предков");
            }
            boolean hasInput = node.hasNonNull("input");
            boolean hasValue = node.has("value");
            if (hasInput == hasValue) {
                throw new ConfigurationException(file + ": обновление параметра '" + parameter
                        + "' должно задавать ровно одно из полей input / value");
            }
            updates.add(hasInput
                    ? UpdateSpec.fromInput(parameter, requireText(node, "input", file))
                    : UpdateSpec.fromValue(parameter, scalar(node.get("value"))));
        }
        return updates;
    }

    private Map<String, Expression> loadPredicates(JsonNode root, Path file,
                                                   ClassRegistry classes, String classId) {
        Map<String, Expression> predicates = new LinkedHashMap<>();
        JsonNode list = root.get("predicates");
        if (list == null || list.isNull()) {
            return predicates;
        }
        if (!list.isArray()) {
            throw new ConfigurationException(file + ": predicates должен быть списком");
        }
        for (JsonNode node : list) {
            String id = requireText(node, "id", file);
            boolean hasParameter = node.hasNonNull("parameter");
            boolean hasClass = node.hasNonNull("class_id");
            boolean hasProcess = node.hasNonNull("process");
            int selected = (hasParameter ? 1 : 0) + (hasClass ? 1 : 0) + (hasProcess ? 1 : 0);
            if (selected != 1) {
                throw new ConfigurationException("предикат '" + id
                        + "': требуется ровно одно из полей parameter / class_id / process");
            }

            Expression expression;
            if (hasProcess) {
                expression = parseLinkedPredicate(node, file, id);
            } else {
                if (node.has("aggregate")) {
                    throw new ConfigurationException("предикат '" + id
                            + "': агрегатор aggregate допустим только у предиката связанного процесса");
                }
                if (hasClass) {
                    String target = node.get("class_id").asText();
                    classes.require(target);
                    expression = new ClassPredicate(target);
                } else {
                    expression = parseParamPredicate(node, file, id, classId, classes);
                }
            }
            if (predicates.putIfAbsent(id, expression) != null) {
                throw new ConfigurationException("дублирующийся предикат: " + id);
            }
        }
        return predicates;
    }

    /**
     * Параметрический предикат. Новая возможность — {@code parameter_ref}: правый операнд
     * это другой параметр того же объекта (например, допуск подкласса). Значение и ссылка
     * взаимоисключающие; типы проверяются при загрузке.
     */
    private Expression parseParamPredicate(JsonNode node, Path file, String id,
                                           String classId, ClassRegistry classes) {
        String parameter = node.get("parameter").asText();
        rejectDottedPath(parameter, "предикат '" + id + "'");
        String operator = optionalText(node, "operator", "filled");
        JsonNode valueNode = node.get("value");
        Object operand = valueNode == null || valueNode.isNull() ? null : scalar(valueNode);
        String parameterRef = optionalText(node, "parameter_ref", null);
        if (parameterRef != null) {
            rejectDottedPath(parameterRef, "предикат '" + id + "'");
            Param left = classes.param(classId, parameter).orElse(null);
            Param right = classes.param(classId, parameterRef).orElse(null);
            if (right == null) {
                throw new ConfigurationException("predicate_unknown_ref: предикат '" + id
                        + "' ссылается на неизвестный параметр '" + parameterRef
                        + "' класса '" + classId + "'");
            }
            ParamPredicate.requireComparable(left, right,
                    "predicate_type_mismatch: предикат '" + id + "'");
        }
        return new ParamPredicate(parameter, operator, operand, parameterRef);
    }

    /**
     * Предикат связанного процесса: {@code process} (имя связи или группы композиции),
     * {@code field} ({@code state}/{@code last_action}), {@code operator} ({@code =}/{@code !=}),
     * {@code value} и {@code aggregate} ({@code all}/{@code any}).
     */
    private Expression parseLinkedPredicate(JsonNode node, Path file, String id) {
        String linkName = requireText(node, "process", file);
        rejectDottedPath(linkName, "предикат '" + id + "'");
        String field = requireText(node, "field", file);
        String operator = requireText(node, "operator", file);
        String value = requireText(node, "value", file);
        String aggregateName = requireText(node, "aggregate", file);
        // AggregateRegistry проверяет имя и бросает ConfigurationException при неизвестном.
        var aggregate = aggregates.require(aggregateName.trim().toLowerCase(java.util.Locale.ROOT));
        return new LinkedProcessPredicate(linkName, field, operator, value, aggregate);
    }

    // ------------------------------------------------------------------ helpers

    private Set<String> readRoles(JsonNode node, UserDirectory users, Path file, String where) {
        if (node == null || !node.isArray() || node.isEmpty()) {
            throw new ConfigurationException("state_roles_missing: " + file
                    + ": не задан непустой список ролей для " + where);
        }
        Set<String> roles = new LinkedHashSet<>();
        for (JsonNode roleNode : node) {
            String roleId = roleNode.asText();
            if (!users.hasRole(roleId)) {
                throw new ConfigurationException(where + ": неизвестная роль " + roleId
                        + " (роль должна быть объявлена в справочнике users.yaml)");
            }
            roles.add(roleId);
        }
        return roles;
    }

    private JsonNode read(Path file) {
        if (!Files.isRegularFile(file)) {
            throw new ConfigurationException("файл конфигурации не найден: " + file);
        }
        try (InputStream in = Files.newInputStream(file)) {
            JsonNode node = yaml.readTree(in);
            if (node == null || node.isNull() || node.isMissingNode()) {
                throw new ConfigurationException("пустой файл конфигурации: " + file);
            }
            return node;
        } catch (IOException e) {
            throw new ConfigurationException("не удалось прочитать " + file + ": " + e.getMessage(), e);
        }
    }

    private static JsonNode requireArray(JsonNode root, String field, Path file) {
        JsonNode node = root.get(field);
        if (node == null || !node.isArray()) {
            throw new ConfigurationException(file + ": поле '" + field + "' должно быть списком");
        }
        return node;
    }

    private static String requireText(JsonNode node, String field, Path file) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || value.asText().isBlank()) {
            throw new ConfigurationException(file + ": не задано обязательное поле '" + field + "'");
        }
        return value.asText().trim();
    }

    private static String optionalText(JsonNode node, String field, String fallback) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return fallback;
        }
        String text = value.asText();
        return text.isBlank() ? fallback : text;
    }

    private static BigDecimal numeric(JsonNode node, String field, Path file) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isNumber()) {
            throw new ConfigurationException(file + ": поле '" + field + "' должно быть числом");
        }
        return value.decimalValue();
    }

    /** Скалярное значение YAML → Java-значение (Long / BigDecimal / Boolean / String). */
    private static Object scalar(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isIntegralNumber()) {
            return node.longValue();
        }
        if (node.isFloatingPointNumber()) {
            return node.decimalValue();
        }
        return node.asText();
    }

    private static void rejectDottedPath(String value, String where) {
        if (value != null && value.contains(".")) {
            throw new ConfigurationException(where + ": пути вида 'состав.параметр' не поддерживаются: " + value);
        }
    }

    private static void rejectComposition(JsonNode node, Path file, String where) {
        if (node.has("quantity_min") || node.has("quantity_max")) {
            throw new ConfigurationException(file + ": " + where
                    + ": параметры-составы (quantity_min/quantity_max) не поддерживаются у параметра");
        }
        if (node.has("aggregate")) {
            throw new ConfigurationException(file + ": " + where + ": агрегаторы не поддерживаются у параметра");
        }
    }
}
