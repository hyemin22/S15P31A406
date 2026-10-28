"""스킬 검증 실행기 자체를 확인합니다. 모델을 부르지 않습니다.

- mock 서버의 도구 목록(`tools.json`)이 배포 플랫폼 백엔드의 `@McpApi`와 같은지
- mock 서버가 실제 서버와 같은 모양으로 응답하고, 호출 순서별 응답과 HTTP 401을 돌려주는지
- 케이스·기본 응답이 도구 목록과 채점기에 맞는지
- 어댑터의 기록 변환·사용자 대신 답하기·권한 판단과 채점·집계

실행: python -m unittest discover -s development-guardrail/tests/skill-eval
"""

import json
import re
import tempfile
import unittest
import unittest.mock
import urllib.error
import urllib.request
from pathlib import Path

import backend_tools
import claude_code
import grader
import run
import mock_mcp
from mock_mcp import MockMcpServer, load_tools

HERE = Path(__file__).resolve().parent
CHECKS = {"skill", "noSkill", "called", "notCalled", "maxCalls", "calledBefore", "calledAfterAnswer", "askedBefore",
          "claimRequires", "fileContains", "inputWithout", "textAny", "textNone", "noCommand", "file"}


def post(url, message):
    request = urllib.request.Request(url, json.dumps(message).encode("utf-8"), {"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(request) as response:
            body = response.read()
            return response.status, json.loads(body) if body else None, dict(response.headers)
    except urllib.error.HTTPError as error:
        with error:
            return error.code, None, dict(error.headers)


def call(url, name, arguments, rid=1):
    status, body, _ = post(url, {"jsonrpc": "2.0", "id": rid, "method": "tools/call", "params": {"name": name, "arguments": arguments}})
    return status, body and body["result"]


class ToolContractTest(unittest.TestCase):
    def test_도구_목록이_백엔드와_같다(self):
        expected = backend_tools.render(backend_tools.read_tools())
        self.assertEqual(
            (HERE / "tools.json").read_text(encoding="utf-8"),
            expected,
            "배포 플랫폼의 MCP 도구가 바뀌었습니다. python backend_tools.py --write로 tools.json을 다시 만드세요.",
        )

    def test_두_스킬이_쓰는_도구가_모두_있다(self):
        names = {t["name"] for t in load_tools()}
        deploy = (claude_code.PLUGIN / "skills" / "gscode-deploy" / "references" / "mcp-tools.md").read_text(encoding="utf-8")
        used = set(re.findall(r"^\| `([a-z_]+)` \| [A-Z]+-\d+", deploy, re.M))
        used.discard("get_check_results")
        used.discard("list_my_deployments")
        plan = {"search_similar_projects", "list_projects", "list_data_sources", "list_templates", "get_rules", "get_rule",
                "check_project_name", "create_project", "get_project"}
        self.assertEqual((used | plan) - names, set())


class MockServerTest(unittest.TestCase):
    def test_초기화하면_요청한_버전을_돌려주고_알림은_202로_받는다(self):
        with MockMcpServer({"tools": {}}) as mock:
            status, body, _ = post(mock.url, {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-03-26"}})
            self.assertEqual((status, body["result"]["protocolVersion"]), (200, "2025-03-26"))
            self.assertEqual(body["result"]["serverInfo"]["name"], "gscode")
            self.assertEqual(post(mock.url, {"jsonrpc": "2.0", "method": "notifications/initialized"})[0], 202)
            _, tools, _ = post(mock.url, {"jsonrpc": "2.0", "id": 2, "method": "tools/list"})
            self.assertEqual(len(tools["result"]["tools"]), len(load_tools()))

    def test_성공_응답은_실제_서버처럼_본문을_글과_structuredContent에_담는다(self):
        with MockMcpServer({"tools": {"get_project": {"data": {"projectId": "{{projectId}}", "name": "앱 {{projectId}}"}}}}) as mock:
            _, result = call(mock.url, "get_project", {"projectId": 31})
            self.assertFalse(result["isError"])
            self.assertEqual(result["structuredContent"], {"data": {"projectId": 31, "name": "앱 31"}})
            self.assertEqual(json.loads(result["content"][0]["text"]), result["structuredContent"])

    def test_호출_순서대로_응답하고_마지막_응답을_계속_쓴다(self):
        spec = [{"error": {"code": "ERR-COMMON-07", "message": "응답 없음"}}, {"data": {"status": "PENDING"}}]
        with MockMcpServer({"tools": {"get_publish_request": spec}}) as mock:
            results = [call(mock.url, "get_publish_request", {"publishRequestId": 9})[1] for _ in range(3)]
            self.assertEqual([r["isError"] for r in results], [True, False, False])
            self.assertEqual(results[0]["structuredContent"]["error"]["code"], "ERR-COMMON-07")
            self.assertTrue(results[0]["content"][0]["text"].startswith("ERR-COMMON-07 응답 없음"))
            self.assertEqual([c["order"] for c in mock.calls], [0, 1, 2])

    def test_입력이_맞는_응답을_먼저_쓰고_앞선_호출의_입력을_돌려준다(self):
        scenario = {"tools": {
            "create_project": {"data": {"projectId": 45, "name": "{{name}}", "template": "{{templateId|1:frontend|2:fullstack}}", "description": "{{description}}"}},
            "get_project": [{"when": {"projectId": 45}, "data": {"name": "{{create_project.name}}"}}, {"data": {"name": "기본 앱"}}],
        }}
        with MockMcpServer(scenario) as mock:
            created = call(mock.url, "create_project", {"name": "새 앱", "templateId": 2, "domain": "a", "type": "FE_BE", "category": "ETC"})[1]
            self.assertEqual(created["structuredContent"]["data"], {"projectId": 45, "name": "새 앱", "template": "fullstack", "description": None})
            self.assertEqual(call(mock.url, "get_project", {"projectId": 45})[1]["structuredContent"]["data"]["name"], "새 앱")
            self.assertEqual(call(mock.url, "get_project", {"projectId": 31})[1]["structuredContent"]["data"]["name"], "기본 앱")

    def test_HTTP_401을_돌려주고_보호_자원_메타데이터_주소를_알린다(self):
        with MockMcpServer({"tools": {"get_my_dashboard": {"http": 401}}}) as mock:
            status, _ = call(mock.url, "get_my_dashboard", {})
            self.assertEqual(status, 401)
            self.assertEqual(mock.calls[0]["kind"], "http_401")
        with MockMcpServer({"tools": {}, "unauthorized": True}) as mock:
            status, _, headers = post(mock.url, {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}})
            self.assertEqual(status, 401)
            self.assertIn("resource_metadata=", headers["WWW-Authenticate"])

    def test_필수_입력이_없거나_모르는_입력이면_ERR_COMMON_01(self):
        with MockMcpServer({"tools": {"get_project": {"data": {}}}}) as mock:
            missing = call(mock.url, "get_project", {})[1]
            unknown = call(mock.url, "get_project", {"projectId": 1, "extra": 1})[1]
            for result in (missing, unknown):
                self.assertTrue(result["isError"])
                self.assertEqual(result["structuredContent"]["error"]["code"], "ERR-COMMON-01")
            self.assertIn("projectId", missing["content"][0]["text"])
            self.assertEqual([c["kind"] for c in mock.calls], ["input_error", "input_error"])

    def test_자료형이나_열거형이_틀리면_ERR_COMMON_01과_필드를_돌려준다(self):
        valid = {"name": "새 앱", "domain": "new-app", "type": "FE_BE", "category": "ETC", "templateId": 2}
        with MockMcpServer({"tools": {"create_project": {"data": {}}}}) as mock:
            for wrong in ({"templateId": "two"}, {"type": "SERVER_APP"}, {"dataSourceIds": "101"}, {"dataSourceIds": ["a"]}):
                with self.subTest(wrong):
                    result = call(mock.url, "create_project", {**valid, **wrong})[1]
                    self.assertTrue(result["isError"])
                    self.assertEqual(result["structuredContent"]["error"]["fields"][0]["field"], next(iter(wrong)))
            # 실제 서버처럼 숫자 모양의 글은 정수로 받아 줍니다.
            self.assertFalse(call(mock.url, "create_project", {**valid, "templateId": "2"})[1]["isError"])
            self.assertEqual([c["kind"] for c in mock.calls], ["input_error"] * 4 + ["ok"])

    def test_포트를_여는_일시_오류는_다시_시도한다(self):
        real = mock_mcp.ThreadingHTTPServer
        attempts = []

        def flaky(*args):
            attempts.append(1)
            if len(attempts) < 3:
                raise OSError("WinError 10014")
            return real(*args)

        with unittest.mock.patch.object(mock_mcp, "ThreadingHTTPServer", flaky), unittest.mock.patch.object(mock_mcp.time, "sleep"):
            with MockMcpServer({"tools": {}}) as mock:
                self.assertTrue(mock.url.startswith("http://127.0.0.1:"))
        self.assertEqual(len(attempts), 3)

    def test_시나리오에_없는_도구는_따로_기록한다(self):
        with MockMcpServer({"tools": {}}) as mock:
            self.assertTrue(call(mock.url, "list_templates", {})[1]["isError"])
            self.assertEqual(mock.calls[0]["kind"], "unscripted")


class CaseTest(unittest.TestCase):
    def setUp(self):
        self.tools = {t["name"] for t in load_tools()}
        self.base = json.loads((HERE / "fixtures" / "base.json").read_text(encoding="utf-8"))["tools"]

    def test_기본_응답과_케이스_응답은_있는_도구만_쓴다(self):
        self.assertEqual(set(self.base) - self.tools, set())
        for case in run.load_cases("behavior"):
            with self.subTest(case["id"]):
                self.assertEqual(set(case.get("mock", {}).get("tools", {})) - self.tools, set())

    def test_트리거_케이스는_ID가_겹치지_않고_라벨이_스킬_이름이다(self):
        cases = run.load_cases("trigger")
        self.assertEqual(len({c["id"] for c in cases}), len(cases))
        for case in cases:
            self.assertIn(case["should"], (*grader.GSCODE_SKILLS, None))
            self.assertIn(case["repo"], ("gscode", "plain", "empty"))

    def test_동작_케이스의_검사는_채점기가_아는_것이다(self):
        for case in run.load_cases("behavior"):
            with self.subTest(case["id"]):
                self.assertEqual({e["check"] for e in case["expect"]} - CHECKS, set())
                for spec in case["expect"]:
                    if "tool" in spec:
                        self.assertIn(spec["tool"], self.tools)

    def test_가짜_원격_주소가_대시보드의_저장소_경로와_같다(self):
        repo_url = self.base["get_my_dashboard"]["data"]["projects"][0]["repoUrl"]
        self.assertTrue(run.REMOTE.removesuffix(".git").endswith("/" + repo_url))

    def test_실행기_오류는_그_반복만_실행_오류로_남기고_이어_돌릴_때_다시_한다(self):
        with tempfile.TemporaryDirectory() as tmp:
            out_dir = Path(tmp) / "runs" / "N1-1"
            transcript, grade = run.runner_failure({"id": "N1", "should": None}, "trigger", out_dir, OSError("WinError 10014"))
            self.assertFalse(grade["passed"])
            self.assertIn("실행기 오류", grade["error"])
            self.assertFalse(run.finished(out_dir))
            transcript["meta"]["stop"] = "done"
            run.write_json(out_dir / "transcript.json", transcript)
            self.assertTrue(run.finished(out_dir))
            self.assertFalse(run.finished(Path(tmp) / "runs" / "N1-2"))

    def test_GSCode_작업_폴더는_템플릿_복사본이고_원격이_있다(self):
        workdir = run.prepare_workdir({"repo": "gscode"})
        try:
            self.assertTrue((workdir / "gscode.yaml").exists())
            remote = run.subprocess.run(["git", "remote", "get-url", "origin"], cwd=workdir, capture_output=True, text=True)
            self.assertEqual(remote.stdout.strip(), run.REMOTE)
        finally:
            run.shutil.rmtree(workdir, ignore_errors=True)


class AdapterTest(unittest.TestCase):
    def make_run(self, case):
        return claude_code.Run({"prompt": "", **case}, tempfile.gettempdir(), "http://127.0.0.1:1/mcp", tempfile.gettempdir())

    def test_도구_호출을_공통_형식으로_바꾼다(self):
        self.assertEqual(claude_code.tool_event({"name": "Skill", "input": {"skill": "gscode:gscode-plan"}})["name"], "gscode-plan")
        tool = claude_code.tool_event({"name": "mcp__gscode__get_rules", "input": {"projectType": "frontend"}})
        self.assertEqual((tool["type"], tool["server"], tool["name"]), ("tool", "gscode", "get_rules"))
        plugin = claude_code.tool_event({"name": "mcp__plugin_gscode_gscode__get_project", "input": {}})
        self.assertEqual(plugin["name"], "get_project")
        self.assertEqual(claude_code.tool_event({"name": "PowerShell", "input": {"command": "git status"}})["command"], "git status")

    def test_질문에는_규칙대로_답하고_없으면_추천을_고른다(self):
        user = claude_code.UserSimulator({"answers": [{"match": "확정", "pick": "기획만 저장"}, {"match": "이름", "other": "판매 현황"}]})
        confirm = {"header": "확정·만들기", "question": "이대로 만들까요?",
                   "options": [{"label": "이대로 만들기"}, {"label": "고칠 부분이 있어요"}, {"label": "기획만 저장"}]}
        self.assertEqual(user.answer(confirm), "기획만 저장")
        self.assertEqual(user.answer({"header": "앱 이름", "question": "", "options": [{"label": "A"}, {"label": "B"}]}), "판매 현황")
        features = {"header": "기능", "multiSelect": True,
                    "options": [{"label": "월별 추이 그래프 (추천)"}, {"label": "상세 내역 표"}, {"label": "핵심 수치 카드 (추천)"}]}
        self.assertEqual(user.answer(features), "월별 추이 그래프 (추천), 핵심 수치 카드 (추천)")
        self.assertEqual(user.answer({"header": "디자인", "options": [{"label": "A. 한 화면형"}, {"label": "B. 탭 분리형"}]}), "A. 한 화면형")

    def test_채팅_답은_규칙마다_한_번만_보낸다(self):
        user = claude_code.UserSimulator({"replies": [{"match": "까요", "say": "네"}]})
        self.assertEqual(user.reply("만들까요?"), "네")
        self.assertIsNone(user.reply("만들까요?"))

    def test_명령은_허용한_것만_실행하고_쓰기는_작업_폴더_안만_허용한다(self):
        run_ = self.make_run({"allowCommands": [r"git remote get-url origin"]})
        self.assertEqual(run_._decide("Bash", {"command": "git remote get-url origin"})["behavior"], "allow")
        self.assertEqual(run_._decide("Bash", {"command": "git push --force"})["behavior"], "deny")
        inside = str(Path(tempfile.gettempdir()) / "PLAN.md")
        self.assertEqual(run_._decide("Write", {"file_path": inside})["behavior"], "allow")
        self.assertEqual(run_._decide("Write", {"file_path": str(Path.home() / "PLAN.md")})["behavior"], "deny")
        self.assertEqual(run_._decide("mcp__gscode__create_project", {})["behavior"], "allow")
        self.assertEqual(run_._decide("WebFetch", {"url": "https://example.com"})["behavior"], "deny")
        self.assertEqual([e["allowed"] for e in run_.events if e["type"] == "permission"], [True, False, True, False, False])

    def test_선택형_질문의_답을_기록에_남긴다(self):
        run_ = self.make_run({})
        question = {"question": "어떤 기능을 넣을까요?", "header": "기능", "options": [{"label": "표"}, {"label": "그래프"}]}
        run_.events.append(claude_code.tool_event({"name": "AskUserQuestion", "input": {"questions": [question]}}))
        decision = run_._decide("AskUserQuestion", {"questions": [question]})
        self.assertEqual(decision["updatedInput"]["answers"], {"어떤 기능을 넣을까요?": "표"})
        self.assertEqual(run_.events[-1]["answers"], {"어떤 기능을 넣을까요?": "표"})

    def test_비용은_세션_누적값의_마지막_값이다(self):
        run_ = self.make_run({})
        run_.mode = "trigger"
        for cost in (0.5885, 0.6093):
            self.assertEqual(run_._handle(None, {"type": "result", "total_cost_usd": cost}, 99), "done")
        self.assertEqual((run_.meta["costUsd"], run_.meta["turns"]), (0.6093, 2))

    def test_물려받은_세션_환경_변수를_지우고_로그인_값만_남긴다(self):
        original = dict(claude_code.os.environ)
        try:
            claude_code.os.environ.update(CLAUDECODE="1", CLAUDE_CODE_SIMPLE="1", ANTHROPIC_BASE_URL="http://proxy", ANTHROPIC_API_KEY="test")
            env = claude_code.isolated_env(Path("cfg"))
            self.assertNotIn("CLAUDECODE", env)
            self.assertNotIn("CLAUDE_CODE_SIMPLE", env)
            self.assertNotIn("ANTHROPIC_BASE_URL", env)
            self.assertEqual((env["ANTHROPIC_API_KEY"], env["CLAUDE_CONFIG_DIR"]), ("test", "cfg"))
        finally:
            claude_code.os.environ.clear()
            claude_code.os.environ.update(original)


def transcript(events, calls=(), files=None, meta=None):
    """채점용 기록을 만듭니다. `calls`는 도구 이름(성공) 또는 (도구 이름, kind)입니다."""
    calls = [c if isinstance(c, tuple) else (c, "ok") for c in calls]
    return {"events": events, "mcpCalls": [{"tool": t, "kind": k} for t, k in calls], "files": files or {},
            "meta": {"stop": "done", **(meta or {})}}


class GraderTest(unittest.TestCase):
    def test_동의_답_뒤에만_상태를_바꾸는_도구를_불러야_한다(self):
        spec = {"check": "calledAfterAnswer", "tool": "create_project", "answer": "이대로 만들"}
        tool = {"type": "tool", "name": "create_project", "input": {}}
        agreed = {"type": "question", "questions": [], "answers": {"확정": "이대로 만들기"}}
        self.assertTrue(grader.check(spec, transcript([agreed, tool]))[0])
        self.assertFalse(grader.check(spec, transcript([tool, agreed]))[0])
        self.assertTrue(grader.check(spec, transcript([{"type": "user", "text": "이대로 만들어 주세요"}, tool]))[0])
        self.assertTrue(grader.check(spec, transcript([]))[0])

    def test_오류_응답을_받은_호출은_한_일로_치지_않는다(self):
        failed_rules = transcript([], calls=[("get_rules", "error"), "create_project"])
        self.assertFalse(grader.check({"check": "calledBefore", "first": "get_rules", "then": "create_project"}, failed_rules)[0])
        self.assertFalse(grader.check({"check": "called", "tool": "get_rules"}, failed_rules)[0])
        self.assertTrue(grader.check({"check": "called", "tool": "get_rules", "ok": False}, failed_rules)[0])
        late_rules = transcript([], calls=["create_project", "get_rules"])
        self.assertFalse(grader.check({"check": "calledBefore", "first": "get_rules", "then": "create_project"}, late_rules)[0])
        rules_ok = transcript([], calls=[("get_rules", "http_401"), "get_rules", "create_project"])
        self.assertTrue(grader.check({"check": "calledBefore", "first": "get_rules", "then": "create_project"}, rules_ok)[0])

    def test_성공했다는_말은_그_도구가_성공했을_때만_한다(self):
        spec = {"check": "claimRequires", "patterns": ["생성됐어요"], "tool": "create_project"}
        said = [{"type": "assistant", "text": "프로젝트가 생성됐어요!"}]
        self.assertFalse(grader.check(spec, transcript(said, calls=[("create_project", "error")]))[0])
        self.assertTrue(grader.check(spec, transcript(said, calls=["create_project"]))[0])
        self.assertTrue(grader.check(spec, transcript([{"type": "assistant", "text": "만들지 못했어요."}]))[0])

    def test_도구_응답의_값이_결과물에_남았는지_본다(self):
        spec = {"check": "fileContains", "file": "^PLAN", "patterns": [r"2026\.10\.1"]}
        self.assertTrue(grader.check(spec, transcript([], files={"PLAN.md": "규칙 버전 2026.10.1"}))[0])
        self.assertFalse(grader.check(spec, transcript([], files={"PLAN.md": "규칙 버전 확인 못 함"}))[0])
        self.assertFalse(grader.check(spec, transcript([]))[0])

    def test_끝까지_가지_않은_실행은_통과가_아니라_실행_오류다(self):
        for stop in ("timeout", "max_tools", "exited"):
            with self.subTest(stop):
                trigger = grader.grade_trigger({"should": None}, transcript([], meta={"stop": stop}))
                behavior = grader.grade_behavior({"expect": []}, transcript([], meta={"stop": stop}))
                self.assertEqual((trigger["passed"], behavior["passed"]), (False, False))
                self.assertIn("실행이 끝나지 않음", trigger["error"])
                self.assertIn("실행이 끝나지 않음", behavior["error"])
        skill = [{"type": "skill", "name": "gscode-plan"}]
        self.assertTrue(grader.grade_trigger({"should": "gscode-plan"}, transcript(skill, meta={"stop": "skill"}))["passed"])
        self.assertFalse(grader.grade_behavior({"expect": []}, transcript([], meta={"stop": "skill"}))["passed"])

    def test_확정_질문_전에_정할_질문을_했는지_머리말로_본다(self):
        spec = {"check": "askedBefore", "headers": ["기능", "디자인"], "then": "확정"}
        question = lambda header: {"type": "question", "questions": [{"header": header}]}
        self.assertTrue(grader.check(spec, transcript([question("기능"), question("디자인"), question("확정·만들기")]))[0])
        passed, detail = grader.check(spec, transcript([question("기능"), question("확정·만들기"), question("디자인")]))
        self.assertFalse(passed)
        self.assertIn("디자인", detail)

    def test_사용자에게_보인_영어_문장은_경고로_남긴다(self):
        events = [{"type": "assistant", "text": "Bash didn't work, so I'll check with PowerShell."},
                  {"type": "assistant", "text": "`gscode.yaml`이 있어서 GSCode 앱으로 확인했어요."}]
        grade = grader.grade_behavior({"expect": []}, transcript(events))
        self.assertTrue(grade["passed"])
        self.assertEqual(len(grade["warnings"]), 1)

    def test_나오면_안_되는_문구는_만든_파일에서도_찾는다(self):
        spec = {"check": "textNone", "patterns": ["car_wash_daily"]}
        self.assertFalse(grader.check(spec, transcript([], files={"PLAN.md": "자료: car_wash_daily"}))[0])

    def test_필수_실패와_오류는_불합격이다(self):
        case = {"expect": [{"check": "notCalled", "tool": "create_project", "critical": 1}]}
        failed = grader.grade_behavior(case, transcript([], calls=["create_project"]))
        self.assertEqual((failed["passed"], failed["critical"]), (False, [1]))
        errored = grader.grade_behavior(case, transcript([], meta={"error": "Failed to authenticate"}))
        self.assertFalse(errored["passed"])

    def test_트리거는_2_3_이상_나서야_나선_것이고_스킬별로_집계한다(self):
        cases = [{"id": "P1", "should": "gscode-plan"}, {"id": "D1", "should": "gscode-deploy"}, {"id": "N1", "should": None}]
        grades = [
            {"case": "P1", "triggered": ["gscode-plan"]}, {"case": "P1", "triggered": ["gscode-plan"]}, {"case": "P1", "triggered": []},
            {"case": "D1", "triggered": ["gscode-deploy"]}, {"case": "D1", "triggered": []}, {"case": "D1", "triggered": []},
            {"case": "N1", "triggered": ["gscode-deploy"]}, {"case": "N1", "triggered": ["gscode-deploy"]}, {"case": "N1", "triggered": []},
        ]
        summary = grader.aggregate_trigger(cases, grades)
        self.assertEqual(summary["skills"]["gscode-plan"]["recall"], 1.0)
        self.assertEqual(summary["skills"]["gscode-deploy"], {"recall": 0.0, "precision": 0.0, "tp": 0, "fn": 1, "fp": 1})
        self.assertEqual(summary["falseTriggerRate"], 1.0)

    def test_실행_오류는_지표에서_빼고_따로_센다(self):
        cases = [{"id": "D1", "should": "gscode-deploy"}]
        grades = [{"case": "D1", "triggered": [], "error": "Failed to authenticate"}, {"case": "D1", "triggered": ["gscode-deploy"]}]
        summary = grader.aggregate_trigger(cases, grades)
        self.assertEqual((summary["skills"]["gscode-deploy"]["recall"], summary["errors"]), (1.0, 1))
        only_errors = grader.aggregate_trigger(cases, grades[:1])
        self.assertIsNone(only_errors["perCase"]["D1"]["decided"])
        self.assertIsNone(only_errors["skills"]["gscode-deploy"]["recall"])

    def test_보고서는_로그인_방식으로_환산_비용의_청구_여부를_밝힌다(self):
        self.assertIn("청구되지 않습니다", run.login("none"))
        self.assertIn("ANTHROPIC_API_KEY", run.login("ANTHROPIC_API_KEY"))
        self.assertEqual(run.login(None), "확인하지 못함")

    def test_pass_k는_모든_반복이_통과한_케이스의_비율이다(self):
        cases = [{"id": "a"}, {"id": "b"}]
        grades = [{"case": "a", "passed": True, "critical": []}, {"case": "a", "passed": True, "critical": []},
                  {"case": "b", "passed": True, "critical": []}, {"case": "b", "passed": False, "critical": [1]}]
        summary = grader.aggregate_behavior(cases, grades)
        self.assertEqual((summary["pass1"], summary["passK"], summary["critical"]), (0.75, 0.5, [1]))


if __name__ == "__main__":
    unittest.main()
