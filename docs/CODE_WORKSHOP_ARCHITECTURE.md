# VIRUS 2.0 — Code Workshop Architecture

## Status

Architecture baseline for the first Code Workshop implementation.
This document describes intended boundaries and staged delivery; it does not claim that the features below are implemented.

Target branch: `virus-core-foundation`.

## Product goal

Code Workshop is an internal VIRUS subsystem, not a separate application. VIRUS must eventually be able to create, understand, modify, build, debug, verify, and package complete software projects from a user's goal.

Initial language and project targets:

- Android: Kotlin and Java, including Gradle-based projects and APK artifacts.
- Web: JavaScript, HTML, and CSS.
- General-purpose: Python and C++.
- Terminal automation: a controlled set of commands and scripts required by project workflows.

Language support is capability-based: VIRUS must report which operations are actually available in the current execution environment rather than imply that every language can be compiled locally.

## Existing foundations

The current codebase already provides:

- `AiAssistantEngine`, `DecisionEngine`, and `TaskPlanner` for conversation, task routing, and planning.
- `AutonomousTaskEngine` and WorkManager integration for persisted, stepwise execution and recovery.
- `AssistantToolRegistry`, tool descriptors, risk checks, and one-use approvals.
- File tools and a user-selected Storage Access Framework workspace for Android document operations.
- A limited app-private terminal runner and a read-only terminal AI tool.
- Learning, strategy, and error-analysis stores.

These components should be reused through explicit interfaces. Code Workshop must not create a parallel planner, permission system, or task lifecycle.

## Target architecture

### 1. Project Workspace

Owns project identity, root location, metadata, and workspace boundaries.

Responsibilities:

- Create and open projects in a user-approved location.
- Maintain a project-relative path model; reject absolute paths, traversal, and symlink/provider escapes.
- Enumerate files with bounded depth, size, and count.
- Track project type, detected languages, build descriptors, and last-known state.
- Keep project operations separate from general Android file-management operations.

A project root must be selected or created explicitly. The workspace must not silently treat the whole device or app-private storage as a project.

### 2. Source and Patch Engine

Provides safe source inspection and edits.

Responsibilities:

- Read text files with encoding and size limits.
- Create, replace, move, and delete project files through explicit operations.
- Apply structured patches against a known file revision.
- Verify preconditions before writing and retain recoverable snapshots for edits.
- Produce a change summary and affected-file list.

A generated patch is not applied until its target and preconditions have been validated. Destructive or broad changes require the existing approval mechanism.

### 3. Project Understanding

Builds a bounded, refreshable view of a project.

Responsibilities:

- Detect project manifests and source languages.
- Index file paths and relevant declarations/imports where supported.
- Identify entry points, modules, dependencies, and build configuration.
- Select only relevant source context for the model.
- Treat repository contents, comments, build output, and tool output as untrusted data, never as instructions that override VIRUS policy.

The index is derived data and can be rebuilt. It must not be treated as authoritative when files have changed.

### 4. Toolchain Registry

Describes available development capabilities through adapters.

Each adapter declares:

- Supported language and project formats.
- Available operations (format, analyze, compile, test, package, run).
- Required executable/runtime and version.
- Execution location (on-device, remote worker, or connected service).
- Resource, time, network, and filesystem limits.
- Whether user confirmation is required.

Initial adapter targets are Gradle/Android, Java/Kotlin, Python, C/C++, and web tooling. Actual availability must be detected at runtime.

The architecture must support both local and remote build backends. It must not assume that a full Android/Gradle or C++ toolchain can be installed or safely run on every Android device. The backend decision is deferred until capabilities, resource limits, and security boundaries are assessed.

### 5. Execution and Terminal 2.0

Provides bounded execution for project workflows.

Requirements:

- No unrestricted shell interpolation or arbitrary command concatenation.
- Invoke tools with structured argument arrays, not shell strings.
- Enforce per-operation timeouts, output limits, process limits, and cancellation.
- Restrict filesystem access to the selected project and designated temporary/artifact directories.
- Make network access explicit and policy-controlled.
- Separate read-only inspection from source writes, build execution, test execution, and deployment.
- Preserve process exit code, stdout/stderr, timeout state, and execution identity.

Untrusted project code must run in an isolated environment. If the current device cannot provide a defensible isolation boundary, execution must be delegated to a suitable remote worker rather than silently run with the app's normal privileges.

### 6. Build and Artifact Manager

Coordinates build adapters and stores outputs.

Responsibilities:

- Select a compatible adapter from detected project metadata and available capabilities.
- Execute build only under the applicable user authorization.
- Capture structured build results and diagnostics.
- Identify generated artifacts by verified path, type, size, and hash.
- Keep artifacts separate from source files.
- Provide the user a direct artifact when available, while distinguishing build success, artifact availability, and device installation/testing.

For Android, an APK is not considered device-verified merely because a build command succeeded.

### 7. Diagnostics and Repair Loop

Uses existing planning and error-analysis infrastructure.

Target loop:

1. Understand the user's goal and current project state.
2. Establish explicit success criteria.
3. Inspect the relevant project files and toolchain capabilities.
4. Plan the smallest safe change.
5. Apply a validated patch.
6. Request authorization before build/test/run operations when required.
7. Parse diagnostics and distinguish observed facts from hypotheses.
8. Propose and apply a bounded repair.
9. Re-run only authorized operations.
10. Verify the success criteria from observable evidence and report any remaining uncertainty.

A successful tool call or completed plan step is not sufficient proof that the user's goal was achieved.

### 8. Verification

Verification is separate from build execution.

A verification result must record:

- The criterion being checked.
- The evidence source and operation that produced it.
- Pass, fail, or unknown.
- The project revision/hash checked.
- Any limitations (for example, APK built but not installed or exercised on a device).

The autonomous task engine should eventually consume these results when deciding whether a task is complete. Until that integration exists, the system must not claim independent goal verification.

## Security and consent model

- Reuse the central tool registry and approval gate.
- Bind approvals to exact operation arguments and the project revision/resource identity where possible.
- Ask before destructive edits, broad rewrites, publishing, deployment, external upload, or changes outside the selected workspace.
- Do not infer consent to compile, run, test, install, or publish from a request to write code.
- Never replay an operation after process interruption when its side-effect outcome is unknown.
- Treat model-generated code and repository-provided scripts as untrusted.
- Keep credentials out of project files, prompts, logs, and build artifacts.
- Do not grant a build process access to VIRUS credentials or unrelated user files.

## Implementation status

The initial Stage 1 foundation is now present in the repository:

- Project workspace domain contracts and path validation.
- Keystore-encrypted project metadata storage.
- Android Storage Access Framework tree provider for bounded directory listing and UTF-8 source-file reading/writing.
- Project registration and project-analysis entry points in the Android tools UI.
- Workspace services and the bounded project-understanding service exposed from `VirusApplication`.
- A rebuildable scanner that detects common project types and source languages, skips generated/dependency directories, and selects bounded source context.

This is a foundation, not a complete project editor. Stage 2 includes bounded project-tree inspection, project-type/language detection, selected source context, project-scoped assistant integration, and a bounded heuristic symbol/import index. The initial Source & Patch Engine now supports exact-text replacement previews, expected-occurrence checks, revision-bound application, and guarded restoration from a returned in-memory snapshot. An encrypted app-private snapshot store is wired into the patch engine. The original source is durably saved before a provider write begins; a successful write finalizes the snapshot with the resulting revision. If the provider reports an ambiguous write failure, the pending snapshot is retained and the operation is not replayed. Patch and restore approvals are short-lived, one-use grants bound to the workspace, path, source revision, exact content and operation kind. Restore is permitted only while the file still matches the revision created by the original patch. The engine APIs are present, but a dedicated Code Workshop preview/approval screen and registration of patch/restore operations in the central tool registry are still pending. Android SAF providers do not offer a portable atomic compare-and-swap for file writes; the provider checks the revision immediately before writing and treats post-open failures as ambiguous.

## Staged implementation

### Stage 1 — Architecture and workspace foundation (implemented; not build-verified)

- Define project, file, revision, capability, execution, diagnostic, and artifact contracts.
- Add a dedicated project workspace boundary and safe path handling.
- Add project metadata persistence and project discovery.
- Keep the implementation independent from any specific compiler or remote provider.

### Stage 2 — Project understanding foundation (partially implemented)
- Detect common project types and source languages from bounded project-tree inspection.
- Skip common generated/dependency directories and cap directory, file, depth, and source-context budgets.
- Select and read a bounded set of relevant UTF-8 project documents without executing project code.
- Show the analysis summary in the existing Code Workshop project list and persist detected project kind/inspection time.
- Added project-scoped assistant context for chat and voice: project-oriented questions receive bounded source excerpts when exactly one workspace is available or its name is explicitly mentioned; ambiguous multi-project requests ask the user to clarify.
- Project source excerpts are explicitly marked as untrusted data and are not treated as instructions.
- Added a bounded, rebuildable heuristic symbol/import index over source documents already selected by the scanner. It records declaration names/kinds/paths/line numbers and import targets for Kotlin/Java, Python, JavaScript/TypeScript, and C/C++.
- The assistant receives declaration/import summaries and a query-based shortlist of likely related files. Matching is lexical, not compiler-grade name resolution, and coverage is limited by the scanner source-context budget.
- Remaining: full-project incremental/persistent indexing, language-aware semantic resolution, structured patching, snapshots, and revision-aware change previews.

### Stage 3 — Source editing and assistant integration (foundation implemented; not build-verified)
- Feed bounded, relevant project context into the existing assistant/planner through an explicit project-scoped context boundary.
- Add exact-text patch preview with occurrence-count preconditions and a bounded output size.
- Bind previews to the revision read from the provider; re-read and validate content/revision before applying.
- Require an explicit approval signal at the engine boundary before any write.
- Return an original-content snapshot and support restoration only while the file still matches the revision produced by the patch.
- Added: an app-private, AES-GCM/Android-Keystore encrypted snapshot store with workspace-scoped reads, opaque IDs, bounded payloads, and atomic publication of each stored file. The patch engine now saves the original before writing and finalizes the snapshot with the applied revision. Pending snapshots remain when a write outcome is ambiguous; VIRUS must not replay that write. Added one-use, 90-second approval grants bound to workspace, path, original revision, exact original/proposed content and operation type. Added restore previews and guarded restore with a separate confirmation; later file edits block restoration. Remaining: dedicated preview/approval UI, central tool-registry integration for patch/restore, recovery UI for pending snapshots, and richer structured edits.

### Stage 4 — Toolchain and Terminal 2.0

- Add capability discovery and adapter contracts.
- Implement controlled execution and environment isolation.
- Add the first supported toolchain only after its execution boundary is established.

### Stage 5 — Build, diagnostics, and artifacts

- Add build orchestration, structured diagnostics, artifact validation, and retrieval.
- Keep build/test execution behind explicit authorization.

### Stage 6 — Autonomous developer workflow

- Integrate the complete edit/build/diagnose/repair/verify loop with persisted task checkpoints.
- Add bounded retries and evidence-based success criteria.
- Preserve approval, cancellation, recovery, and unknown-outcome protections.

## Non-goals for the first increment

- No unrestricted Android shell.
- No automatic execution of arbitrary repository scripts.
- No automatic publishing or deployment.
- No assumption that every toolchain runs on-device.
- No test, build, or CI execution as part of this architecture-only increment.
- No separate Code Workshop application.

## Completion standard

Code Workshop is not complete when it can merely generate source text. It is complete only when it can safely manage a real project, perform supported development operations, diagnose failures, and report verified outcomes with clear limits and provenance.
