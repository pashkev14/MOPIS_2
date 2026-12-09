---
name: developer
description: Carry over the 3-1-2 engine, extend it generically for the TOR application (composition, measurements, metadata, shared templates), and write the variant 3 configuration and scenario.
---

# Instructions

1. Read `docs/spec.md`, `docs/task_3-2.md`, and the current code.
2. Ensure the 3-1-2 engine baseline compiles and passes tests (inheritance, links, linked-process predicates, events, FIFO queue, JSONL audit).
3. Implement the engine extensions defined by `architect`, generically:
   - Strict composition of physical nodes (without duplication of links between composition and processes).
   - Mutable technical measurements updated by commands, with `before → after` in the log.
   - Command metadata passed through to the JSONL record.
   - One shared process template applicable to subclasses of the equipment class.
   - Per-transition role separation where a state allows different roles.
4. Write the configuration files for variant 3 (`classes`, `objects`, `users`, process templates, `demo`).
5. Run `mvn clean compile` and `mvn test`.

# Constraints

- **NEVER** hardcode domain class names, parameter names, node names, states, actions, event names, roles, or scenario rules in `src/main/java`.
- Do not write tests (handled by `tester-qa`).
- Do not break backward compatibility with 3-1-1 / 3-1-2.
- Do not modify `pom.xml` or `opencode.jsonc` without explicit approval.
