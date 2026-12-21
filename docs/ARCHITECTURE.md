# Application graph boundaries

This document describes the current composition boundaries. Feature requirements and priority remain in GitHub Issues.

## Graph ownership

| Graph | Owns |
| --- | --- |
| `CoreGraph` | Application context and clock shared by the process |
| `DataGraph` | The single `ScheduleDbHelper`, domain repositories, recycle-bin repository, and persisted model-usage store |
| `AgentGraph` | Durable Agent runs, transcripts, and change-transaction state |
| `ModelGraph` | Deferred model clients, usage reporting, analysis coordination, and the decision/write boundary |
| `ToolGraph` | Tool inventory, approval and import policy, Python/pip entry points, document adapters, and tool health checks |
| `NotificationGraph` | Persistent notification-processing records, the bounded queue, retry, and processing lifecycle |
| `RuntimeGraph` | Cold-start recovery, database migration, interruption cleanup, and recurring work registration |
| `AppGraph` | Construction and compatibility access to the scoped owners |

`AppGraph` resolves each owner through a single lazy instance. Existing consumers can use its forwarding properties while new code receives the smallest suitable graph. All data owners in one app process share the same `DataGraph` and database helper.

## Initialization and safety

- Constructing `AppGraph` does not initialize the Python interpreter, `pip`, local-model weights, or model network clients.
- Model clients defer endpoint resolution until a request actually runs.
- Tool inventory, approval policy, and document execution remain in `ToolGraph`. Tool and permission state is rechecked before execution.
- Notification queue and run-state recovery remain in their own graph owners. A user-visible success follows a persisted operation result.
- Cold-start migration and maintenance scheduling are coordinated by `RuntimeGraph` and remain idempotent for the process.

## Focused test construction

`DataGraph` accepts a database helper override for isolated repository tests. `AppGraphCapabilityGraphsTest` verifies stable owner identity and that compatibility accessors point at the same helper and repositories. `AppGraphDocumentRoutingTest` verifies tool routing and execution guards without requiring a Python process.

Keep tests focused on the smallest affected graph. Use synthetic data, dedicated test package identities, and the [acceptance matrix](ACCEPTANCE-MATRIX.md). Physical-device checks are selected by the developer and are not inferred from emulator results.
