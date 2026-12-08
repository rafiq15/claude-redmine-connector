# Redmine MCP Server (read-only)

A small Java 21 / Spring Boot MCP server that lets Claude Desktop work with Redmine over stdio.
**Read-only by default**: it only issues HTTP `GET`. Editing issues is opt-in (see [Write access](#write-access)).
There is no generic API tool; the only writes are the four issue tools below, each needing confirmation.

## Tools

Read tools (always available):

| Tool | Parameters |
|------|-----------|
| `get_projects` | `limit` (1-100, default 25), `offset` (default 0) |
| `get_project_by_id` | `id` (required; numeric ID or identifier) |
| `get_issues` | `project_id`, `status` (`open` default, `closed`, `*`, or numeric status ID), `limit`, `offset` |
| `get_issue_by_id` | `id` (required), `include` (optional: `journals,children,attachments,relations,changesets,watchers`) |
| `get_issue_statuses` | – (IDs for `status_id`) |
| `get_trackers` | – |
| `get_priorities` | – (IDs for `priority_id`) |
| `get_project_members` | `project_id` (required), `limit`, `offset` (user IDs for `assigned_to_id`) |
| `get_custom_fields` | – (admin-only in Redmine) |
| `get_project_versions` | `project_id` (required) (version IDs for `fixed_version_id`) |

Write tools (only listed when `redmine.write-enabled=true`):

| Tool | Parameters |
|------|-----------|
| `create_issue` | `project_id`, `subject` (required); optional `description`, `tracker_id`, `status_id`, `priority_id`, `assigned_to_id`, `start_date`, `due_date`, `done_ratio`, `parent_issue_id` (link under a story), `fixed_version_id` (target version), `estimated_hours`, `custom_fields` |
| `update_issue` | `id` (required) plus at least one of `status_id`, `assigned_to_id` (0 = unassign), `priority_id`, `tracker_id`, `done_ratio` (0-100), `start_date`, `due_date` (YYYY-MM-DD), `subject`, `description`, `notes`, `parent_issue_id` (0 = remove parent), `fixed_version_id` (0 = clear), `estimated_hours`, `custom_fields` |

`custom_fields` is a list like `[{"id": 12, "value": "1"}]`. Find a field's ID in `get_issue_by_id`'s `custom_fields`
(id + name), or with `get_custom_fields` (Redmine allows that one for administrators only).
| `add_issue_comment` | `id`, `notes` (both required) |
| `delete_issue` | `id` (required). Permanent. |

Every write tool also takes `confirmation_token` (see below).

Results are the Redmine JSON response (after a write, the updated issue). Errors (bad parameters, Redmine validation messages, 401/403/404, unreachable Redmine) are returned as tool errors with a readable message.

## Write access

Off by default. To enable, set `redmine.write-enabled=true` in `application.properties`, or the environment variable
`REDMINE_WRITE_ENABLED=true`, or pass `--redmine.write-enabled=true`, then restart the server.

- **Two-step confirmation (enforced by the server).** The first call to any write tool changes nothing: it validates the
  request, looks up the real issue, and returns a preview plus a one-time `confirmation_token` (valid 5 minutes).
  Claude must show the preview to you and ask. Only if you say yes does it repeat the call with the token. The write
  runs only if the token is valid, unused, and the arguments are identical to the previewed ones. If you say no, Claude
  simply doesn't make the second call, so nothing happens.
- Limit of this design: MCP `2024-11-05` lets a server only *require* the second step, not prove a human typed "yes".
  Claude Desktop's own per-tool approval prompt (don't choose "always allow" for the write tools) is the hard human gate.
- When disabled, the write tools are not even listed, and calls to them are rejected.
- Redmine still enforces the API key user's permissions.
- Every write is logged to stderr (tool, issue number, changed field names; never the key or comment text).
- The write tool descriptions tell Claude to confirm with you first, and Claude Desktop asks for approval per tool call.
- Try it on a sandbox project/issue first.

## Prerequisites

- Java 21
- A Redmine instance with **Administration → Settings → API → Enable REST web service** turned on
- A Redmine API key (My account → API access key)

Maven is not required; the included wrapper (`mvnw` / `mvnw.cmd`) downloads it.

## Configuration

Settings live in `src/main/resources/application.properties`:

```properties
redmine.url=${REDMINE_URL:http://localhost:3000}
redmine.api-key=${REDMINE_API_KEY:}
```

Each property defaults to the environment variable of the same name, so either:

- set the environment variables `REDMINE_URL` (default `http://localhost:3000`) and `REDMINE_API_KEY` (**required**), or
- replace the placeholder with a literal value in the properties file.

Avoid committing a real API key: it would be baked into the JAR. Instead, put an `application.properties` containing just
`redmine.api-key=...` in the directory you run `java -jar` from; it overrides the packaged one. Command-line overrides also work:
`java -jar ... --redmine.api-key=your_key`.

The server exits with an error on stderr if the key is missing or the URL is invalid.

## Build

```bash
./mvnw clean package        # Linux/macOS
mvnw.cmd clean package      # Windows
```

Output: `target/redmine-mcp-server-1.0.0.jar`

## Run

```bash
REDMINE_URL=http://localhost:3000 REDMINE_API_KEY=your_key java -jar target/redmine-mcp-server-1.0.0.jar
```

PowerShell:

```powershell
$env:REDMINE_API_KEY = "your_key"; java -jar target\redmine-mcp-server-1.0.0.jar
```

The server speaks JSON-RPC 2.0 (MCP `2024-11-05`) on stdin/stdout, one JSON message per line. Logs go to stderr only.

## Claude Desktop configuration

Edit `claude_desktop_config.json` (Settings → Developer → Edit Config) and restart Claude Desktop:

```json
{
  "mcpServers": {
    "redmine": {
      "command": "java",
      "args": ["-jar", "D:\\AI_ML\\redmine\\target\\redmine-mcp-server-1.0.0.jar"],
      "env": {
        "REDMINE_URL": "http://localhost:3000",
        "REDMINE_API_KEY": "your_redmine_api_key"
      }
    }
  }
}
```

Use the absolute path to the JAR (on Windows, escape backslashes or use forward slashes). If `java` is not on Claude Desktop's PATH, use the full path to the Java 21 executable as `command`.

## Layout

```
src/main/java/com/ainexus/redmine/mcp/
  RedmineMcpApplication  Spring Boot entry point
  McpRunner              wiring + startup, keeps stdout clean
  McpServer              JSON-RPC / MCP stdio loop
  RedmineTools           the four tools: schemas, validation, dispatch
  RedmineClient          GET-only Redmine HTTP client
  RedmineConfig          environment variable loading/validation
  ToolException          tool-level error
```
