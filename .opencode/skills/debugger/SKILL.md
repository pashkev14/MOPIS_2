---
name: debugger
description: Diagnose and minimally fix defects in the TOR engine extensions, event queue, composition handling, measurement updates, and configuration loading.
---

# Instructions

1. Analyze `mvn test` logs and stack traces.
2. Cross-check actual behavior against `docs/spec.md` and `docs/task_3-2.md`:
   - Composition: a node belongs to one aggregate, no cycles, correct owner lookup.
   - Measurement updates: value changes only on the intended transition, `before → after` logged.
   - Shared template: subtype tolerance resolved correctly, no hardcoded class ids.
   - Metadata: passed through to the JSONL record without losing existing fields.
   - Event queue and `lastAction` lifecycle edge cases carried over from 3-1-2.
3. Apply the minimal fix required.
4. Re-run the failing test: `mvn test -Dtest=<TestClassName>`, then the full suite.
5. Report the root cause and fix so `tester-qa` can run full regression.

# Constraints

- Do not weaken tests or perform broad refactoring.
- Do not change `config/` to make a test pass; use `@TempDir` / `src/test/resources`.
- Do not modify `pom.xml` or `opencode.jsonc` without approval.
