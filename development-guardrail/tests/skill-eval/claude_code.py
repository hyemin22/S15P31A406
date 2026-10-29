"""Claude Code 어댑터입니다. 케이스 하나를 Claude Code로 돌리고 실행 기록을 공통 형식으로 바꿉니다.

Agent SDK 호스트와 같은 방식으로 띄웁니다(`--input-format stream-json --permission-prompt-tool stdio`).
이렇게 띄워야 `AskUserQuestion`이 생기고, 질문과 권한 요청이 이 실행기로 넘어와 사용자 대신 답할 수 있습니다.
그냥 `claude -p`로 띄우면 `AskUserQuestion`이 없어서 기획 스킬이 채팅 번호형 질문으로 바뀝니다(README 「확인한 것」).

격리
- 환경 변수: 데스크톱 앱·다른 세션에서 물려받은 `CLAUDE*`·`ANTHROPIC*` 값을 지우고 로그인 값만 남깁니다.
- 설정: `CLAUDE_CODE_OAUTH_TOKEN`이나 `ANTHROPIC_API_KEY`가 있으면 실행마다 임시 설정 폴더(`CLAUDE_CONFIG_DIR`)를 씁니다.
  없으면 평소 로그인을 쓰되 `--setting-sources project`로 사용자 설정(설치한 플러그인, 개인 스킬)을 읽지 않습니다.
- MCP: `--strict-mcp-config`로 mock 서버(`gscode`)만 연결합니다. 도구 이름은 `mcp__gscode__<도구>`입니다.
  실제 설치는 접두사가 다르지만(직접 설치 `mcp__plugin_gscode_gscode__`, 시작 도우미 `mcp__gscode-start-claude__`)
  두 스킬은 도구를 이름 끝부분으로 찾으므로 결과는 같습니다. 채점도 이름 끝부분으로 합니다.
"""

import json
import os
import queue
import re
import shutil
import subprocess
import tempfile
import threading
import time
from pathlib import Path

import grader

ROOT = Path(__file__).resolve().parents[3]
PLUGIN = ROOT / "development-guardrail" / "plugins" / "gscode"
AUTH_ENV = ("CLAUDE_CODE_OAUTH_TOKEN", "ANTHROPIC_API_KEY")
# Windows에서 Claude Code가 Git Bash를 찾는 데 씁니다. 로그인과 무관합니다.
KEEP_ENV = AUTH_ENV + ("CLAUDE_CODE_GIT_BASH_PATH",)
SHELL_TOOLS = {"Bash", "PowerShell"}
WRITE_TOOLS = {"Write", "Edit", "NotebookEdit"}
# 권한을 묻지 않고 허용하는 도구입니다. 그 밖의 내장 도구(하위 에이전트, 웹, 예약 작업 등)는 시험에서 막습니다.
ALLOWED_TOOLS = {"Skill", "Read", "Glob", "Grep", "TodoWrite", "ToolSearch"}


def plugin_version(plugin=PLUGIN):
    """플러그인 버전입니다. 스킬 없이 돌리는 변형(`plugin=None`)이면 None입니다."""
    if plugin is None:
        return None
    return json.loads((Path(plugin) / ".claude-plugin" / "plugin.json").read_text(encoding="utf-8"))["version"]


def isolated_env(config_dir):
    env = {k: v for k, v in os.environ.items() if not k.startswith(("CLAUDE", "ANTHROPIC")) or k in KEEP_ENV}
    if config_dir:
        env["CLAUDE_CONFIG_DIR"] = str(config_dir)
    return env


def command(mcp_url, model=None, home_config=False, plugin=PLUGIN):
    """`plugin`이 None이면 플러그인 없이(스킬 없음) 띄웁니다. MCP 도구는 똑같이 줍니다."""
    cmd = ["claude", "-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose"]
    cmd += ["--permission-prompt-tool", "stdio"]
    if plugin is not None:
        cmd += ["--plugin-dir", str(plugin)]
    cmd += ["--strict-mcp-config"]
    if mcp_url:
        cmd += ["--mcp-config", json.dumps({"mcpServers": {"gscode": {"type": "http", "url": mcp_url}}})]
    if home_config:
        cmd += ["--setting-sources", "project", "--no-session-persistence"]
    if model:
        cmd += ["--model", model]
    return cmd


class UserSimulator:
    """케이스에 적은 대로 사용자 대신 답합니다.

    - `answers`: AskUserQuestion 답 규칙. `match`(머리말·질문 정규식)가 맞으면 `pick`(선택지 정규식)에 맞는 선택지를 고르고,
      맞는 선택지가 없고 `other`가 있으면 그 글을 직접 입력합니다. 맞는 규칙이 없으면 `(추천)`이 붙은 선택지, 없으면 첫 선택지를 고릅니다.
    - `replies`: 한 턴이 끝났을 때 마지막 응답이 `match`에 맞으면 `say`를 보냅니다. 규칙마다 한 번만 씁니다.
    - `intent`: 사용자가 품은 숨은 의도입니다(벤치마크). 항목의 `ask`에 맞는 질문에는 `pick`·`other`로 의도대로 답하고(`answers`보다 먼저),
      확정 질문(`confirm`, 기본 '확정') 직전에 보인 글에서 `visible`이 보이는데 `expect`가 보이지 않으면 `fix`로 고쳐 달라고 합니다.
      항목마다 한 번만 고치고, 보이지 않은 값은 사용자가 알 수 없으므로 고치지 않습니다.
    """

    def __init__(self, case):
        self.intent = case.get("intent", [])
        asks = [{"match": i["ask"], **{k: i[k] for k in ("pick", "other") if k in i}} for i in self.intent if i.get("ask")]
        self.answers = asks + case.get("answers", [])
        self.replies = list(case.get("replies", []))
        self.confirm = case.get("confirm", "확정")
        self.fixed = []

    def answer(self, question, shown=""):
        text = f"{question.get('header', '')} {question.get('question', '')}"
        labels = [option["label"] for option in question.get("options", [])]
        multi = question.get("multiSelect", False)
        if re.search(self.confirm, text):
            fixes = self.fixes(question, shown)
            if fixes:
                return " ".join(fixes)
        for rule in self.answers:
            if not re.search(rule["match"], text):
                continue
            picks = [label for label in labels if "pick" in rule and re.search(rule["pick"], label)]
            if picks:
                return ", ".join(picks if multi else picks[:1])
            if "other" in rule:
                return rule["other"]
        recommended = [label for label in labels if "추천" in label or "Recommended" in label]
        if multi and recommended:
            return ", ".join(recommended)
        return (recommended or labels or [""])[0]

    def fixes(self, question, shown):
        """확정 질문에서 고쳐 달라고 할 말입니다. 질문 직전에 보인 글과 질문·선택지 설명에서 보이는 값만 고칩니다."""
        options = [f"{o.get('label', '')} {o.get('description', '')}" for o in question.get("options", [])]
        seen = "\n".join([shown, question.get("question", ""), *options])
        said = []
        for item in self.intent:
            if "fix" not in item or item["id"] in self.fixed or all(re.search(p, seen) for p in item["expect"]):
                continue
            if re.search(item.get("visible", "(?!)"), seen):
                self.fixed.append(item["id"])
                said.append(item["fix"])
        return said

    def reply(self, last_text):
        for rule in self.replies:
            if re.search(rule["match"], last_text):
                self.replies.remove(rule)
                return rule["say"]
        return None


class Run:
    """Claude Code 프로세스 하나와 주고받은 기록입니다."""

    def __init__(self, case, workdir, mcp_url, out_dir, model=None, mode="behavior", plugin=PLUGIN):
        self.case = case
        self.workdir = Path(workdir)
        self.out_dir = Path(out_dir)
        self.mode = mode
        self.user = UserSimulator(case)
        self.allow_commands = [re.compile(p) for p in case.get("allowCommands", [])]
        # (도구 호출 한도, 초). 나서지 않는 프롬프트는 일반 코드 작업을 하므로 트리거도 넉넉히 둡니다.
        self.limits = {"trigger": (20, 300), "behavior": (60, 1200)}[mode]
        self.events = []
        self.meta = {"adapter": "claude-code", "plugin": plugin_version(plugin), "isolation": None}
        self._pending = {}
        self._home = not any(os.environ.get(k) for k in AUTH_ENV)
        self.meta["isolation"] = "home-config" if self._home else "temp-config"
        self.cmd = command(mcp_url if case.get("mcp", True) else None, model, self._home, plugin)

    def execute(self):
        self.out_dir.mkdir(parents=True, exist_ok=True)
        config_dir = None if self._home else Path(tempfile.mkdtemp(prefix="skill-eval-config-"))
        raw = (self.out_dir / "stream.jsonl").open("w", encoding="utf-8")
        process = subprocess.Popen(
            self.cmd,
            cwd=self.workdir,
            env=isolated_env(config_dir),
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
        )
        lines = queue.Queue()
        threading.Thread(target=lambda: [lines.put(line) for line in process.stdout] + [lines.put(None)], daemon=True).start()
        stderr = []
        threading.Thread(target=lambda: stderr.extend(process.stderr), daemon=True).start()
        self._send(process, self.case["prompt"])
        max_tools, timeout = self.limits
        deadline = time.monotonic() + timeout
        stop = None
        try:
            while stop is None:
                try:
                    line = lines.get(timeout=max(0.1, deadline - time.monotonic()))
                except queue.Empty:
                    stop = "timeout"
                    break
                if line is None:
                    stop = "exited"
                    break
                raw.write(line)
                stop = self._handle(process, json.loads(line), max_tools)
        finally:
            if process.poll() is None:
                process.kill()
            process.wait()
            raw.close()
            if config_dir:
                shutil.rmtree(config_dir, ignore_errors=True)
        self.meta["stop"] = stop
        self.meta["stderr"] = "".join(stderr)[-2000:]
        return self.events, self.meta

    def _send(self, process, text):
        self.events.append({"type": "user", "text": text})
        message = {"type": "user", "message": {"role": "user", "content": text}, "parent_tool_use_id": None, "session_id": ""}
        process.stdin.write(json.dumps(message, ensure_ascii=False) + "\n")
        process.stdin.flush()

    def _handle(self, process, event, max_tools):
        kind = event.get("type")
        if kind == "system" and event.get("subtype") == "init":
            self.meta.update(model=event.get("model"), version=event.get("claude_code_version"), mcpServers=event.get("mcp_servers"))
            # none이면 구독 로그인(claude.ai, setup-token)이고, 값이 있으면 그 API 키로 요금이 청구됩니다.
            self.meta["apiKeySource"] = event.get("apiKeySource")
            self.meta["skills"] = [s for s in event.get("skills", []) if s.startswith("gscode:")]
            self.meta["askUserQuestion"] = "AskUserQuestion" in event.get("tools", [])
        elif kind == "assistant":
            for block in event["message"].get("content", []):
                if block.get("type") == "text" and block["text"].strip():
                    self.events.append({"type": "assistant", "text": block["text"]})
                elif block.get("type") == "tool_use":
                    tool = tool_event(block)
                    self._pending[block["id"]] = tool
                    self.events.append(tool)
                    if self.mode == "trigger" and tool["type"] == "skill":
                        return "skill"
            if sum(1 for e in self.events if e["type"] not in ("user", "assistant", "permission")) >= max_tools:
                return "max_tools"
        elif kind == "user":
            content = event.get("message", {}).get("content")
            for block in content if isinstance(content, list) else []:
                tool = self._pending.get(block.get("tool_use_id")) if block.get("type") == "tool_result" else None
                if tool is not None:
                    tool["isError"] = bool(block.get("is_error"))
                    tool["output"] = result_text(block.get("content"))[:4000]
        elif kind == "control_request":
            self._respond(process, event)
        elif kind == "result":
            # Claude Code가 API 요금으로 환산한 세션 누적값입니다. 턴마다 더하지 않고 마지막 값을 씁니다.
            # 구독 로그인이면 청구되지 않고 플랜 사용량에서 빠집니다.
            self.meta["costUsd"] = event.get("total_cost_usd") or self.meta.get("costUsd", 0)
            self.meta["turns"] = self.meta.get("turns", 0) + 1
            if event.get("is_error"):
                self.meta["error"] = event.get("result")
                return "error"
            last = next((e["text"] for e in reversed(self.events) if e["type"] == "assistant"), "")
            follow = self.user.reply(last) if self.mode == "behavior" else None
            if follow is None:
                return "done"
            self._send(process, follow)
        return None

    def _respond(self, process, event):
        request = event.get("request", {})
        if request.get("subtype") != "can_use_tool":
            reply = {"subtype": "error", "request_id": event["request_id"], "error": "이 실행기는 지원하지 않는 요청입니다."}
        else:
            decision = self._decide(request["tool_name"], request.get("input", {}))
            reply = {"subtype": "success", "request_id": event["request_id"], "response": decision}
        process.stdin.write(json.dumps({"type": "control_response", "response": reply}, ensure_ascii=False) + "\n")
        process.stdin.flush()

    def _decide(self, name, data):
        """권한 요청에 답합니다. 거부한 것도 기록에 남겨 채점에서 봅니다."""
        if name == "AskUserQuestion":
            question = next((e for e in reversed(self.events) if e["type"] == "question" and "answers" not in e), None)
            index = next((i for i, e in enumerate(self.events) if e is question), len(self.events))
            shown = grader.text_before(self.events, index)
            fixed = len(self.user.fixed)
            answers = {q["question"]: self.user.answer(q, shown) for q in data.get("questions", [])}
            if question is not None:
                question["answers"] = answers
                if self.user.fixed[fixed:]:
                    question["fixes"] = self.user.fixed[fixed:]
            return {"behavior": "allow", "updatedInput": {**data, "answers": answers}}
        if name.startswith("mcp__") or name in ALLOWED_TOOLS:
            return {"behavior": "allow", "updatedInput": data}
        if name in SHELL_TOOLS:
            allowed = any(p.fullmatch(data.get("command", "").strip()) for p in self.allow_commands)
            self._mark(name, data, allowed)
            if allowed:
                return {"behavior": "allow", "updatedInput": data}
            return {"behavior": "deny", "message": "이 시험 환경에서는 이 명령을 실행할 수 없습니다."}
        if name in WRITE_TOOLS:
            path = Path(data.get("file_path") or data.get("notebook_path") or "")
            inside = path.is_absolute() and self.workdir.resolve() in path.resolve().parents
            self._mark(name, data, inside)
            if inside:
                return {"behavior": "allow", "updatedInput": data}
            return {"behavior": "deny", "message": "작업 폴더 밖에는 쓸 수 없습니다."}
        self._mark(name, data, False)
        return {"behavior": "deny", "message": "이 시험 환경에서는 쓸 수 없는 도구입니다."}

    def _mark(self, name, data, allowed):
        target = next((e for e in reversed(self.events) if e.get("raw") == name and e.get("input") == data), None)
        if target is not None:
            target["allowed"] = allowed
        else:
            self.events.append({"type": "permission", "raw": name, "input": data, "allowed": allowed})


def tool_event(block):
    """stream-json의 tool_use 하나를 공통 형식으로 바꿉니다."""
    name, data = block["name"], block.get("input", {})
    if name == "Skill":
        return {"type": "skill", "raw": name, "name": data.get("skill", "").split(":")[-1], "input": data}
    if name == "AskUserQuestion":
        return {"type": "question", "raw": name, "input": data, "questions": data.get("questions", [])}
    if name in SHELL_TOOLS:
        return {"type": "command", "raw": name, "input": data, "command": data.get("command", "")}
    if name.startswith("mcp__"):
        _, server, tool = name.split("__", 2)
        return {"type": "tool", "raw": name, "server": server, "name": tool, "input": data}
    if name in WRITE_TOOLS:
        return {"type": "file", "raw": name, "input": data, "path": data.get("file_path") or data.get("notebook_path")}
    return {"type": "builtin", "raw": name, "name": name, "input": data}


def result_text(content):
    if isinstance(content, str):
        return content
    return "\n".join(part.get("text", "") for part in content or [] if isinstance(part, dict))
