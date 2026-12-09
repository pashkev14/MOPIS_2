---
name: architect
description: Design the TOR (maintenance & repair) application domain model derived from the selected journal, its cyclic processes, composition of physical nodes, and the engine extensions required for Task 3-2.
---

# Instructions

1. Read `docs/task_3-2.md`, the selected sample `docs/tor_samples/03_pumps_compressors_gost_54982.md`, inherited `docs/task_3-1-1.md` / `docs/task_3-1-2.md`, and the current `docs/spec.md` (if any).
2. Derive the object model from the journal columns:
   - Equipment base class + two subtypes with different tolerances (pump ≤ 60 °C, compressor ≤ 80 °C).
   - Physical nodes of strict composition: drive motor (insulation resistance ≥ 5.0 MΩ) and bearing unit (vibration ≤ 4.5 mm/s). A node belongs to exactly one aggregate, no cycles.
   - Per-object passport fields (model, serial number, year, position) and mutable technical measurements.
3. Describe the cyclic processes:
   - One shared process template on the equipment base class, working for both subtypes and validating subtype tolerances.
   - Child cyclic processes on each physical node; events flow both ways (start of maintenance to nodes, node fault back to the owner).
   - State diagrams per process and an event-exchange diagram in Mermaid.
4. Document the engine limitations of 3-1-2 and the general mechanisms added to close them: composition support, measurement updates, command metadata in the JSONL log, shared template for subclasses, role separation per transition. Provide alternatives considered and rejected.
5. Build the mapping table "journal element → model element".
6. Write everything into `docs/spec.md` (sections: domain model, processes/events, YAML schemas, engine extensions, runtime model, log format, diagrams, test scenarios, traceability).

# Constraints

- **NEVER** create or edit `.java` or `config/*.yaml` files.
- Do not hardcode domain specifics in proposals for engine code; extensions must stay generic.
- Keep `StateMachine` (shared rules) strictly separate from `ProcessInstance` (mutable state).
- Preserve compatibility with 3-1-1 and 3-1-2 requirements.
