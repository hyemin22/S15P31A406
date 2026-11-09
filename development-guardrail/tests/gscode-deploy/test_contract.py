"""배포 스킬(gscode-deploy)이 실제 배포 플랫폼, CI와 맞는지 확인합니다.

스킬은 MCP 도구 이름·입력·상태 값과 CI의 검사 명령을 글로 적어 두고 그대로 따릅니다. 플랫폼이나 CI가 바뀌었는데
스킬 문서가 그대로면 AI가 없는 도구를 부르거나 CI와 다른 검사를 돌리므로, 저장소의 원본과 비교합니다.
실제 대화 행동은 같은 폴더의 README.md 체크리스트로 사람이 확인합니다.

실행: python -m unittest discover -s development-guardrail/tests/gscode-deploy
"""

import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SKILL = ROOT / "development-guardrail" / "plugins" / "gscode" / "skills" / "gscode-deploy"
REFERENCES = SKILL / "references"
BACKEND = ROOT / "deployment" / "backend" / "src" / "main" / "kotlin"
JENKINSFILE = ROOT / "infra" / "jenkins" / "pipelines" / "gscode-pipeline.Jenkinsfile"
CI_SCRIPTS = ROOT / "infra" / "jenkins" / "ci"

# mcp-tools.md 「상태 값」 표의 행 이름과 백엔드 enum입니다.
STATE_ROWS = {
    "배포 `status`": "PipelineStatus",
    "단계 `status`": "StageStatus",
    "공개 요청 `status`": "PublishRequestStatus",
    "앱 `type`": "AppType",
    "앱 `status`": "AppStatus",
}
# CI 명령 가운데 로그 양만 바꾸는 옵션입니다. 로컬 검사에는 쓰지 않습니다.
LOG_OPTIONS = ["--loglevel=warn", "--silent", "--reporter=line"]


def read(path):
    return path.read_text(encoding="utf-8").replace("\r\n", "\n")


def backticked(text):
    return re.findall(r"`([^`]+)`", text)


def section(text, title):
    """`## 제목`으로 시작하는 절의 본문을 돌려줍니다."""
    match = re.search(rf"^## {re.escape(title)}\n(.*?)(?=^## |\Z)", text, re.S | re.M)
    if not match:
        raise AssertionError(f"`## {title}` 절이 없습니다.")
    return match.group(1)


def table_rows(text):
    """Markdown 표의 본문 행을 칸 목록으로 돌려줍니다. 머리 행과 구분 행은 뺍니다."""
    rows = []
    for block in re.findall(r"((?:^\|.*\|\n)+)", text, re.M):
        lines = block.strip().splitlines()[2:]
        rows += [[cell.strip() for cell in line.strip("|").split(" | ")] for line in lines]
    return rows


def backend_sources():
    return "\n".join(read(p) for p in BACKEND.rglob("*.kt"))


def mcp_tools():
    """백엔드의 `@McpApi`에서 도구 이름과 API ID를 읽습니다."""
    pattern = r'@McpApi\(\s*name\s*=\s*"([^"]+)",(?:(?!@McpApi).)*?apiId\s*=\s*"([^"]+)"'
    return dict(re.findall(pattern, backend_sources(), re.S))


def enum_values(name):
    match = re.search(rf"enum class {name}\s*\{{([^}}]*)\}}", backend_sources())
    if not match:
        raise AssertionError(f"백엔드에 enum {name}이 없습니다.")
    # 항목 뒤 `;`부터는 companion object 같은 본문이라 보지 않습니다.
    entries = match.group(1).split(";")[0]
    return {v.strip() for v in entries.split(",") if v.strip()}


def skill_meta():
    match = re.match(r"---\n(.*?)\n---\n", read(SKILL / "SKILL.md"), re.S)
    if not match:
        raise AssertionError("SKILL.md 맨 위에 --- 로 감싼 머리말이 없습니다.")
    meta = re.match(r"name: (\S+)\ndescription: >-\n((?:  .*\n?)+)", match.group(1))
    if not meta:
        raise AssertionError("SKILL.md 머리말은 name과 description(>-)이어야 합니다.")
    return meta.group(1), " ".join(line.strip() for line in meta.group(2).splitlines())


class SkillFileTest(unittest.TestCase):
    def test_머리말(self):
        name, description = skill_meta()
        self.assertEqual(name, SKILL.name)
        # Claude Code와 Codex는 description을 1024자까지 읽습니다.
        self.assertTrue(0 < len(description) <= 1024, f"description이 {len(description)}자입니다.")

    def test_참고_문서를_모두_쓰고_모두_있다(self):
        skill = read(SKILL / "SKILL.md")
        # 다른 스킬의 공유 문서는 로컬 목록과 구분하고 실제 링크 대상을 검사한다.
        linked = set(re.findall(r"(?<![\w./-])references/([\w-]+\.md)", skill))
        files = {p.name for p in REFERENCES.glob("*.md")}
        self.assertEqual(linked - files, set(), "SKILL.md가 가리키는 참고 문서가 없습니다.")
        self.assertEqual(files - linked, set(), "SKILL.md가 쓰지 않는 참고 문서가 있습니다.")
        for relative in re.findall(r"\[[^\]]+\]\(([^)#]+\.md)(?:#[^)]*)?\)", skill):
            target = (SKILL / relative).resolve()
            with self.subTest(reference=relative):
                self.assertTrue(target.is_relative_to(SKILL.parent.resolve()), "참조는 설치되는 스킬 묶음 안에 있어야 합니다.")
                self.assertTrue(target.is_file(), "SKILL.md의 참고 문서 링크 대상이 없습니다.")

    def test_질문_이름이_응답_스타일에_있다(self):
        # SKILL.md는 질문을 (`fix_local`)이나 `deploy_confirm`을 묻는다처럼 부르고, response-style.md 5절 표가 문구를 정합니다.
        skill = read(SKILL / "SKILL.md")
        asked = set(re.findall(r"\(`([a-z]+(?:_[a-z]+)+)`\)", skill))
        rows = table_rows(section(read(REFERENCES / "response-style.md"), "5. 질문 목록"))
        defined = {backticked(row[0])[0] for row in rows}
        self.assertEqual(asked - defined, set(), "response-style.md에 없는 질문")
        self.assertEqual({q for q in defined if f"`{q}`" not in skill}, set(), "SKILL.md가 쓰지 않는 질문")


class McpContractTest(unittest.TestCase):
    def setUp(self):
        self.doc = read(REFERENCES / "mcp-tools.md")
        self.tools = mcp_tools()

    def used_tools(self):
        rows = table_rows(section(self.doc, "1. 쓰는 도구").split("### 상태 값")[0])
        return {backticked(row[0])[0]: row for row in rows}

    def test_쓰는_도구가_플랫폼에_있다(self):
        for name, row in self.used_tools().items():
            with self.subTest(name):
                self.assertIn(name, self.tools, "배포 플랫폼에 없는 MCP 도구입니다.")
                self.assertEqual(row[1], self.tools[name], "API ID가 다릅니다.")

    def test_쓰는_도구를_스킬이_부른다(self):
        skill = read(SKILL / "SKILL.md")
        for name in self.used_tools():
            with self.subTest(name):
                self.assertTrue(f"`{name}" in skill, "SKILL.md가 부르지 않는 도구를 표에 적었습니다.")

    def test_도구_입력이_플랫폼에_있다(self):
        sources = backend_sources()
        for name, row in self.used_tools().items():
            for field in (f for f in backticked(row[2]) if re.fullmatch(r"[a-z][A-Za-z]*", f)):
                with self.subTest(tool=name, field=field):
                    self.assertRegex(sources, rf"(?:val|@PathVariable|@RequestParam[^)]*\)?) {field}\b")

    def test_아직_없는_도구는_플랫폼에_없다(self):
        # 플랫폼에 생겼으면 「쓰는 도구」로 옮기고 SKILL.md의 절차를 그 도구에 맞춥니다.
        rows = table_rows(section(self.doc, "2. 아직 없는 도구"))
        for name in (n for row in rows for n in backticked(row[0])):
            with self.subTest(name):
                self.assertNotIn(name, self.tools, "이미 플랫폼에 있는 도구입니다.")

    def test_상태_값이_플랫폼과_같다(self):
        rows = {row[0]: row[1] for row in table_rows(section(self.doc, "1. 쓰는 도구").split("### 상태 값")[1])}
        for label, enum in STATE_ROWS.items():
            with self.subTest(label):
                documented = {v for v in backticked(rows[label]) if v.isupper()}
                self.assertEqual(documented, enum_values(enum))

    def test_단계_이름이_파이프라인과_같다(self):
        stages = re.search(r"PIPELINE_STAGES = \[(.*?)\]", read(JENKINSFILE)).group(1)
        expected = re.findall(r"'([^']+)'", stages)
        # 개발 배포 단계와 플랫폼 쪽 실패 단계는 Jenkinsfile에 없고 배포 플랫폼이 붙입니다.
        for constant in ("DEV_DEPLOY_STAGE", "PLATFORM_STAGE"):
            expected.append(re.search(rf'{constant} = "([^"]+)"', backend_sources()).group(1))
        rows = {row[0]: row[1] for row in table_rows(section(self.doc, "1. 쓰는 도구").split("### 상태 값")[1])}
        self.assertEqual(backticked(rows["단계 이름"]), expected)
        guide = {backticked(row[0])[0] for row in table_rows(section(read(REFERENCES / "failure-guide.md"), "1. 단계별 설명"))}
        self.assertEqual(guide, set(expected), "failure-guide.md의 단계별 설명")

    def test_변경_커밋_개수가_플랫폼과_같다(self):
        # 스킬은 이 개수를 넘으면 앞선 변경을 커밋 없이 채웁니다(SKILL.md 5.1).
        service = next(BACKEND.rglob("ReleaseCommitService.kt"))
        limit = re.search(r"MAX_COMMITS = (\d+)", read(service)).group(1)
        for path in (SKILL / "SKILL.md", REFERENCES / "mcp-tools.md"):
            with self.subTest(path.name):
                self.assertIn(f"최대 {limit}개", read(path))

    def test_오류_코드가_플랫폼에_있다(self):
        sources = backend_sources()
        for code in sorted(set(re.findall(r"ERR-[A-Z]+-\d+", self.doc))):
            with self.subTest(code):
                self.assertIn(f'"{code}"', sources)


class LocalCheckTest(unittest.TestCase):
    def setUp(self):
        self.doc = read(REFERENCES / "local-check.md")

    def test_CI의_프론트엔드_명령을_같게_돌린다(self):
        scripts = read(CI_SCRIPTS / "build.sh") + read(CI_SCRIPTS / "test.sh")
        # E2E(run_e2e)도 로컬에서 같은 명령으로 돌립니다(ADR 0052).
        commands = re.findall(r"run_(?:npm_tool|e2e) (.+?)(?: \|\||$)", scripts, re.M)
        self.assertTrue(commands)
        for command in commands:
            for option in LOG_OPTIONS:
                command = command.replace(f" {option}", "")
            with self.subTest(command):
                self.assertIn(f"`{command}", self.doc)

    def test_CI의_백엔드_작업을_같게_돌린다(self):
        # 로컬에서는 Docker 비의존 작업만 분리 실행할 수 있으나,
        # 명령의 작업 종류는 CI의 공개 작업에서 벗어나면 안 됩니다.
        scripts = read(CI_SCRIPTS / "build.sh") + read(CI_SCRIPTS / "test.sh")
        tasks = set(re.findall(r"run_gradle (\w+)", scripts))
        self.assertTrue(tasks)
        documented = set()
        for local in re.findall(r"gradlew(?:\.bat)? ([\w ]+)`", self.doc):
            with self.subTest(local):
                command_tasks = set(local.split())
                self.assertTrue(command_tasks <= tasks, "CI에 없는 Gradle 작업입니다.")
                documented.update(command_tasks)
        self.assertEqual(documented, tasks, "CI의 공개 Gradle 작업 안내가 빠졌습니다.")

    def test_빌드_결과_확인이_CI와_같다(self):
        self.assertIn("frontend/dist/index.html", read(CI_SCRIPTS / "build.sh"))
        self.assertIn("frontend/dist/index.html", self.doc)

    def test_기본_구조_검사_파일을_안다(self):
        # Verify 실패를 재현할 때 commit됐는지 보는 파일입니다. 탐지 규칙 자체는 옮기지 않습니다.
        policy = CI_SCRIPTS / "checks" / "structure.sh"
        self.assertIn("checks/structure.sh", read(CI_SCRIPTS / "verify.sh"))
        required = re.findall(r"require_file (\S+)", read(policy))
        self.assertTrue(required, "구조 검사의 필수 파일 검사가 없습니다.")
        for path in required:
            # 백엔드 파일은 `backend/` 아래라고 한 번 적고 `gradlew`, `gradle/wrapper/`처럼 줄여 씁니다.
            short = path.removeprefix("backend/")
            candidates = {path, short, short.rsplit("/", 1)[0] + "/"}
            with self.subTest(path):
                self.assertTrue(any(f"`{c}`" in self.doc for c in candidates), "local-check.md 3절에 없습니다.")

    def test_시간_제한이_파이프라인과_같다(self):
        minutes = re.search(r"timeout\(time: (\d+), unit: 'MINUTES'\)", read(JENKINSFILE)).group(1)
        self.assertIn(f"시간 제한({minutes}분)", read(REFERENCES / "failure-guide.md"))

    def test_보안_사전_검사의_근거_파일이_RAG에_있다(self):
        guidance = read(REFERENCES / "security-preflight.md")
        documents = ROOT / "rag" / "src" / "main" / "resources" / "governance"
        cited = {value for value in backticked(guidance) if value.endswith(".md") and value != "PLAN.md"}
        self.assertTrue(cited)
        self.assertEqual(cited, {path.name for path in documents.glob("*.md")})


if __name__ == "__main__":
    unittest.main()
