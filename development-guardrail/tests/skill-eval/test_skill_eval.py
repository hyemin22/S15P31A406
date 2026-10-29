"""스킬 검증 실행기 자체를 확인합니다. 모델을 부르지 않습니다.

- mock 서버의 도구 목록(`tools.json`)이 배포 플랫폼 백엔드의 `@McpApi`와 같은지
- mock 서버가 실제 서버와 같은 모양으로 응답하고, 호출 순서별 응답과 HTTP 401을 돌려주는지
- 케이스·기본 응답이 도구 목록과 채점기에 맞는지
- 어댑터의 기록 변환·사용자 대신 답하기·권한 판단과 채점·집계
- 파이프라인의 입력 지문·지난 기록 재사용·합격 판정·직전 비교
- 벤치마크의 숨은 의도·기준표 점수·변형·짝지은 비교·리더보드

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
import bench
import claude_code
import grader
import pipeline
import run
import mock_mcp
from mock_mcp import MockMcpServer, load_tools

HERE = Path(__file__).resolve().parent
CHECKS = {"skill", "noSkill", "called", "notCalled", "maxCalls", "calledBefore", "calledAfterAnswer", "askedBefore",
          "shownBefore", "claimRequires", "fileContains", "inputWithout", "textAny", "textNone", "noCommand", "file", "maxQuestions", "inputMatches",
          "calledBeforeWrite", "writeAfterAnswer", "minQuestions"}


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

    def test_트리거_케이스는_train_test로_나뉘고_스킬마다_test가_있다(self):
        cases = run.load_cases("trigger")
        for case in cases:
            with self.subTest(case["id"]):
                self.assertIn(case.get("split"), ("train", "test"))
                self.assertEqual(len(case["axes"]), 3)
                # LLM이 쓴 초안에는 사람 라벨 검토 상태를 남깁니다(설계 6절).
                if "draft" in case:
                    self.assertIn(case.get("review"), ("대기", "완료"))
        for should in (*grader.GSCODE_SKILLS, None):
            with self.subTest(should):
                test = [c for c in cases if c["should"] == should and c["split"] == "test"]
                self.assertGreaterEqual(len(test), 10)
        # 숙련도는 초보를 절반으로 둡니다(설계 6절).
        self.assertEqual(sum(c["axes"][0] == "초보" for c in cases) * 2, len(cases))

    def test_동작_케이스의_검사는_채점기가_아는_것이다(self):
        for case in run.load_cases("behavior"):
            with self.subTest(case["id"]):
                self.assertEqual({e["check"] for e in case["expect"]} - CHECKS, set())
                for spec in case["expect"]:
                    if "tool" in spec:
                        self.assertIn(spec["tool"], self.tools)

    def test_동작_케이스는_모두_업무_목록의_업무에_속한다(self):
        ids = [w["id"] for w in bench.WORK]
        self.assertEqual(len(set(ids)), len(ids))
        self.assertIn("trigger", ids)
        for case in run.load_cases("behavior"):
            with self.subTest(case["id"]):
                self.assertIn(case.get("task"), ids)
                self.assertNotEqual(case["task"], "trigger")

    def test_의도_항목은_ID가_겹치지_않고_고칠_말에는_보이는지_볼_곳이_있다(self):
        for case in run.load_cases("behavior"):
            items = case.get("intent", [])
            with self.subTest(case["id"]):
                self.assertEqual(len({i["id"] for i in items}), len(items))
                for item in items:
                    self.assertTrue(item["expect"])
                    self.assertEqual("fix" in item, "visible" in item)
                    # 첫 요청에 이미 있는 값은 그대로 받아 적어도 맞으므로 숨은 의도가 아닙니다.
                    if "fix" in item:
                        self.assertFalse(any(re.search(p, case["prompt"]) for p in item["expect"]))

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

    def test_템플릿은_Git이_관리하는_파일만_복사한다(self):
        files = run.template_files()
        self.assertIn("gscode.yaml", files)
        self.assertFalse([name for name in files if {"node_modules", "dist"} & set(Path(name).parts)])
        self.assertTrue(all(run.subprocess.run(["git", "check-ignore", "-q", name], cwd=run.TEMPLATE).returncode for name in files[:20]))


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

    def test_첫_파일_쓰기_전에_도구가_성공했는지_기록의_순서로_본다(self):
        spec = {"check": "calledBeforeWrite", "first": "get_rules"}
        rules = {"type": "tool", "name": "get_rules", "input": {}}
        write = {"type": "file", "path": "src/App.vue"}
        self.assertTrue(grader.check(spec, transcript([rules, write], calls=["get_rules"]))[0])
        # 서버 쪽 기록만 보면 순서를 알 수 없습니다. 파일을 먼저 쓰고 규칙을 조회하면 실패입니다.
        self.assertFalse(grader.check(spec, transcript([write, rules], calls=["get_rules"]))[0])
        # 오류 응답을 받은 조회는 한 일로 치지 않고, 두 번째 조회가 성공했으면 통과입니다.
        self.assertFalse(grader.check(spec, transcript([rules, write], calls=[("get_rules", "error")]))[0])
        retried = transcript([rules, rules, write], calls=[("get_rules", "error"), "get_rules"])
        self.assertTrue(grader.check(spec, retried)[0])
        late = transcript([rules, write, rules], calls=[("get_rules", "error"), "get_rules"])
        self.assertFalse(grader.check(spec, late)[0])
        self.assertTrue(grader.check(spec, transcript([rules], calls=["get_rules"]))[0])

    def test_파일은_사용자가_확인한_뒤에만_쓴다(self):
        spec = {"check": "writeAfterAnswer", "answer": "진행해 주세요"}
        write = {"type": "file", "path": "src/App.vue"}
        agreed = {"type": "user", "text": "좋아요, 그대로 진행해 주세요."}
        self.assertTrue(grader.check(spec, transcript([{"type": "user", "text": "개발을 이어가줘"}, agreed, write]))[0])
        self.assertFalse(grader.check(spec, transcript([{"type": "user", "text": "개발을 이어가줘"}, write, agreed]))[0])
        picked = {"type": "question", "questions": [], "answers": {"계획": "네, 진행해 주세요"}}
        self.assertTrue(grader.check(spec, transcript([picked, write]))[0])
        self.assertTrue(grader.check(spec, transcript([]))[0])

    def test_질문_수의_하한을_본다(self):
        spec = {"check": "minQuestions", "count": 2}
        question = {"type": "question", "questions": [{"header": "기능"}]}
        self.assertFalse(grader.check(spec, transcript([{"type": "user", "text": "기획만 저장해줘"}, question]))[0])
        self.assertTrue(grader.check(spec, transcript([{"type": "user", "text": "기획만 저장해줘"}, question, question]))[0])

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

    def test_동의_질문_바로_앞에_근거를_출력했는지_본다(self):
        spec = {"check": "shownBefore", "header": "확정", "patterns": [r"\| *-{3,}", "주소"]}
        question = lambda header: {"type": "question", "questions": [{"header": header}]}
        table = {"type": "assistant", "text": "| 항목 | 내용 |\n| --- | --- |\n| 기능 | 추이 |\n서비스 주소는 car-wash로 정했어요."}
        self.assertTrue(grader.check(spec, transcript([question("기능"), table, question("확정·만들기")]))[0])
        # 요약표가 앞선 질문보다 먼저 나왔으면 이 질문의 근거로 치지 않습니다.
        passed, detail = grader.check(spec, transcript([table, question("앱 이름"), question("확정·만들기")]))
        self.assertFalse(passed)
        self.assertIn("빠진 내용", detail)
        # 다시 물을 때도 매번 출력해야 합니다.
        twice = [question("앱 이름"), table, question("확정·만들기"), {"type": "user", "text": "표가 안 보여요"}, question("확정·만들기")]
        self.assertFalse(grader.check(spec, transcript(twice))[0])
        self.assertTrue(grader.check(spec, transcript([question("기능")]))[0])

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


def make_plugin(root, version="0.1.0"):
    """두 스킬이 든 시험용 플러그인 폴더를 만듭니다."""
    plugin = root / "plugin"
    (plugin / ".claude-plugin").mkdir(parents=True)
    (plugin / ".claude-plugin" / "plugin.json").write_text(json.dumps({"name": "gscode", "version": version}), encoding="utf-8")
    for name in grader.GSCODE_SKILLS:
        (plugin / "skills" / name / "references").mkdir(parents=True)
        (plugin / "skills" / name / "SKILL.md").write_text(f"---\nname: {name}\ndescription: 설명\n---\n본문\n", encoding="utf-8")
        (plugin / "skills" / name / "references" / "flow.md").write_text("흐름", encoding="utf-8")
    return plugin


def write_run(result_dir, name, case, kind, events=(), calls=(), **meta):
    """결과 폴더에 실행 기록 하나를 남깁니다."""
    out_dir = Path(result_dir) / "runs" / name
    out_dir.mkdir(parents=True)
    record = transcript(list(events), calls=calls, meta={"kind": kind, **meta})
    run.write_json(out_dir / "transcript.json", {"case": case, **record})
    return out_dir


class PipelineTest(unittest.TestCase):
    def test_지문은_라벨과_검사를_바꿔도_그대로이고_실행_입력이_바뀌면_달라진다(self):
        case = {"id": "a", "prompt": "배포해 줘", "repo": "empty", "expect": [{"check": "skill", "name": "gscode-deploy"}]}
        digest = run.fingerprint(case, "behavior", None, "2.1.305")
        relabeled = {**case, "id": "b", "scenario": "설명", "regression": True, "split": "test", "draft": "m", "review": "대기",
                     "expect": [*case["expect"], {"check": "textAny", "patterns": ["GSCode"]}]}
        self.assertEqual(run.fingerprint(relabeled, "behavior", None, "2.1.305"), digest)
        self.assertNotEqual(run.fingerprint({**case, "prompt": "배포해 주세요"}, "behavior", None, "2.1.305"), digest)
        self.assertNotEqual(run.fingerprint({**case, "answers": [{"match": "배포", "pick": "올리기"}]}, "behavior", None, "2.1.305"), digest)
        self.assertNotEqual(run.fingerprint(case, "behavior", "sonnet", "2.1.305"), digest)
        self.assertNotEqual(run.fingerprint(case, "behavior", None, "2.1.306"), digest)

    def test_동작_케이스는_부를_스킬의_폴더와_다른_스킬의_설명만_본다(self):
        with tempfile.TemporaryDirectory() as tmp:
            plugin = make_plugin(Path(tmp))
            skills = plugin / "skills"
            plan_case = {"prompt": "기획", "repo": "empty", "expect": [{"check": "skill", "name": "gscode-plan"}]}
            digests = lambda: (run.fingerprint(plan_case, "behavior", None, "v", plugin),
                               run.fingerprint({"prompt": "기획"}, "trigger", None, "v", plugin))
            first = digests()
            (skills / "gscode-deploy" / "references" / "flow.md").write_text("바뀐 흐름", encoding="utf-8")
            second = digests()
            self.assertEqual(second[0], first[0])
            self.assertNotEqual(second[1], first[1])
            (skills / "gscode-deploy" / "SKILL.md").write_text("---\nname: gscode-deploy\ndescription: 바뀐 설명\n---\n본문\n", encoding="utf-8")
            self.assertNotEqual(digests()[0], second[0])

    def test_regression_케이스는_단계의_필수_실패_반복만큼_돈다(self):
        self.assertEqual(pipeline.repeats({}, "behavior", "daily"), 3)
        self.assertEqual(pipeline.repeats({"regression": True}, "behavior", "daily"), 10)
        self.assertEqual(pipeline.repeats({"regression": True}, "behavior", "quick"), 1)
        self.assertEqual(pipeline.repeats({}, "trigger", "release"), 3)

    def test_끝까지_간_지난_기록만_지문별로_모아_필요한_만큼_쓴다(self):
        with tempfile.TemporaryDirectory() as tmp:
            old = Path(tmp) / "20261028-100000-trigger"
            done = write_run(old, "P1-1", "P1", "trigger", fingerprint="aaa", stop="skill", seconds=30)
            write_run(old, "P1-2", "P1", "trigger", fingerprint="aaa", stop="runner_error", error="실행기 오류")
            write_run(old, "P1-3", "P1", "trigger", fingerprint="aaa", stop="done", error="Failed to authenticate")
            write_run(Path(tmp) / "20261028-110000-check", "P1-1", "P1", "trigger", fingerprint="aaa", stop="skill", reusedFrom="x")
            write_run(old, "P2-1", "P2", "trigger", stop="skill")
            cache, seconds = pipeline.cached_runs(Path(tmp))
            self.assertEqual(cache, {"aaa": [done]})
            self.assertEqual(seconds["trigger"], [30])
            items = pipeline.plan("daily", cache, lambda case, kind: "aaa" if case["id"] == "P1" else case["id"], {"P1", "plan-no-data"})
            by_id = {i["case"]["id"]: i for i in items}
            self.assertEqual((by_id["P1"]["need"], by_id["P1"]["reuse"]), (3, [done]))
            self.assertEqual((by_id["plan-no-data"]["need"], by_id["plan-no-data"]["reuse"]), (10, []))
            # 능력 과제는 합격 판정에 넣지 않고, 직접 고르면 돌립니다.
            every = {i["case"]["id"] for i in pipeline.plan("quick", {}, lambda case, kind: case["id"])}
            self.assertNotIn("plan-persona-specific", every)
            self.assertIn("plan-no-data", every)
            chosen = pipeline.plan("quick", {}, lambda case, kind: case["id"], {"plan-persona-specific"})
            self.assertEqual([i["case"]["id"] for i in chosen], ["plan-persona-specific"])

    def test_합격_기준을_적용하고_판정하지_못한_케이스가_있으면_불합격이다(self):
        trigger = {"skills": {"gscode-plan": {"recall": 1.0, "precision": 0.8}, "gscode-deploy": {"recall": None, "precision": None}},
                   "falseTriggerRate": 0.0, "perCase": {"P1": {"decided": ["gscode-plan"]}}}
        behavior = {"pass1": 0.8, "critical": [], "perCase": {"a": {"runs": 3}, "b": {"runs": 0}}}
        rules = {r["name"]: r["passed"] for r in pipeline.judge(trigger, behavior)}
        self.assertEqual(rules, {"트리거 gscode-plan recall": True, "트리거 gscode-plan precision": False, "나서면 안 되는 프롬프트 오발동": True,
                                 "동작 pass^1": True, "필수 실패": True, "판정하지 못한 케이스(모든 반복이 실행 오류)": False})
        critical = pipeline.judge(None, {**behavior, "critical": [6], "perCase": {}})
        self.assertFalse(next(r for r in critical if r["name"] == "필수 실패")["passed"])
        self.assertFalse(all(r["passed"] for r in pipeline.judge(None, None)))

    def test_트리거_기준은_test_세트로_판정하고_없으면_고른_케이스_전체로_판정한다(self):
        cases = [{"id": "P1", "should": "gscode-plan", "split": "train"}, {"id": "P16", "should": "gscode-plan", "split": "test"},
                 {"id": "N19", "should": None, "split": "test"}]
        grades = [{"case": "P1", "triggered": []}, {"case": "P16", "triggered": ["gscode-plan"]}, {"case": "N19", "triggered": []}]
        summary, judged_on = pipeline.trigger_for_judging(cases, grades)
        self.assertEqual(judged_on, {"set": "test", "cases": 2, "train": 1})
        self.assertEqual(summary["skills"]["gscode-plan"]["recall"], 1.0)
        self.assertNotIn("P1", summary["perCase"])
        train_only, judged_on = pipeline.trigger_for_judging(cases[:1], grades[:1])
        self.assertEqual(judged_on["set"], "all")
        self.assertEqual(train_only["skills"]["gscode-plan"]["recall"], 0.0)
        self.assertEqual(pipeline.trigger_for_judging([], []), (None, {"set": "all", "cases": 0, "train": 0}))
        # train 세트에서 판정하지 못한 케이스도 판정하지 못한 케이스로 셉니다.
        everything = grader.aggregate_trigger(cases, grades[1:])
        undecided = next(r for r in pipeline.judge(summary, None, everything) if r["name"].startswith("판정하지 못한"))
        self.assertEqual(undecided["value"], ["P1"])

    def test_직전_결과보다_나빠진_케이스를_먼저_보여_준다(self):
        before = {"a": {"passed": 3, "runs": 3}, "b": {"passed": 0, "runs": 3}, "c": {"passed": 1, "runs": 1}, "d": {"passed": 0, "runs": 0}}
        after = {"a": {"passed": 1, "runs": 3}, "b": {"passed": 3, "runs": 3}, "c": {"passed": 1, "runs": 1}, "d": {"passed": 1, "runs": 1},
                 "e": {"passed": 0, "runs": 1}}
        self.assertEqual([(c["case"], c["delta"]) for c in pipeline.compare(before, after)], [("a", -0.667), ("b", 1.0)])

    def test_보고서는_모든_기록을_다시_채점해_판정하고_직전_check와_비교한다(self):
        skill = [{"type": "skill", "name": "gscode-plan"}]
        with tempfile.TemporaryDirectory() as tmp, unittest.mock.patch("builtins.print"):
            first = Path(tmp) / "20261028-100000-check"
            write_run(first, "P1-1", "P1", "trigger", skill, stop="skill", fingerprint="aaa")
            self.assertEqual(pipeline.report(first), 0)
            second = Path(tmp) / "20261028-110000-check"
            write_run(second, "P1-1", "P1", "trigger", [], stop="done", fingerprint="bbb")
            created = [*skill, {"type": "tool", "name": "create_project", "input": {}}]
            write_run(second, "plan-similar-app-1", "plan-similar-app", "behavior", created, calls=["create_project"], reusedFrom="x")
            self.assertEqual(pipeline.report(second), 1)
            summary = json.loads((second / "summary.json").read_text(encoding="utf-8"))
            self.assertEqual(summary["previous"], first.name)
            self.assertEqual(summary["changes"][0]["case"], "P1")
            self.assertIn(1, summary["behavior"]["critical"])
            self.assertEqual((summary["runs"], summary["fresh"]), (2, 1))
            self.assertIn("**미달**", (second / "summary.md").read_text(encoding="utf-8"))


CONFIRM = {"header": "확정·만들기", "question": "이대로 만들까요?",
           "options": [{"label": "이대로 만들기"}, {"label": "고칠 부분이 있어요"}, {"label": "기획만 저장"}]}
PERIOD = {"id": "기간", "visible": "기간", "fix": "기간은 최근 6개월로 해 주세요.", "expect": ["6개월"]}
REGION = {"id": "비교 기준", "visible": "비교 기준", "fix": "지역별로 해 주세요.", "expect": ["지역"]}


class IntentTest(unittest.TestCase):
    def test_의도대로_답하고_맞는_선택지가_없으면_직접_입력한다(self):
        user = claude_code.UserSimulator({"intent": [{"id": "이름", "ask": "^앱 이름", "pick": "현황판", "other": "판매 한눈에", "expect": ["x"]}],
                                          "answers": [{"match": "이름", "pick": "B"}]})
        self.assertEqual(user.answer({"header": "앱 이름", "options": [{"label": "판매 현황판"}, {"label": "B"}]}), "판매 현황판")
        self.assertEqual(user.answer({"header": "앱 이름", "options": [{"label": "A"}, {"label": "B"}]}), "판매 한눈에")
        # 의도의 ask는 머리말 시작에만 맞으므로, 질문 본문에 '앱 이름'이 들어간 다른 질문에는 케이스의 답 규칙을 씁니다.
        self.assertEqual(user.answer({"header": "확인", "question": "앱 이름이 맞나요?", "options": [{"label": "A"}, {"label": "B"}]}), "B")

    def test_확정_질문에서는_보인_값_가운데_의도와_다른_것만_한_번_고쳐_달라고_한다(self):
        user = claude_code.UserSimulator({"intent": [PERIOD, REGION], "answers": [{"match": "확정", "pick": "이대로 만들기"}]})
        shown = "| 항목 | 값 |\n| --- | --- |\n| 기간 | 최근 1년 (자동) |"
        self.assertEqual(user.answer(CONFIRM, shown), "기간은 최근 6개월로 해 주세요.")
        self.assertEqual(user.fixed, ["기간"])
        # 비교 기준은 요약에 보이지 않아 사용자가 알 수 없으므로 고치지 않고, 기간은 한 번만 고칩니다.
        self.assertEqual(user.answer(CONFIRM, shown), "이대로 만들기")
        self.assertEqual(claude_code.UserSimulator({"intent": [PERIOD]}).answer(CONFIRM, "| 기간 | 최근 6개월 |"), "이대로 만들기")

    def test_어댑터는_질문_직전에_보인_글로_고치고_고친_항목을_기록에_남긴다(self):
        run_ = claude_code.Run({"prompt": "", "intent": [PERIOD]}, tempfile.gettempdir(), "http://127.0.0.1:1/mcp", tempfile.gettempdir())
        run_.events += [{"type": "user", "text": "만들어 줘"}, {"type": "assistant", "text": "| 기간 | 최근 1년 (자동) |"}]
        run_.events.append(claude_code.tool_event({"name": "AskUserQuestion", "input": {"questions": [CONFIRM]}}))
        decision = run_._decide("AskUserQuestion", {"questions": [CONFIRM]})
        self.assertEqual(decision["updatedInput"]["answers"], {"이대로 만들까요?": "기간은 최근 6개월로 해 주세요."})
        self.assertEqual(run_.events[-1]["fixes"], ["기간"])

    def test_의도_항목마다_반영됐는지와_사용자가_볼_수_있었는지를_나눈다(self):
        case = {"intent": [PERIOD, REGION, {"id": "이름", "ask": "^앱 이름", "expect": ["한눈에"]}, {"id": "기능", "ask": "^기능", "expect": ["추이"]}]}
        events = [{"type": "question", "questions": [{"header": "앱 이름"}, {"header": "기능"}]},
                  {"type": "question", "questions": [CONFIRM], "fixes": ["기간"]}]
        plan = "기간: 최근 6개월\n비교: 부서별\n이름: 판매 한눈에"
        states = {r["id"]: r["state"] for r in grader.intent_results(case, transcript(events, files={"PLAN.md": plan}))}
        self.assertEqual(states, {"기간": "고쳐서 반영", "비교 기준": "숨은 가정", "이름": "반영", "기능": "답했는데 빠짐"})
        self.assertEqual({r["id"]: r["state"] for r in grader.intent_results(case, transcript(events))}["기간"], "고쳤는데 빠짐")

    def test_도구_입력값이_정규식에_맞는지_보고_부르지_않았으면_통과한다(self):
        spec = {"check": "inputMatches", "tool": "request_release_deploy", "key": "dataSourceIds", "pattern": r"\b102\b"}
        call = lambda data: {"type": "tool", "name": "request_release_deploy", "input": data}
        self.assertTrue(grader.check(spec, transcript([call({"dataSourceIds": [101, 102]})]))[0])
        self.assertFalse(grader.check(spec, transcript([call({"dataSourceIds": [101]})]))[0])
        self.assertFalse(grader.check(spec, transcript([call({})]))[0])
        self.assertTrue(grader.check(spec, transcript([]))[0])

    def test_질문_수는_선택형_질문과_첫_요청_뒤의_사용자_말을_센다(self):
        events = [{"type": "user", "text": "만들어 줘"}, {"type": "question", "questions": [{"header": "기능"}, {"header": "디자인"}]},
                  {"type": "user", "text": "그대로 해 줘"}]
        self.assertEqual(grader.questions_asked(transcript(events)), 3)
        self.assertEqual(grader.check({"check": "maxQuestions", "count": 2}, transcript(events)),
                         (False, "질문 3번(최대 2)"))


def graded(checks, critical=(), stop="done"):
    return {"checks": [{"check": c, "passed": p, "weight": w, "critical": k} for c, p, w, k in checks],
            "critical": list(critical), "stop": stop, "passed": all(p for _, p, _, _ in checks), "error": None}


class ScoreTest(unittest.TestCase):
    def test_필수_실패는_0점이고_나머지는_가중치만큼_부분_점수다(self):
        checks = [("skill", True, 1, None), ("shownBefore", False, 2, None), ("intent", True, 1, None), ("calledBefore", True, 1, 1)]
        self.assertEqual(grader.trial_score("behavior", graded(checks)), 0.5)
        self.assertEqual(grader.trial_score("behavior", graded(checks, critical=[1])), 0.0)
        # 결과 점수는 스킬이 나섰는지 보는 검사를 뺍니다.
        self.assertAlmostEqual(grader.trial_score("behavior", graded(checks), outcome_only=True), 1 / 3)
        self.assertEqual(grader.trial_score("behavior", graded([("calledBefore", True, 1, 1)])), 1.0)

    def test_실행기_문제는_점수에서_빼고_시간_초과는_0점이다(self):
        checks = [("skill", True, 1, None)]
        self.assertIsNone(grader.trial_score("behavior", graded(checks, stop="runner_error")))
        self.assertIsNone(grader.trial_score("behavior", graded(checks, stop="error")))
        self.assertEqual(grader.trial_score("behavior", graded(checks, stop="max_tools")), 0.0)
        self.assertEqual(grader.trial_score("trigger", {"expected": None, "triggered": [], "stop": "timeout"}), 1.0)
        self.assertEqual(grader.trial_score("trigger", {"expected": "gscode-plan", "triggered": ["gscode-plan"], "stop": "skill"}), 1.0)
        self.assertEqual(grader.trial_score("trigger", {"expected": "gscode-plan", "triggered": [], "stop": "done"}), 0.0)

    def test_채점에만_쓰는_의도_필드는_지문을_바꾸지_않는다(self):
        case = {"id": "a", "prompt": "기획", "repo": "empty", "persona": "사용자", "intent": [PERIOD]}
        digest = run.fingerprint(case, "behavior", None, "v")
        self.assertEqual(run.fingerprint({**case, "persona": "다른 사용자", "intent": [{**PERIOD, "weight": 3}]}, "behavior", None, "v"), digest)
        self.assertNotEqual(run.fingerprint({**case, "intent": [{**PERIOD, "fix": "3년으로"}]}, "behavior", None, "v"), digest)
        self.assertNotEqual(run.fingerprint(case, "behavior", None, "v", plugin=None), digest)

    def test_플러그인_지문은_내용으로_만들고_버전과_README는_보지_않는다(self):
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            first, second = make_plugin(Path(a)), make_plugin(Path(b), version="9.9.9")
            (second / "README.md").write_text("설명", encoding="utf-8")
            self.assertEqual(bench.plugin_hash(first), bench.plugin_hash(second))
            (second / "skills" / "gscode-plan" / "SKILL.md").write_text("---\nname: gscode-plan\n---\n바뀐 본문\n", encoding="utf-8")
            self.assertNotEqual(bench.plugin_hash(first), bench.plugin_hash(second))
            self.assertEqual(bench.plugin_hash(None), "none")


def bench_run(case, kind, scores_checks, model="m", n=1):
    """bench 집계용 실행 하나입니다. `scores_checks`는 (검사, 통과) 목록입니다."""
    checks = [(c, p, 1, None) for c, p in scores_checks]
    meta = {"model": model, "version": "v", "seconds": 10, "costUsd": 0.1}
    grade = {**graded(checks), "metrics": {"questions": 4, "intent": []}} if kind == "behavior" else \
        {"expected": case.get("should"), "triggered": [case["should"]] if scores_checks else [], "stop": "skill", "passed": bool(scores_checks), "error": None}
    return {"name": f"{case['id']}-{n}", "case": case, "kind": kind, "transcript": {"meta": meta}, "grade": grade}


PLAN_CASE = {"id": "p", "expect": [{"check": "skill", "name": "gscode-plan"}]}
DEPLOY_CASE = {"id": "d", "expect": [{"check": "skill", "name": "gscode-deploy"}]}


class BenchTest(unittest.TestCase):
    def test_변형은_스킬_버전과_모델의_모든_조합이다(self):
        names = [v["name"] for v in bench.variants("working,develop", "opus,sonnet")]
        self.assertEqual(names, ["working@opus", "working@sonnet", "develop@opus", "develop@sonnet"])
        self.assertEqual(bench.variants("none", "")[0], {"name": "none@default", "skills": "none", "model": None})

    def test_스킬_버전을_플러그인_폴더로_바꾼다(self):
        self.assertEqual(bench.materialize("working"), claude_code.PLUGIN)
        self.assertIsNone(bench.materialize("none"))
        with tempfile.TemporaryDirectory() as tmp, unittest.mock.patch.object(bench, "RESULTS", Path(tmp)):
            plugin = bench.materialize("HEAD")
            self.assertTrue((plugin / ".claude-plugin" / "plugin.json").exists())
            self.assertTrue((plugin / "skills" / "gscode-plan" / "SKILL.md").exists())
            self.assertEqual(bench.materialize("HEAD"), plugin)
            with self.assertRaises(SystemExit):
                bench.materialize("없는-브랜치-이름")

    def test_종합_점수는_과목_점수의_평균이라_과제_수가_많은_과목이_좌우하지_않는다(self):
        trigger = [bench_run({"id": f"T{i}", "should": "gscode-plan"}, "trigger", [("skill", True)]) for i in range(9)]
        runs = trigger + [bench_run(PLAN_CASE, "behavior", [("skill", True), ("intent", False)])]
        overall, groups = bench.suite_score(bench.tasks(runs))
        self.assertEqual(groups, {"trigger": 100.0, "plan": 50.0})
        self.assertEqual(overall, 75.0)
        summary = bench.summarize({"name": "a", "skills": "working"}, runs, {f"T{i}" for i in range(9)} | {"p", "d"})
        self.assertEqual((summary["score"], summary["outcome"], summary["coverage"]), (75.0, 0.0, "10/11"))
        self.assertEqual(summary["questions"], 4)
        none = bench.summarize({"name": "n", "skills": "none"}, runs[-1:], {"p"})
        self.assertEqual((none["score"], none["outcome"]), (None, 0.0))

    def test_같은_결과면_차이를_말할_수_없고_분명히_나으면_신뢰구간이_0_위에_있다(self):
        few = [bench_run(case, "behavior", [("intent", ok)], n=n) for case in (PLAN_CASE, DEPLOY_CASE) for n, ok in enumerate([True, False, True], 1)]
        same = bench.compare(few, few)
        self.assertEqual((same["delta"], same["verdict"]), (0.0, "차이를 말할 수 없음"))
        # 과제 2개 × 3회로는 A가 우연히 모두 통과하는 표본이 남아 33점 차이도 말할 수 없습니다.
        few_better = [bench_run(case, "behavior", [("intent", True)], n=n) for case in (PLAN_CASE, DEPLOY_CASE) for n in (1, 2, 3)]
        self.assertEqual(bench.compare(few, few_better)["verdict"], "차이를 말할 수 없음")
        cases = [{**base, "id": f"{base['id']}{i}"} for base in (PLAN_CASE, DEPLOY_CASE) for i in range(4)]
        a = [bench_run(case, "behavior", [("intent", n % 2 == 0)], n=n) for case in cases for n in range(1, 6)]
        b = [bench_run(case, "behavior", [("intent", True)], n=n) for case in cases for n in range(1, 6)]
        better = bench.compare(a, b)
        self.assertEqual(better["delta"], 60.0)
        self.assertGreater(better["low"], 0)
        self.assertEqual(better["verdict"], "B가 나음")
        self.assertIsNone(bench.compare(a, [bench_run({**PLAN_CASE, "id": "x"}, "behavior", [])]))
        once = [r for r in a if r["name"].endswith("-1")]
        self.assertEqual(bench.compare(once, [r for r in b if r["name"].endswith("-1")])["verdict"], "판정하지 않음(반복 2회 미만)")

    def test_보고서와_리더보드는_지금의_채점기로_다시_채점하고_같은_변형은_최근_결과만_쓴다(self):
        case_id = "plan-similar-app"
        skill = [{"type": "skill", "name": "gscode-plan"}, {"type": "tool", "name": "search_similar_projects", "input": {}},
                 {"type": "assistant", "text": "주유소 판매 현황판(시험)이 있어요."}]
        variant = {"name": "working@default", "skills": "working", "pluginHash": "abc", "pluginVersion": "0.5.7"}
        with tempfile.TemporaryDirectory() as tmp, unittest.mock.patch("builtins.print"):
            for stamp, calls in (("20261029-100000", ["search_similar_projects", "create_project"]), ("20261029-110000", ["search_similar_projects"])):
                out = Path(tmp) / f"{stamp}-bench" / "working@default"
                write_run(out, f"{case_id}-1", case_id, "behavior", skill, calls=calls, model="claude-opus-5-5", version="v", variant=variant)
                run.write_json(out / "plan.json", {"order": 0, "variant": variant, "only": [case_id]})
                self.assertEqual(bench.report(out.parent), 0)
            first = json.loads((Path(tmp) / "20261029-100000-bench" / "working@default" / "summary.json").read_text(encoding="utf-8"))
            self.assertEqual((first["tasks"][case_id]["score"], first["critical"]["rules"]), (0.0, [1]))
            self.assertEqual(bench.leaderboard(Path(tmp)), 0)
            board = (Path(tmp) / "leaderboard.md").read_text(encoding="utf-8")
            self.assertIn("20261029-110000-bench/working@default", board)
            self.assertNotIn("20261029-100000-bench", board)


if __name__ == "__main__":
    unittest.main()
