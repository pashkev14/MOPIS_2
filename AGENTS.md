# Project Rules & Agent Workflow (MOPIS Task 3-2 — TOR Application Project)

## Environment & Stack
- **Runtime:** Native OpenCode v2 running directly on host OS with strict sandbox permissions (`opencode.jsonc`).
- **Stack:** Java 25 (OpenJDK), Maven (`pom.xml`), Jackson YAML/JSON, JUnit 6 (`org.junit.jupiter.api.*`).
- **Build:** `mvn clean compile`
- **Run Demo:** `mvn exec:java`
- **Test:** `mvn test`

## Sources of Truth
1. `docs/task_3-2.md` — official task, never modified.
2. `docs/tor_samples/03_pumps_compressors_gost_54982.md` — выбранный вариант 3 (журнал ТО и ремонта насосов и компрессоров СУГ).
3. `docs/spec.md` — архитектурная спецификация модели ТОиР (владелец: `architect`).
4. `docs/task_3-1-1.md` and `docs/task_3-1-2.md` — унаследованные требования движка (ссылки из `docs/task_3-2.md`).
5. Настоящий `AGENTS.md` — правила работы агентов.

## Domain & Architecture Rules
- Проект развивает движок 3-1-2: модель объектов (классы, параметры, наследование, связи), табличный FSM, ДНФ-условия, команды `start`/`action`, события `emit`/`on_event`, FIFO-очередь, JSONL-аудит.
- Модель предметной области: оборудование (насосы и компрессоры СУГ) + строгая композиция узлов (приводной электродвигатель `ЭД`, подшипниковый узел `ПУ`); циклические процессы оборудования и узлов.
- **Decoupled Engine:** NEVER hardcode domain class names, parameter names, node names, states, actions, event names, roles or scenario rules in Java code. Everything comes from YAML.
- Доработки ядра должны быть общими механизмами (без хардкода предметной области) и сохранять совместимость с 3-1-1 / 3-1-2.
- **Mandatory Logging:** каждая внешняя команда и каждая попытка доставки события пишутся отдельной записью JSONL в `logs/audit.jsonl`; отказ не меняет состояние.

## Security & Operational Constraints
- Never read, print, or modify `.env` files or files outside the project root directory.
- Do not modify `opencode.jsonc` or `pom.xml` without explicit user approval.
- Follow standard Maven layout (`src/main/java`, `src/test/java`).
- Execute only ONE subagent stage per turn when instructed, strictly following `.opencode/skills/<role>/SKILL.md`.
- Handoff в конце ответа: что сделано, какие файлы изменены, команды и результат, что осталось, риски.
