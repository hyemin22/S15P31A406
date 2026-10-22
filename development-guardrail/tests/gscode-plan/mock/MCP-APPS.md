# GSCode MCP Apps local mock (experimental)

Use `node mock/apps-server.mjs` as a separate MCP server in Claude/Codex Desktop. This preserves `mock/server.mjs` and its existing nine-tool regression tests.

The experimental server exposes `open_planning_ui` (tenth tool) with `_meta.ui.resourceUri=ui://gscode/planning/index.html`, plus `resources/list` and `resources/read`. The returned HTML implements interactive choices, previews and required red asterisks.

**Scope and limitations:** An MCP Apps-capable host can render the HTML returned by this tool, but Claude Desktop Code and Codex Desktop host support must be tested independently. The page is currently self-contained; it does not send approved choices back through the MCP Apps host bridge and does not call `create_project`. JSON/PLAN download buttons are local-browser prototypes. The UI blocks navigation where required checks are missing, but server-side enforcement is not implemented. No real network, SSO, GitLab or data access.

To test MCP protocol using the included Python client, send `initialize`, `tools/list`, `resources/read` for `ui://gscode/planning/index.html`, and `tools/call` for `open_planning_ui`.
