"""fullstack 템플릿의 앱 DB 모듈(ADR 0035 4·7) 테스트.

- 설정 계약: 배포 정의 저장소 앱 차트가 기대하는 값(연결 풀, Flyway group, ddl-auto, 마이그레이션 지원 표시)을 템플릿이 지키는지 봅니다.
- 실제 실행(선택): 템플릿 백엔드 jar를 만들어 차트의 마이그레이션 Job처럼 띄우고 종료 코드를 봅니다.
  java·docker가 필요하고 오래 걸리므로 GSCODE_TEMPLATE_APP_TEST=1일 때만 돕니다.
  python -m unittest discover -s development-guardrail/tests/templates
"""

import os
import shutil
import socket
import subprocess
import tempfile
import time
import unittest
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
TEMPLATE = ROOT / "development-guardrail" / "templates" / "fullstack"
BACKEND = TEMPLATE / "backend"
APPLICATION_YAML = BACKEND / "src" / "main" / "resources" / "application.yaml"
RUN_APP = os.environ.get("GSCODE_TEMPLATE_APP_TEST") == "1"


class 설정_계약(unittest.TestCase):
    def setUp(self):
        self.yaml = APPLICATION_YAML.read_text(encoding="utf-8")

    def test_연결_풀은_하나다(self):
        self.assertIn("maximum-pool-size: 1", self.yaml)
        self.assertIn("driver-class-name: software.amazon.jdbc.Driver", self.yaml)

    def test_고정_풀에는_idle_timeout을_두지_않는다(self):
        # minimum-idle이 최대와 같으면 Hikari가 idle-timeout을 무시하고 기동 때마다 경고합니다(S15P31A406-508).
        self.assertIn("minimum-idle: 1", self.yaml)
        self.assertNotIn("idle-timeout", self.yaml)

    def test_Flyway는_기동때_끄고_한_트랜잭션으로_묶는다(self):
        for line in ("enabled: false", "group: true", "mixed: false", "out-of-order: false", "clean-disabled: true"):
            with self.subTest(line):
                self.assertIn(line, self.yaml)

    def test_ddl_auto는_none이다(self):
        self.assertIn("ddl-auto: none", self.yaml)

    def test_마이그레이션_전용_모드를_지원한다고_표시한다(self):
        manifest = (TEMPLATE / "gscode.yaml").read_text(encoding="utf-8")
        self.assertIn("capabilities: [app-db-migrate-only]", manifest)
        main = (BACKEND / "src/main/kotlin/kr/co/gscode/app/global/db/MigrateOnly.kt").read_text(encoding="utf-8")
        self.assertIn('"GSCODE_DB_MIGRATE_ONLY"', main)


def _base_env() -> dict:
    """지금 환경에서 DB·플랫폼 값만 뺍니다. PATH·TEMP 등은 둡니다(Windows의 Tomcat 임시 폴더)."""
    return {k: v for k, v in os.environ.items() if not k.startswith(("SPRING_", "GSCODE_", "SERVER_"))}


def _free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


@unittest.skipUnless(RUN_APP and shutil.which("java") and shutil.which("docker"), "GSCODE_TEMPLATE_APP_TEST=1, java, docker가 필요합니다.")
class 실제_실행(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        gradlew = BACKEND / ("gradlew.bat" if os.name == "nt" else "gradlew")
        subprocess.run([str(gradlew), "bootJar", "-q"], cwd=BACKEND, check=True, timeout=900)
        cls.jar = next((BACKEND / "build" / "libs").glob("*[!n].jar"))  # -plain.jar 제외
        cls.container = subprocess.run(
            ["docker", "run", "-d", "--rm", "-e", "POSTGRES_PASSWORD=test", "-p", "127.0.0.1::5432", "postgres:16-alpine"],
            check=True, capture_output=True, text=True,
        ).stdout.strip()
        cls.port = subprocess.run(["docker", "port", cls.container, "5432"], check=True, capture_output=True, text=True).stdout.split(":")[-1].strip()
        for _ in range(60):
            if subprocess.run(["docker", "exec", cls.container, "pg_isready", "-U", "postgres", "-h", "127.0.0.1"], capture_output=True).returncode == 0:
                break
            time.sleep(1)
        cls.work = Path(tempfile.mkdtemp())

    @classmethod
    def tearDownClass(cls):
        subprocess.run(["docker", "rm", "-f", cls.container], capture_output=True)
        shutil.rmtree(cls.work, ignore_errors=True)

    def _psql(self, sql: str) -> str:
        return subprocess.run(
            ["docker", "exec", self.container, "psql", "-U", "postgres", "-tAc", sql], check=True, capture_output=True, text=True
        ).stdout.strip()

    def _migrate(self, database: str, files: dict) -> int:
        self._psql(f"CREATE DATABASE {database}")
        location = self.work / database
        location.mkdir()
        for name, sql in files.items():
            (location / name).write_text(sql, encoding="utf-8")
        # 앱 차트 migration-job.yaml이 넣는 값(로컬 비밀번호 방식)과 같습니다. 현업자 환경 변수는 넣지 않습니다.
        env = {
            **_base_env(),
            "GSCODE_DB_MIGRATE_ONLY": "true",
            "SPRING_FLYWAY_ENABLED": "true",
            "SPRING_DATASOURCE_URL": f"jdbc:aws-wrapper:postgresql://127.0.0.1:{self.port}/{database}?wrapperPlugins=",
            "SPRING_DATASOURCE_USERNAME": "postgres",
            "SPRING_DATASOURCE_PASSWORD": "test",
            "SPRING_FLYWAY_LOCATIONS": f"filesystem:{location.as_posix()}",
        }
        # 웹 서버가 뜨면 끝나지 않으므로 시간 제한으로 잡습니다(Job 제한 600초 대신 120초).
        return subprocess.run(["java", "-jar", str(self.jar)], env=env, capture_output=True, timeout=120).returncode

    def test_마이그레이션_전용_모드는_Flyway_뒤_0으로_끝난다(self):
        code = self._migrate("ok_db", {"V1__create.sql": "CREATE TABLE item (id BIGINT PRIMARY KEY);"})
        self.assertEqual(0, code)
        self.assertEqual("1", self._psql("SELECT count(*) FROM pg_database WHERE datname = 'ok_db'"))
        tables = subprocess.run(
            ["docker", "exec", self.container, "psql", "-U", "postgres", "-d", "ok_db", "-tAc", "SELECT count(*) FROM pg_tables WHERE tablename = 'item'"],
            check=True, capture_output=True, text=True,
        ).stdout.strip()
        self.assertEqual("1", tables)

    def test_마이그레이션이_실패하면_0이_아닌_코드로_끝나고_모두_되돌린다(self):
        code = self._migrate(
            "broken_db",
            {"V1__create.sql": "CREATE TABLE item (id BIGINT PRIMARY KEY);", "V2__broken.sql": "INSERT INTO missing VALUES (1);"},
        )
        self.assertNotEqual(0, code)
        tables = subprocess.run(
            ["docker", "exec", self.container, "psql", "-U", "postgres", "-d", "broken_db", "-tAc", "SELECT count(*) FROM pg_tables WHERE tablename = 'item'"],
            check=True, capture_output=True, text=True,
        ).stdout.strip()
        self.assertEqual("0", tables)

    def test_DB_없이_뜬다(self):
        port = _free_port()
        env = {**_base_env(), "SERVER_PORT": str(port)}
        process = subprocess.Popen(["java", "-jar", str(self.jar)], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            for _ in range(90):
                try:
                    with urllib.request.urlopen(f"http://127.0.0.1:{port}/actuator/health", timeout=2) as response:
                        self.assertEqual(200, response.status)
                        return
                except OSError:
                    self.assertIsNone(process.poll(), "앱이 DB 없이 뜨지 못하고 끝났습니다.")
                    time.sleep(1)
            self.fail("90초 안에 헬스체크가 응답하지 않았습니다.")
        finally:
            process.kill()
            process.wait()


if __name__ == "__main__":
    unittest.main()
