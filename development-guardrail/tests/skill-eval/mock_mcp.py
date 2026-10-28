"""스킬 검증용 GSCode MCP mock 서버입니다.

배포 플랫폼의 MCP(`POST /mcp`, Stateless Streamable HTTP)와 같은 도구 목록(`tools.json`)을 보여 주고,
도구를 부르면 시나리오에 적은 응답을 돌려줍니다. 실제 서버처럼 응답 본문은 `structuredContent`와 같은 JSON을 글로도 담고,
필수 입력이 없거나 모르는 입력이 있거나 자료형·열거형이 맞지 않으면 `ERR-COMMON-01` 도구 오류를 줍니다.

시나리오(JSON)의 `tools`는 도구 이름별 응답입니다. 응답 하나는 아래 중 하나이고, 목록으로 주면 호출 순서대로 쓰며
목록이 끝나면 마지막 응답을 계속 씁니다. 목록 안에서 `when`(예: `{"projectId": 45}`)이 있는 응답은 입력이 맞을 때 먼저 씁니다.

- `{"data": ...}`: 성공. 본문은 `{"data": ...}`입니다.
- `{"body": {...}}`: 성공. 본문을 그대로 씁니다(`data`와 `truncated`가 함께 있는 목록 응답).
- `{"error": {"code", "message", ...}}`: 도구 오류(`isError: true`).
- `{"http": 401}`: 그 호출을 HTTP 상태 코드로 거절합니다.

응답 안의 자리표시는 입력값으로 바뀝니다. 입력이 없으면 null(글 안에서는 빈 글)입니다.
- `{{domain}}`: 이 호출의 입력, `{{create_project.name}}`: 그 도구를 마지막으로 부른 입력
- `{{templateId|1:frontend|2:fullstack}}`: 입력값을 다른 값으로 바꿔 씀

시나리오의 `unauthorized`가 true면 연결부터 모두 HTTP 401로 거절합니다(연결 토큰 없음).

실행: python mock_mcp.py <시나리오.json> [--port 8765]
"""

import argparse
import json
import re
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HERE = Path(__file__).resolve().parent
TOOLS = HERE / "tools.json"
# 실제 서버(Spring AI MCP)처럼 요청한 버전을 그대로 돌려줍니다. 모르는 버전이면 마지막 버전으로 답합니다.
PROTOCOL_VERSIONS = ["2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25"]


def load_tools():
    return json.loads(TOOLS.read_text(encoding="utf-8"))


class MockMcpServer:
    """시나리오 하나로 도는 mock 서버입니다. `calls`에 도구 호출을 순서대로 남깁니다."""

    def __init__(self, scenario, port=0, tools=None):
        self.scenario = scenario
        self.tools = tools if tools is not None else load_tools()
        self.calls = []
        self._counts = {}
        self._lock = threading.Lock()
        self._httpd = bind(("127.0.0.1", port), self._handler())
        self._thread = None

    @property
    def url(self):
        return f"http://127.0.0.1:{self._httpd.server_address[1]}/mcp"

    def start(self):
        self._thread = threading.Thread(target=self._httpd.serve_forever, daemon=True)
        self._thread.start()
        return self

    def stop(self):
        self._httpd.shutdown()
        self._httpd.server_close()

    def __enter__(self):
        return self.start()

    def __exit__(self, *exc):
        self.stop()

    def respond(self, name, arguments):
        """도구 호출 하나의 (HTTP 상태, 도구 결과)를 정하고 기록합니다. HTTP 상태가 200이 아니면 결과는 None입니다."""
        tool = next((t for t in self.tools if t["name"] == name), None)
        with self._lock:
            order = self._counts.get(name, 0)
            self._counts[name] = order + 1
            if tool is None:
                status, result, kind = 200, None, "unknown_tool"
            else:
                status, result, kind = self._result(tool, arguments, order)
            self.calls.append({"tool": name, "arguments": arguments, "order": order, "kind": kind, "status": status})
        return status, result

    def _result(self, tool, arguments, order):
        problem = input_problem(tool, arguments)
        if problem:
            return 200, tool_error("ERR-COMMON-01", problem, "도구 입력 스키마를 확인해 다시 요청하세요."), "input_error"
        wrong = [name for name, value in arguments.items() if not value_fits(tool["inputSchema"]["properties"][name], value)]
        if wrong:
            fields = [{"field": name, "reason": "형식이 올바르지 않습니다."} for name in wrong]
            hint = "입력값과 도구 스키마를 확인해 잘못된 값을 수정하세요."
            return 200, tool_error("ERR-COMMON-01", "잘못된 요청입니다.", hint, {"fields": fields}), "input_error"
        spec = self.scenario.get("tools", {}).get(tool["name"])
        if spec is None:
            # 시나리오가 정하지 않은 도구입니다. 실행 기록의 kind로 채점에서 따로 봅니다.
            return 200, tool_error("ERR-MCP-02", "이 시험에서 준비하지 않은 도구입니다.", "포털에서 확인하세요."), "unscripted"
        if isinstance(spec, list):
            matched = [s for s in spec if "when" in s and all(arguments.get(k) == v for k, v in s["when"].items())]
            plain = [s for s in spec if "when" not in s]
            spec = matched[0] if matched else plain[min(order, len(plain) - 1)]
        if "http" in spec:
            return spec["http"], None, f"http_{spec['http']}"
        if "error" in spec:
            error = spec["error"]
            return 200, tool_error(error["code"], error.get("message", ""), error.get("hint", ""), error), "error"
        context = {f"{c['tool']}.{k}": v for c in self.calls for k, v in c["arguments"].items()}
        body = fill(spec["body"] if "body" in spec else {"data": spec.get("data")}, {**context, **arguments})
        return 200, {"content": [{"type": "text", "text": dumps(body)}], "structuredContent": body, "isError": False}, "ok"

    def _handler(self):
        server = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_GET(self):
                self._send(405 if self.path == "/mcp" else 404)

            def do_DELETE(self):
                self._send(405)

            def do_POST(self):
                if self.path != "/mcp":
                    self._send(404)
                    return
                if server.scenario.get("unauthorized"):
                    self._unauthorized()
                    return
                length = int(self.headers.get("Content-Length") or 0)
                try:
                    message = json.loads(self.rfile.read(length) or b"null")
                except json.JSONDecodeError:
                    self._send(400, rpc_error(None, -32700, "Parse error"))
                    return
                if not isinstance(message, dict) or "method" not in message:
                    self._send(400, rpc_error(None, -32600, "Invalid Request"))
                    return
                if "id" not in message:
                    self._send(202)
                    return
                status, reply = server.reply(message)
                if status == 401:
                    self._unauthorized()
                else:
                    self._send(status, reply)

            def _unauthorized(self):
                host = self.headers.get("Host", "127.0.0.1")
                challenge = f'Bearer resource_metadata="http://{host}/.well-known/oauth-protected-resource/mcp"'
                self._send(401, headers={"WWW-Authenticate": challenge})

            def _send(self, status, body=None, headers=None):
                data = dumps(body).encode("utf-8") if body is not None else b""
                self.send_response(status)
                for key, value in (headers or {}).items():
                    self.send_header(key, value)
                if body is not None:
                    self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

        return Handler

    def reply(self, message):
        """JSON-RPC 요청 하나에 (HTTP 상태, 응답)을 돌려줍니다."""
        method, rid, params = message["method"], message["id"], message.get("params") or {}
        if method == "initialize":
            requested = params.get("protocolVersion")
            version = requested if requested in PROTOCOL_VERSIONS else PROTOCOL_VERSIONS[-1]
            result = {
                "protocolVersion": version,
                "capabilities": {"tools": {"listChanged": False}},
                "serverInfo": {"name": "gscode", "version": "mock"},
            }
        elif method == "ping":
            result = {}
        elif method == "tools/list":
            result = {"tools": self.tools}
        elif method == "tools/call":
            status, result = self.respond(params.get("name"), params.get("arguments") or {})
            if status != 200:
                return status, None
            if result is None:
                return 200, rpc_error(rid, -32602, f"Unknown tool: {params.get('name')}")
        else:
            return 200, rpc_error(rid, -32601, f"Method not found: {method}")
        return 200, {"jsonrpc": "2.0", "id": rid, "result": result}


def bind(address, handler, attempts=5):
    """포트를 엽니다. Windows에서 드물게 bind가 일시 오류(WinError 10014)를 내므로 몇 번 다시 시도합니다."""
    for attempt in range(attempts):
        try:
            return ThreadingHTTPServer(address, handler)
        except OSError:
            if attempt == attempts - 1:
                raise
            time.sleep(0.5)


def input_problem(tool, arguments):
    """실제 서버(McpToolExecutor)와 같은 입력 검사입니다. 문제가 없으면 None입니다."""
    schema = tool["inputSchema"]
    missing = [name for name in schema.get("required", []) if arguments.get(name) is None]
    if missing:
        return "필수 입력이 없습니다: " + ", ".join(missing)
    unknown = [name for name in arguments if name not in schema.get("properties", {})]
    if unknown:
        return "알 수 없는 입력입니다: " + ", ".join(unknown)
    return None


PLACEHOLDER = re.compile(r"\{\{([\w.]+)((?:\|[^|}]*)*)\}\}")


def value_fits(schema, value):
    """입력값이 스키마의 자료형·열거형에 맞는지 봅니다.

    실제 서버는 경로·쿼리 값을 글로 받아 바꾸고(Spring), 본문은 Jackson이 읽습니다. 그래서 숫자 모양의 글(`"45"`)은
    정수로, 숫자는 글로 받아 주는 것으로 보고, 숫자가 아닌 글이나 열거형에 없는 값만 거절합니다.
    """
    if value is None:
        return True
    kind = schema.get("type")
    if "enum" in schema:
        return isinstance(value, str) and value in schema["enum"]
    if kind == "string":
        return isinstance(value, (str, int, float)) and not isinstance(value, bool)
    if kind in ("integer", "number"):
        if isinstance(value, bool):
            return False
        if isinstance(value, str):
            return re.fullmatch(r"-?\d+" if kind == "integer" else r"-?\d+(\.\d+)?", value.strip()) is not None
        return isinstance(value, int) or (isinstance(value, float) and (kind == "number" or value.is_integer()))
    if kind == "boolean":
        return isinstance(value, bool) or value in ("true", "false")
    if kind == "array":
        return isinstance(value, list) and all(value_fits(schema.get("items", {}), item) for item in value)
    if kind == "object":
        return isinstance(value, dict)
    return True


def fill(value, arguments):
    """응답 안의 자리표시를 입력값으로 바꿉니다(맨 위 설명)."""
    if isinstance(value, dict):
        return {key: fill(item, arguments) for key, item in value.items()}
    if isinstance(value, list):
        return [fill(item, arguments) for item in value]
    if not isinstance(value, str):
        return value

    def resolve(match):
        found = arguments.get(match.group(1))
        mapping = dict(pair.split(":", 1) for pair in match.group(2).split("|")[1:])
        return mapping.get(str(found), found) if mapping else found

    whole = PLACEHOLDER.fullmatch(value)
    if whole:
        return resolve(whole)
    return PLACEHOLDER.sub(lambda m: "" if resolve(m) is None else str(resolve(m)), value)


def tool_error(code, message, hint, extra=None):
    """실제 서버(McpResponsePolicy.error)와 같은 모양의 도구 오류입니다."""
    error = {"code": code, "message": message, "hint": hint, "retryable": False}
    for key in ("retryable", "portalUrl", "retryAfterSeconds", "fields"):
        if extra and key in extra:
            error[key] = extra[key]
    body = {"error": error}
    return {"content": [{"type": "text", "text": f"{code} {message}\n{dumps(body)}"}], "structuredContent": body, "isError": True}


def rpc_error(rid, code, message):
    return {"jsonrpc": "2.0", "id": rid, "error": {"code": code, "message": message}}


def dumps(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def main():
    parser = argparse.ArgumentParser(description="스킬 검증용 GSCode MCP mock 서버")
    parser.add_argument("scenario", type=Path, help="도구별 응답을 적은 시나리오 JSON")
    parser.add_argument("--port", type=int, default=8765)
    args = parser.parse_args()
    server = MockMcpServer(json.loads(args.scenario.read_text(encoding="utf-8")), args.port)
    print(server.url, flush=True)
    try:
        server._httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        for call in server.calls:
            print(dumps(call), file=sys.stderr)


if __name__ == "__main__":
    main()
