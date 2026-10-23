"""templates/sync-template.sh가 템플릿 폴더를 템플릿 저장소의 루트에 스냅샷 커밋으로 올리는지 확인합니다.

실제 템플릿 저장소 대신 임시 폴더의 bare 저장소를 씁니다. git과 sh가 필요합니다(Windows는 Git Bash의 sh).

실행: python -m unittest discover -s development-guardrail/tests/templates
"""

import os
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[2] / "templates" / "sync-template.sh"
SRC = "development-guardrail/templates/frontend"


class SyncTemplateTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.tmp = Path(self._tmp.name)
        # 사용자 PC의 git 설정(서명, 줄바꿈 변환 등)이 결과를 바꾸지 않게 합니다.
        config = self.tmp / "gitconfig"
        config.write_text("[init]\n\tdefaultBranch = master\n[core]\n\tautocrlf = false\n", encoding="utf-8")
        self.env = {**os.environ, "GIT_CONFIG_GLOBAL": str(config), "GIT_CONFIG_NOSYSTEM": "1"}
        self.env.pop("SOURCE_REV", None)

        self.source = self.tmp / "source"
        self.git("init", "-q", str(self.source), cwd=self.tmp)
        self.write_source({"README.md": "템플릿\n", "gscode.yaml": "type: frontend\n", "frontend/src/main.ts": "main\n"})
        self.commit_source("첫 템플릿")

        self.target = self.tmp / "target.git"
        self.git("init", "-q", "--bare", str(self.target), cwd=self.tmp)

    def tearDown(self):
        self._tmp.cleanup()

    def git(self, *args, cwd):
        return subprocess.run(["git", *args], cwd=cwd, env=self.env, check=True, capture_output=True, text=True, encoding="utf-8").stdout

    def write_source(self, files):
        for path, text in files.items():
            file = self.source / SRC / path
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text(text, encoding="utf-8")

    def commit_source(self, message):
        self.git("add", "-A", cwd=self.source)
        self.git("-c", "user.name=t", "-c", "user.email=t@example.com", "commit", "-q", "-m", message, cwd=self.source)
        return self.git("rev-parse", "HEAD", cwd=self.source).strip()

    def sync(self, name="frontend", env=None):
        return subprocess.run(
            ["sh", str(SCRIPT), name, str(self.target)],
            cwd=self.source, env={**self.env, **(env or {})}, capture_output=True, text=True, encoding="utf-8",
        )

    def target_files(self):
        return sorted(self.git("ls-tree", "-r", "--name-only", "master", cwd=self.target).splitlines())

    def target_commits(self):
        return self.git("log", "--format=%s", "master", cwd=self.target).splitlines()

    def seed_target(self, files):
        """템플릿 저장소에 이미 커밋이 있는 상태(예: GitLab이 만든 README)를 만듭니다."""
        work = self.tmp / "seed"
        self.git("clone", "-q", str(self.target), str(work), cwd=self.tmp)
        for path, text in files.items():
            (work / path).write_text(text, encoding="utf-8")
        self.git("add", "-A", cwd=work)
        self.git("-c", "user.name=t", "-c", "user.email=t@example.com", "commit", "-q", "-m", "Initial commit", cwd=work)
        self.git("push", "-q", "origin", "HEAD:master", cwd=work)

    def test_empty_repository_gets_template_at_root(self):
        result = self.sync()

        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.target_files(), ["README.md", "frontend/src/main.ts", "gscode.yaml"])
        short = self.git("rev-parse", "--short", "HEAD", cwd=self.source).strip()
        self.assertEqual(self.target_commits(), [f"chore: 표준 템플릿 동기화 (S15P31A406@{short})"])

    def test_existing_files_are_replaced_without_force_push(self):
        self.seed_target({"README.md": "GitLab이 만든 README\n", "old.txt": "지울 파일\n"})

        result = self.sync()

        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.target_files(), ["README.md", "frontend/src/main.ts", "gscode.yaml"])
        self.assertEqual(self.git("show", "master:README.md", cwd=self.target), "템플릿\n")
        # 기존 커밋 위에 쌓여야 force push 없이 올라갑니다.
        self.assertEqual(self.target_commits()[1:], ["Initial commit"])

    def test_no_commit_when_nothing_changed(self):
        self.sync()

        result = self.sync()

        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("바뀐 내용이 없어", result.stdout)
        self.assertEqual(len(self.target_commits()), 1)

    def test_file_deleted_in_source_is_deleted_in_template(self):
        self.sync()
        (self.source / SRC / "frontend/src/main.ts").unlink()
        self.commit_source("파일 삭제")

        result = self.sync()

        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.target_files(), ["README.md", "gscode.yaml"])

    def test_source_rev_selects_commit(self):
        first = self.git("rev-parse", "HEAD", cwd=self.source).strip()
        self.write_source({"gscode.yaml": "type: changed\n"})
        self.commit_source("다음 커밋")

        result = self.sync(env={"SOURCE_REV": first})

        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.git("show", "master:gscode.yaml", cwd=self.target), "type: frontend\n")

    def test_unknown_template_fails_without_touching_repository(self):
        result = self.sync(name="mobile")

        self.assertEqual(result.returncode, 1)
        self.assertIn("development-guardrail/templates/mobile", result.stderr)
        self.assertEqual(self.git("for-each-ref", cwd=self.target), "")


if __name__ == "__main__":
    unittest.main()
