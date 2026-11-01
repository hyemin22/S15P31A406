"""policies/의 규칙 파일이 정해진 형식을 따르는지 확인합니다.

규칙 파일은 get_rules·get_rule 응답으로 AI에게 그대로 전달되므로, 머리말 항목과 본문 절이 빠지거나
탐지 방법이 섞이지 않았는지 봅니다. 형식은 development-guardrail/policies/README.md에 있습니다.

실행: python -m unittest discover -s development-guardrail/tests/policies
"""

import re
import unittest
from pathlib import Path

POLICIES = Path(__file__).resolve().parents[2] / "policies"

REQUIRED_KEYS = ["id", "title", "version", "severity", "app_types", "summary", "auto_fix_allowed"]
# 선택 머리말입니다. auto_check는 Jenkins 자동 검사를 켠 규칙만 true로 적습니다(ADR 0025).
OPTIONAL_KEYS = ["auto_check"]
# 마지막 검사 버전(common/rules RuleChecks)에 검사 구현이 있는 규칙입니다. 검사 구현을 더하면 함께 고칩니다.
CHECKABLE = {"G-04", "G-05", "G-14"}
SEVERITIES = {"BLOCK", "WARN", "INFO"}
APP_TYPES = {"frontend", "fullstack"}
SECTIONS = ["규칙", "이유", "지키는 예시", "어기는 예시", "고치는 방법"]
AREAS = {"common", "frontend", "backend"}
# 탐지 방법을 적었을 때 흔히 쓰는 말입니다. 규칙 파일에는 탐지 방법을 쓰지 않습니다.
DETECTION_WORDS = ["정규식", "정규 표현식", "regex", "탐지 방법", "검사 대상 파일"]


def rule_files():
    return sorted(p for p in POLICIES.rglob("*.md") if p.name != "README.md")


def parse(path):
    """머리말(`키: 값`, `키: [값, 값]`)과 본문을 나눕니다."""
    text = path.read_text(encoding="utf-8").replace("\r\n", "\n")
    match = re.match(r"---\n(.*?)\n---\n(.*)", text, re.S)
    if not match:
        raise AssertionError(f"{path.name}: 맨 위에 --- 로 감싼 머리말이 없습니다.")
    meta = {}
    for line in match.group(1).splitlines():
        key, sep, value = line.partition(":")
        if not sep:
            raise AssertionError(f"{path.name}: 머리말 줄 형식이 아닙니다: {line}")
        value = value.strip()
        if value.startswith("[") and value.endswith("]"):
            value = [item.strip() for item in value[1:-1].split(",") if item.strip()]
        meta[key.strip()] = value
    return meta, match.group(2)


def sections(body):
    """`## 제목` 절을 순서대로 (제목, 내용)으로 돌려줍니다. 코드 블록 안의 #은 절로 보지 않습니다."""
    result, in_code = [], False
    for line in body.splitlines():
        if line.startswith("```"):
            in_code = not in_code
        if not in_code and line.startswith("## "):
            result.append([line[3:].strip(), ""])
        elif result:
            result[-1][1] += line + "\n"
    return [(title, content.strip()) for title, content in result]


class PolicyFileTest(unittest.TestCase):
    def test_규칙_파일이_있다(self):
        self.assertTrue(rule_files(), "policies/에 규칙 파일이 없습니다.")

    def test_설계_문서의_규칙이_모두_있다(self):
        ids = {parse(p)[0]["id"] for p in rule_files()}
        self.assertEqual({f"G-{n:02d}" for n in range(1, 15)} - ids, set())

    def test_머리말(self):
        seen = set()
        for path in rule_files():
            with self.subTest(path.name):
                meta, _ = parse(path)
                self.assertEqual([k for k in REQUIRED_KEYS if k not in meta], [], "빠진 머리말")
                self.assertEqual(set(meta) - set(REQUIRED_KEYS) - set(OPTIONAL_KEYS), set(), "정하지 않은 머리말")
                self.assertRegex(meta["id"], r"^G-\d{2}$")
                self.assertEqual(path.stem, meta["id"], "파일 이름과 id가 다릅니다.")
                self.assertNotIn(meta["id"], seen, "id가 겹칩니다.")
                seen.add(meta["id"])
                self.assertIn(path.parent.name, AREAS)
                self.assertRegex(meta["version"], r"^[1-9]\d*$")
                self.assertIn(meta["severity"], SEVERITIES)
                self.assertIsInstance(meta["app_types"], list)
                self.assertTrue(meta["app_types"])
                self.assertEqual(set(meta["app_types"]) - APP_TYPES, set())
                if path.parent.name == "backend":
                    self.assertEqual(meta["app_types"], ["fullstack"], "백엔드 규칙은 fullstack에만 적용합니다.")
                self.assertTrue(meta["title"] and meta["summary"])
                self.assertIn(meta["auto_fix_allowed"], {"true", "false"})
                self.assertIn(meta.get("auto_check", "false"), {"true", "false"})
                if meta.get("auto_check") == "true":
                    self.assertIn(meta["id"], CHECKABLE, "검사 구현이 없는 규칙은 auto_check: true를 쓰지 않습니다.")

    def test_검사_구현이_있는_규칙은_자동_검사를_켠다(self):
        checked = {parse(path)[0]["id"] for path in rule_files() if parse(path)[0].get("auto_check") == "true"}
        self.assertEqual(checked, CHECKABLE)

    def test_본문_절(self):
        for path in rule_files():
            with self.subTest(path.name):
                found = sections(parse(path)[1])
                self.assertEqual([title for title, _ in found], SECTIONS)
                self.assertEqual([title for title, content in found if not content], [], "비어 있는 절")

    def test_탐지_방법을_쓰지_않는다(self):
        for path in rule_files():
            with self.subTest(path.name):
                text = path.read_text(encoding="utf-8").lower()
                self.assertEqual([w for w in DETECTION_WORDS if w.lower() in text], [])


if __name__ == "__main__":
    unittest.main()
