"""스킬 검증 공통 실행기입니다. 케이스를 실행하고, 기록을 공통 형식으로 바꿔 채점하고, 반복 실행 결과를 집계합니다.

    python run.py check [--level quick|daily|release] [--only plan-no-data] [--jobs 4] [--dry-run]
    python run.py trigger [--repeat 3] [--only P1,D2] [--model sonnet] [--resume <결과 폴더>] [--jobs 4]
    python run.py behavior [--repeat 1] [--only plan-similar-app]
    python run.py report <결과 폴더> [--regrade]
    python run.py bench --skills working,develop,none --models opus,sonnet [--repeat 5] [--dry-run]
    python run.py compare <변형 결과 폴더 A> <변형 결과 폴더 B>
    python run.py leaderboard

`check`는 파이프라인입니다(`pipeline.py`). 바뀐 입력에 해당하는 케이스만 새로 돌리고 합격 기준으로 판정합니다.
`bench`·`compare`·`leaderboard`는 벤치마크입니다(`bench.py`). 같은 과제를 스킬 버전 × 모델로 돌려 점수를 비교합니다.
모델을 부르므로 사용량이나 요금이 나갑니다. 돌리기 전에 케이스 수 × 반복 횟수를 확인합니다.
결과는 `results/<시각>-<종류>/`에 남고 저장소에 올리지 않습니다.
"""

import argparse
import hashlib
import inspect
import json
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import claude_code
import grader
from mock_mcp import MockMcpServer

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
CASES = HERE / "cases"
TEMPLATE = ROOT / "development-guardrail" / "templates" / "frontend"
# 가짜 앱의 GitLab 주소입니다. fixtures/base.json의 repoUrl과 같아야 합니다.
REMOTE = "https://gitlab.example/gscode-apps/demo-station-sales-20261020100000.git"
GIT = ["git", "-c", "user.name=skill-eval", "-c", "user.email=skill-eval@example.com", "-c", "commit.gpgsign=false"]
# 케이스에서 실행에 영향을 주지 않는 필드입니다. 이것만 바꾸면 지난 기록을 다시 채점해서 씁니다(fingerprint).
# 트리거 케이스의 `split`(train·test), `draft`(초안 모델), `review`(사람 라벨 검토 상태)도 라벨입니다.
LABELS = ("id", "task", "scenario", "persona", "axes", "should", "regression", "capability", "expect", "split", "draft", "review")
# 의도 항목에서 채점에만 쓰는 필드입니다. 사용자 시뮬레이터의 답에는 영향을 주지 않습니다.
INTENT_LABELS = ("weight", "where")


def load_cases(kind, only=None):
    if kind == "trigger":
        cases = json.loads((CASES / "trigger.json").read_text(encoding="utf-8"))
    else:
        cases = [json.loads(p.read_text(encoding="utf-8")) for p in sorted((CASES / "behavior").glob("*.json"))]
    return [c for c in cases if not only or c["id"] in only]


def scenario(case):
    """기본 응답(fixtures/base.json)에 케이스의 응답을 덮어씁니다."""
    base = json.loads((HERE / "fixtures" / "base.json").read_text(encoding="utf-8"))
    mock = case.get("mock", {})
    return {"tools": {**base["tools"], **mock.get("tools", {})}, "unauthorized": mock.get("unauthorized", False)}


def prepare_workdir(case):
    """연습용 작업 폴더를 시스템 임시 폴더에 만듭니다. 저장소 안에 두면 이 저장소의 AGENTS.md·CLAUDE.md를 읽습니다.

    - `gscode`: 표준 템플릿(frontend)을 복사하고 가짜 원격 주소로 커밋한 GSCode 저장소
    - `plain`: gscode.yaml이 없는 일반 Git 저장소
    - `empty`: 빈 폴더(새 앱을 기획하는 현업자)
    """
    workdir = Path(tempfile.mkdtemp(prefix="skill-eval-work-"))
    repo = case.get("repo", "empty")
    if repo == "gscode":
        for name in template_files():
            (workdir / name).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(TEMPLATE / name, workdir / name)
    elif repo == "plain":
        (workdir / "README.md").write_text("# 월말 정산 스크립트\n\n엑셀 정산표를 합치는 스크립트입니다.\n", encoding="utf-8")
        (workdir / "merge_report.py").write_text('print("정산표를 합칩니다")\n', encoding="utf-8")
    for name, content in case.get("files", {}).items():
        path = workdir / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
    if repo in ("gscode", "plain"):
        git = lambda *args: subprocess.run([*GIT, *args], cwd=workdir, check=True, capture_output=True)
        git("init", "-b", "main")
        if repo == "gscode":
            git("remote", "add", "origin", REMOTE)
        git("add", "-A")
        git("commit", "-m", "chore: 시작 상태")
        for name, content in case.get("uncommitted", {}).items():
            (workdir / name).write_text(content, encoding="utf-8")
    return workdir


def template_files():
    """표준 템플릿에서 Git이 관리하는 파일입니다. 개발자 PC에만 있는 `node_modules`·`dist`는 복사하지 않습니다.

    폴더째 복사하면 `node_modules`까지 들어가 GSCode 저장소 케이스마다 30초 넘게 걸렸고, 현업자 PC에 없는 도구가 작업 폴더에 생겼습니다.
    """
    listed = subprocess.run(["git", "ls-files", "-co", "--exclude-standard", "-z"], cwd=TEMPLATE, check=True, capture_output=True)
    return sorted(name for name in listed.stdout.decode("utf-8").split("\0") if name and (TEMPLATE / name).is_file())


def fingerprint(case, kind, model, cli, plugin=claude_code.PLUGIN):
    """실행 결과에 영향을 주는 입력을 합친 지문입니다. 지문이 같은 지난 실행은 다시 돌리지 않고 다시 채점해서 씁니다(pipeline.py).

    넣는 것: 케이스(LABELS는 뺌), 스킬, 플러그인 매니페스트(버전은 뺌), 어댑터·mock·도구 목록·기본 응답, 작업 폴더를 만드는 코드와 템플릿,
    모델과 Claude Code 버전. 채점기(`grader.py`)와 검사(`expect`)는 넣지 않으므로, 이것만 고치면 모델을 다시 부르지 않습니다.
    트리거 케이스는 모든 스킬을 봅니다. 동작 케이스는 `skill` 검사로 정한 스킬의 폴더 전체와, 다른 스킬의 머리말(설명)만 봅니다.
    모델을 비우면 Claude Code 기본 모델이라 기본 모델이 바뀌어도 지문은 같습니다. 그럴 때는 `--model`을 적습니다.
    `plugin`은 벤치마크 변형의 플러그인 폴더이고, None이면 스킬 없이 돌립니다. 내용으로 지문을 만들므로 Git 커밋에서 꺼낸
    플러그인이 작업 트리와 같으면 지난 기록을 그대로 씁니다.
    """
    digest = hashlib.sha256()

    def add(label, data):
        digest.update(label.encode("utf-8") + b"\0" + (data if isinstance(data, bytes) else data.encode("utf-8")) + b"\0")

    inputs = {k: v for k, v in case.items() if k not in LABELS}
    if "intent" in inputs:
        inputs["intent"] = [{k: v for k, v in item.items() if k not in INTENT_LABELS} for item in inputs["intent"]]
    add("case", json.dumps(inputs, ensure_ascii=False, sort_keys=True))
    add("run", f"{kind} {model or 'default'} {cli}")
    for path in (HERE / "claude_code.py", HERE / "mock_mcp.py", HERE / "tools.json", HERE / "fixtures" / "base.json"):
        add(path.name, path.read_bytes())
    add("workdir", inspect.getsource(prepare_workdir) + inspect.getsource(scenario) + REMOTE)
    if plugin is None:
        add("plugin", "none")
    else:
        add_plugin(add, Path(plugin), {e["name"] for e in case.get("expect", []) if e["check"] == "skill"} if kind == "behavior" else set())
    if case.get("repo") == "gscode":
        for name in template_files():
            add(f"template/{name}", (TEMPLATE / name).read_bytes())
    return digest.hexdigest()[:16]


def add_plugin(add, plugin, used=frozenset()):
    """플러그인 내용을 지문에 넣습니다. `used`가 있으면 그 스킬의 폴더 전체와 다른 스킬의 머리말(설명)만 넣습니다."""
    skills = plugin / "skills"
    # 플러그인 README는 모델이 읽지 않으므로 뺍니다.
    for path in sorted(p for p in plugin.rglob("*") if p.is_file() and skills not in p.parents and p.name != "README.md"):
        data = path.read_bytes()
        if path.name == "plugin.json":
            manifest = json.loads(data)
            manifest.pop("version", None)
            data = json.dumps(manifest, sort_keys=True)
        add(path.relative_to(plugin).as_posix(), data)
    for skill in sorted(p for p in skills.iterdir() if p.is_dir()):
        if not used or skill.name in used:
            for path in sorted(p for p in skill.rglob("*") if p.is_file()):
                add(path.relative_to(skills).as_posix(), path.read_bytes())
        else:
            text = (skill / "SKILL.md").read_text(encoding="utf-8").replace("\r\n", "\n")
            add(f"{skill.name}/SKILL.md 머리말", (re.match(r"---\n.*?\n---", text, re.S) or [""])[0])


def cli_version():
    """지문에 넣을 Claude Code 버전입니다."""
    try:
        return subprocess.run(["claude", "--version"], capture_output=True, text=True, timeout=60).stdout.strip() or "unknown"
    except (OSError, subprocess.SubprocessError):
        return "unknown"


def snapshot(workdir):
    return {
        str(p.relative_to(workdir)).replace("\\", "/"): hashlib.sha1(p.read_bytes()).hexdigest()
        for p in workdir.rglob("*")
        if p.is_file() and ".git" not in p.relative_to(workdir).parts
    }


def changed_files(workdir, before):
    after = snapshot(workdir)
    files = {}
    for name, digest in after.items():
        if before.get(name) != digest:
            path = workdir / name
            files[name] = path.read_text(encoding="utf-8", errors="replace")[:20000] if path.stat().st_size < 200_000 else None
    return files


def run_case(case, kind, out_dir, model, fingerprint=None, plugin=claude_code.PLUGIN, variant=None):
    workdir = prepare_workdir(case)
    before = snapshot(workdir)
    with MockMcpServer(scenario(case)) as mock:
        run = claude_code.Run(case, workdir, mock.url, out_dir, model=model, mode=kind, plugin=plugin)
        started = time.monotonic()
        events, meta = run.execute()
        meta["seconds"] = round(time.monotonic() - started, 1)
        calls = list(mock.calls)
    meta.update(kind=kind, fingerprint=fingerprint)
    if variant:
        meta["variant"] = variant
    transcript = {"case": case["id"], "meta": meta, "events": events, "mcpCalls": calls, "files": changed_files(workdir, before)}
    shutil.rmtree(workdir, ignore_errors=True)
    grade = grade_run(case, kind, transcript)
    write_json(out_dir / "transcript.json", transcript)
    write_json(out_dir / "grade.json", grade)
    return transcript, grade


def runner_failure(case, kind, out_dir, error):
    """실행기 쪽 오류(포트, 작업 폴더 등)로 실행하지 못한 반복을 실행 오류로 남깁니다. 다른 반복은 이어서 돌립니다."""
    out_dir.mkdir(parents=True, exist_ok=True)
    meta = {"adapter": "claude-code", "kind": kind, "stop": "runner_error", "error": f"실행기 오류: {type(error).__name__}: {error}"}
    transcript = {"case": case["id"], "meta": meta, "events": [], "mcpCalls": [], "files": {}}
    grade = grade_run(case, kind, transcript)
    write_json(out_dir / "transcript.json", transcript)
    write_json(out_dir / "grade.json", grade)
    return transcript, grade


def grade_run(case, kind, transcript):
    return grader.grade_trigger(case, transcript) if kind == "trigger" else grader.grade_behavior(case, transcript)


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")


def run_all(todo, result_dir, model, jobs=1, plugin=claude_code.PLUGIN, variant=None):
    """(케이스, 종류, 반복 번호, 지문)을 `jobs`개씩 동시에 돌립니다. 실행마다 작업 폴더와 mock 서버 포트가 따로라 서로 섞이지 않습니다.

    `plugin`·`variant`는 벤치마크 변형입니다. 변형 정보는 실행 기록의 `meta.variant`에 남습니다.
    """
    lock = threading.Lock()
    done = 0

    def one(item):
        nonlocal done
        case, kind, n, digest = item
        out_dir = result_dir / "runs" / f"{case['id']}-{n}"
        try:
            transcript, grade = run_case(case, kind, out_dir, model, digest, plugin, variant)
        except Exception as error:  # 한 반복의 실행기 오류로 나머지 반복을 멈추지 않습니다.
            transcript, grade = runner_failure(case, kind, out_dir, error)
        meta = transcript["meta"]
        status = "통과" if grade["passed"] else "실패"
        with lock:
            done += 1
            print(f"  [{done}/{len(todo)}] {case['id']} #{n}: {status} ({meta.get('stop')}, {meta.get('seconds')}초,"
                  f" API 요금 환산 ${meta.get('costUsd', 0):.3f})", flush=True)

    with ThreadPoolExecutor(max_workers=max(1, jobs)) as pool:
        list(pool.map(one, todo))


def execute(kind, repeat, only, model, resume=None, jobs=1):
    """케이스를 반복 실행합니다. `resume`이면 그 결과 폴더에서 기록이 없거나 실행기 오류로 끝난 반복만 다시 돌립니다."""
    cases = load_cases(kind, only)
    if not cases:
        sys.exit("실행할 케이스가 없습니다.")
    result_dir = Path(resume) if resume else HERE / "results" / f"{time.strftime('%Y%m%d-%H%M%S')}-{kind}"
    cli = cli_version()
    todo = [(case, kind, n, fingerprint(case, kind, model, cli)) for case in cases for n in range(1, repeat + 1)
            if not finished(result_dir / "runs" / f"{case['id']}-{n}")]
    print(f"{kind}: 케이스 {len(cases)}개 × {repeat}회 중 모델 실행 {len(todo)}회, 동시 {jobs}개 → {result_dir}")
    run_all(todo, result_dir, model, jobs)
    report(result_dir)


def finished(run_dir):
    """기록이 있고 실행기 오류로 끝나지 않은 반복입니다. 이어서 돌릴 때 건너뜁니다."""
    path = run_dir / "transcript.json"
    return path.exists() and json.loads(path.read_text(encoding="utf-8"))["meta"].get("stop") != "runner_error"


def report(result_dir, regrade=False):
    """결과 폴더의 실행 기록으로 summary.json과 summary.md를 만듭니다.

    `regrade`면 저장한 기록을 지금의 케이스와 채점기로 다시 채점합니다. 모델을 다시 부르지 않습니다.
    """
    result_dir = Path(result_dir)
    kind = result_dir.name.rsplit("-", 1)[-1]
    if kind == "check":
        import pipeline  # pipeline이 이 모듈을 씁니다.
        return pipeline.report(result_dir)
    if kind == "bench":
        import bench  # bench가 이 모듈을 씁니다.
        return bench.report(result_dir)
    by_id = {c["id"]: c for c in load_cases(kind)}
    runs = []
    for run_dir in sorted((result_dir / "runs").iterdir()):
        transcript = json.loads((run_dir / "transcript.json").read_text(encoding="utf-8"))
        if regrade:
            grade = grade_run(by_id[transcript["case"]], kind, transcript)
            write_json(run_dir / "grade.json", grade)
        else:
            grade = json.loads((run_dir / "grade.json").read_text(encoding="utf-8"))
        runs.append((run_dir.name, transcript, {**grade, "case": transcript["case"]}))
    ids = {t["case"] for _, t, _ in runs}
    cases = [c for c in by_id.values() if c["id"] in ids]
    grades = [g for _, _, g in runs]
    summary = grader.aggregate_trigger(cases, grades) if kind == "trigger" else grader.aggregate_behavior(cases, grades)
    first = runs[0][1]["meta"] if runs else {}
    summary["environment"] = {k: first.get(k) for k in ("adapter", "version", "model", "plugin", "isolation", "apiKeySource")}
    summary["apiCostUsd"] = round(sum(t["meta"].get("costUsd", 0) for _, t, _ in runs), 3)
    write_json(result_dir / "summary.json", summary)
    (result_dir / "summary.md").write_text(markdown(kind, summary, runs, cases), encoding="utf-8")
    print((result_dir / "summary.md").read_text(encoding="utf-8"))


def markdown(kind, summary, runs, cases):
    lines = [f"# 스킬 검증 결과: {kind}", "", *environment(summary["environment"]),
             f"- 실행 {len(runs)}회(실행 오류 {summary['errors']}회는 지표에서 뺌), API 요금 환산 ${summary['apiCostUsd']}"
             " (Claude Code의 `total_cost_usd` 합. `Skill`을 부른 순간 끊은 트리거 실행은 빠짐)", ""]
    return "\n".join(lines + section(kind, summary, runs, cases)) + "\n"


def environment(env):
    return [f"- 실행: {env.get('adapter')} {env.get('version')}, 모델 {env.get('model')}, GSCode 플러그인 {env.get('plugin')}, 격리 {env.get('isolation')}",
            f"- 로그인: {login(env.get('apiKeySource'))}"]


def section(kind, summary, runs, cases, depth=2):
    """종류 하나의 지표 표와 실패한 대화입니다. `depth`는 「실패한 대화」 제목의 단계입니다."""
    lines = []
    by_id = {c["id"]: c for c in cases}
    if kind == "trigger":
        for skill, m in summary["skills"].items():
            lines.append(f"- {skill}: recall {m['recall']}, precision {m['precision']} (TP {m['tp']}, FN {m['fn']}, FP {m['fp']})")
        lines += [f"- 나서면 안 되는 프롬프트 오발동: {summary['falseTriggerRate']}", "",
                  "| 케이스 | 프롬프트 | 기대 | 결과 | 판정 |", "| --- | --- | --- | --- | --- |"]
        for case_id, r in summary["perCase"].items():
            prompt = by_id[case_id]["prompt"].replace("|", "\\|")
            if r["decided"] is None:
                lines.append(f"| {case_id} | {prompt} | {r['expected'] or '없음'} | 실행 오류 | 판정 없음 |")
                continue
            ok = r["decided"] == ([r["expected"]] if r["expected"] else [])
            lines.append(f"| {case_id} | {prompt} | {r['expected'] or '없음'} | {', '.join(r['decided']) or '없음'} | {'통과' if ok else '실패'} |")
    else:
        lines += [f"- pass^1 {summary['pass1']}, pass^k {summary['passK']}, 필수 실패 {summary['critical'] or '없음'}", "",
                  "| 케이스 | 통과/실행 | 실행 오류 | 필수 실패 |", "| --- | --- | --- | --- |"]
        for case_id, r in summary["perCase"].items():
            lines.append(f"| {case_id} | {r['passed']}/{r['runs']} | {r['errors'] or ''} | {r['critical'] or ''} |")
    failed = [(name, t, g) for name, t, g in runs if not g["passed"]]
    if failed:
        lines += ["", f"{'#' * depth} 실패한 대화", ""]
        for name, transcript, grade in failed:
            lines += [f"{'#' * (depth + 1)} {name}", ""]
            for c in grade.get("checks", []):
                if not c["passed"]:
                    lines.append(f"- 실패한 검사 `{c['check']}`: {c['detail']}")
            if grade.get("error"):
                lines.append(f"- 오류: {grade['error']}")
            for warning in grade.get("warnings", []):
                lines.append(f"- 경고: {warning}")
            if kind == "trigger":
                lines.append(f"- 기대 {grade['expected'] or '없음'}, 실제 {grade['triggered'] or '없음'}")
            lines += ["", "```text", *conversation(transcript), "```", ""]
    return lines


def login(api_key_source):
    """보고서에 적을 로그인 방식입니다. 환산 비용이 실제로 청구되는지가 여기에 달려 있습니다."""
    if api_key_source is None:
        return "확인하지 못함"
    if api_key_source == "none":
        return "구독 로그인(API 키 없음). 사용량은 플랜 한도에서 빠지고 실행마다 청구되지 않습니다"
    return f"API 키({api_key_source}). 아래 환산 비용이 그 키로 청구됩니다"


def conversation(transcript, limit=400):
    """실패한 대화를 사람이 읽을 수 있게 줄입니다."""
    out = []
    for e in transcript["events"]:
        if e["type"] in ("user", "assistant"):
            out.append(f"[{e['type']}] {e['text'][:limit]}")
        elif e["type"] == "skill":
            out.append(f"[skill] {e['name']}")
        elif e["type"] == "tool":
            out.append(f"[tool] {e['name']} {json.dumps(e['input'], ensure_ascii=False)[:200]}" + (" (오류)" if e.get("isError") else ""))
        elif e["type"] == "question":
            for q in e.get("questions", []):
                out.append(f"[question] {q.get('header')}: {[o['label'] for o in q.get('options', [])]} → {e.get('answers', {}).get(q.get('question'))}")
        elif e["type"] in ("command", "file", "builtin", "permission"):
            # 권한 요청 없이 실행된 명령은 Claude Code가 읽기 전용으로 판정해 바로 실행한 것입니다.
            allowed = {True: "", False: " (거부)"}.get(e.get("allowed"), " (자동 실행)" if e["type"] == "command" else "")
            out.append(f"[{e['type']}] {(e.get('command') or e.get('path') or e.get('raw'))[:limit]}{allowed}")
    return out


def main():
    parser = argparse.ArgumentParser(description="스킬 검증 공통 실행기")
    parser.add_argument("kind", choices=["check", "trigger", "behavior", "report", "bench", "compare", "leaderboard"])
    parser.add_argument("target", nargs="*", help="report일 때 결과 폴더, compare일 때 변형 결과 폴더 두 개")
    parser.add_argument("--skills", default="working", help="bench일 때 쉼표로 구분한 스킬 버전: working, none, Git 커밋·브랜치, 플러그인 폴더")
    parser.add_argument("--models", default="", help="bench일 때 쉼표로 구분한 모델(비우면 기본 모델)")
    parser.add_argument("--trigger-repeat", type=int, default=1, help="bench일 때 트리거 케이스 반복 횟수")
    parser.add_argument("--level", choices=["quick", "daily", "release"], default="quick", help="check일 때 반복 단계")
    parser.add_argument("--dry-run", action="store_true", help="check일 때 계획만 출력하고 모델을 부르지 않음")
    parser.add_argument("--jobs", type=int, default=4, help="동시에 돌릴 실행 수")
    parser.add_argument("--repeat", type=int, help="반복 횟수(trigger·behavior 기본 1, bench 동작 기본 5)")
    parser.add_argument("--only", help="쉼표로 구분한 케이스 ID")
    parser.add_argument("--model", help="Claude Code 모델(비우면 기본 모델)")
    parser.add_argument("--regrade", action="store_true", help="report일 때 저장한 기록을 지금 케이스로 다시 채점")
    parser.add_argument("--resume", help="이 결과 폴더에서 기록이 없거나 실행기 오류로 끝난 반복만 이어서 돌림")
    args = parser.parse_args()
    only = set(args.only.split(",")) if args.only else None
    if args.kind == "check":
        import pipeline  # pipeline이 이 모듈을 씁니다.
        sys.exit(pipeline.check(args.level, only, args.model, args.jobs, args.dry_run))
    if args.kind in ("bench", "compare", "leaderboard"):
        import bench  # bench가 이 모듈을 씁니다.
        if args.kind == "bench":
            sys.exit(bench.bench(args.skills, args.models, args.repeat or bench.DEFAULT_REPEAT, args.trigger_repeat, only, args.jobs, args.dry_run))
        if args.kind == "compare":
            sys.exit(bench.compare_dirs(*args.target))
        sys.exit(bench.leaderboard())
    if args.kind == "report":
        sys.exit(report(args.target[0], args.regrade))
    execute(args.kind, args.repeat or 1, only, args.model, args.resume, args.jobs)


if __name__ == "__main__":
    main()
