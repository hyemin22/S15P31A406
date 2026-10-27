"""백업·삭제 PostgreSQL 테스트가 CI에서 누락되거나 건너뛰어지면 실패시킨다."""

from pathlib import Path
import sys
import xml.etree.ElementTree as ET

REQUIRED = {
    "kr.co.gscode.management.lifecycle.backup.SharedDatabaseBackupLocalTest": 5,
    "kr.co.gscode.management.lifecycle.backup.SharedAppTablesLocalTest": 10,
}


def verify(directory: Path) -> int:
    executed = 0
    for name, minimum in REQUIRED.items():
        path = directory / f"TEST-{name}.xml"
        if not path.is_file():
            raise ValueError(f"필수 PostgreSQL 테스트 보고서가 없습니다: {name}")
        suite = ET.parse(path).getroot()
        cases = suite.findall("testcase")
        if suite.get("name") != name or len(cases) < minimum:
            raise ValueError(f"필수 PostgreSQL 테스트가 누락되었습니다: {name}")
        if any(int(suite.get(key, "0")) for key in ("skipped", "failures", "errors")):
            raise ValueError(f"PostgreSQL 테스트에 실패 또는 skip이 있습니다: {name}")
        if any(case.find(tag) is not None for case in cases for tag in ("skipped", "failure", "error")):
            raise ValueError(f"PostgreSQL 테스트에 실패 또는 skip이 있습니다: {name}")
        executed += len(cases)
    return executed


if __name__ == "__main__":
    default = Path(__file__).resolve().parents[3] / "ops/backend/build/test-results/test"
    directory = Path(sys.argv[1]) if len(sys.argv) > 1 else default
    try:
        count = verify(directory)
    except (ValueError, OSError, ET.ParseError) as error:
        print(error, file=sys.stderr)
        sys.exit(1)
    print(f"필수 PostgreSQL 백업·삭제 테스트 {count}개 실행 확인(skip 없음)")
