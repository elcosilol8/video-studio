# 53 — Thin MCP server

Status: implemented in this lane, pending integration review.

## What it is

A dependency-free Model Context Protocol server over stdio JSON-RPC 2.0,
exposing 11 safe operations over the engine. It exists so an AI agent can
inspect presets, validate scenes/scripts, estimate cost, and request render
*plans* — without ever gaining filesystem, process, or network authority.

## Operations

| Tool | Risk | Purpose |
|---|---|---|
| `engine_info` | READ_ONLY | Identity, protocol versions, active policy |
| `preset_list` | STATE_READ | Built-in composition presets |
| `preset_describe` | STATE_READ | One preset plus a starter scene |
| `scene_validate` | READ_ONLY | Every scene problem plus derived facts |
| `render_estimate` | READ_ONLY | Frames, pixel work, rough encode size |
| `render_plan` | WORKSPACE_WRITE | Bloodmotion invocation plan (executes nothing) |
| `html_generate` | WORKSPACE_WRITE | Deterministic seek(t) HTML for a scene |
| `script_check` | READ_ONLY | Parse + static check, no execution |
| `script_run` | READ_ONLY | One deterministic frame, command summary |
| `cache_key` | READ_ONLY | Content cache key for scene + pin + encode |
| `audit_recent` | STATE_READ | Recent call outcomes (never arguments) |

## Design decisions

- **Own JSON + JSON-RPC**: no serialization dependency, insertion-ordered
  objects, duplicate-key rejection, precise offsets, canonical form for
  hashing. Batch requests are rejected (MCP forbids them).
- **Closed schemas**: every tool declares a JSON-Schema subset; unknown
  fields are validation errors with per-field paths in `data.issues`.
- **Permissions before validation**: allowlist/denylist plus a risk ceiling
  (`readOnly` / `standard` / `full` presets). A denied tool leaks nothing
  about its argument shape and is hidden from `tools/list`.
- **Workspace path guard**: path arguments must be plain relative paths;
  absolute paths, `..`, hidden segments, and backslashes are rejected.
- **Rate limit + audit ring**: sliding-window limiter with injectable clock;
  bounded audit of tool/risk/outcome, arguments never stored.
- **Typed errors**: standard JSON-RPC codes plus `-32001` permission,
  `-32002` tool not found, `-32003` validation, `-32004` rate limited,
  `-32005` not initialized.
- **Generated skill doc**: `McpSkillDocGenerator` renders the agent-facing
  SKILL.md from the live registry, so docs cannot drift from the tools.

## Lifecycle

`initialize` (version negotiation: echo supported, else answer latest) →
`notifications/initialized` → `tools/list` / `tools/call` / `ping`.
Calls before `initialize` fail with `-32005`. Malformed lines get error
replies and never kill the stdio loop.

## Files

- `core/engine/.../mcp/JsonValue.kt` — JSON model, parser, writer
- `core/engine/.../mcp/JsonRpc.kt` — JSON-RPC 2.0 codec, error codes
- `core/engine/.../mcp/McpSchema.kt` — schema subset + validator
- `core/engine/.../mcp/McpPermissions.kt` — policy, path guard, rate limit, audit
- `core/engine/.../mcp/McpTools.kt` — registry and the 11 tools
- `core/engine/.../mcp/McpServer.kt` — server, transport, skill-doc generator
- `core/engine/.../mcp/Sha256.kt` — pure-Kotlin SHA-256

## Limits

Synchronous and single-threaded by design (stdio is sequential). No
resources/prompts/sampling surface. `render_plan` output must be executed
by the host only after binary-pin verification and operator approval.
