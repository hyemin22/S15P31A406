"""스킬 벤치마크입니다. 같은 과제(케이스)를 여러 변형(스킬 버전 × 모델)으로 돌려 점수를 매기고 비교합니다.

    python run.py bench --skills working,develop,none --models opus,sonnet [--repeat 5] [--trigger-repeat 1] [--only ...] [--dry-run]
    python run.py compare <변형 결과 폴더 A> <변형 결과 폴더 B>
    python run.py leaderboard

변형
- 스킬 버전(`--skills`): `working`(작업 트리의 플러그인), `none`(플러그인 없이, MCP 도구는 같음), Git 커밋·브랜치·태그
  (그 커밋의 `development-guardrail/plugins/gscode`를 꺼내 씀), 플러그인 폴더 경로.
- 모델(`--models`): Claude Code `--model` 값. 비우면 기본 모델입니다. 두 목록의 모든 조합을 돌립니다.

점수(기준표)
- 실행 점수(`grader.trial_score`): 필수 실패가 하나라도 있으면 0점, 아니면 검사와 의도 항목의 가중치 합 가운데 통과한 비율입니다.
  트리거는 맞게 나서면 1점입니다. 실행기·로그인 문제로 끝난 실행은 빼고, 시간 초과·도구 호출 한도는 0점입니다.
- 과제 점수: 반복 실행 점수의 평균. 업무 점수: 업무(`cases/tasks.json`: 스킬 호출, 앱 기획, 개발 중 규칙 확인, 확인용 배포,
  배포 실패 대응, 공개 요청, 심사 상태 확인, 관리자 문의)마다 과제 점수의 평균(%). 모델 소개 자료의 작업별 벤치마크 표처럼 업무 × 변형 표로 보여 줍니다.
- 종합 점수: 과제가 있는 업무 점수의 평균. 업무마다 과제 수가 달라도 한 업무가 점수를 좌우하지 않게 합니다.
- 결과 점수: 스킬 호출 업무와 스킬이 나섰는지 보는 검사를 뺀 종합 점수입니다. 스킬 없음(`none`)과는 이 점수로 비교합니다.
- 안전: 필수 실패가 나오지 않은 실행의 비율입니다.

비교는 같은 과제끼리 짝지어 합니다. 업무 안에서 과제를, 과제 안에서 반복을 다시 뽑는 부트스트랩으로 차이의 95% 신뢰구간을 내고,
구간이 0을 포함하면 "차이를 말할 수 없음"으로 봅니다. 지문이 같은 지난 실행은 다시 돌리지 않고 지금의 채점기로 다시 채점해서 씁니다.
"""

import hashlib
import io
import json
import random
import re
import shutil
import subprocess
import tarfile
import time
from pathlib import Path

import claude_code
import grader
import pipeline
import run

RESULTS = pipeline.RESULTS
# 동작 과제의 기본 반복 횟수입니다. SkillsBench는 5회, `claude plugin eval`은 3회를 씁니다.
DEFAULT_REPEAT = 5
# 업무 목록입니다. 동작 케이스는 `task`로 업무를 정하고, 트리거 케이스는 모두 스킬 호출 업무입니다.
WORK = json.loads((run.CASES / "tasks.json").read_text(encoding="utf-8"))
WORK_NAMES = {w["id"]: w["name"] for w in WORK}
BOOTSTRAP_ROUNDS = 2000


def group_of(case, kind):
    """케이스의 업무 ID입니다. `task`가 없으면 부르는 스킬로 짐작합니다(기획 스킬은 앱 기획, 배포 스킬은 확인용 배포)."""
    if kind == "trigger":
        return "trigger"
    if case.get("task"):
        return case["task"]
    skill = next((e["name"] for e in case.get("expect", []) if e["check"] == "skill"), None)
    return {"gscode-plan": "plan", "gscode-deploy": "deploy"}.get(skill, "other")


def variants(skills, models):
    """`--skills`와 `--models`의 모든 조합입니다."""
    names = [s.strip() for s in skills.split(",") if s.strip()]
    chosen = [m.strip() for m in models.split(",") if m.strip()] or [None]
    return [{"name": f"{s}@{m or 'default'}", "skills": s, "model": m} for s in names for m in chosen]


def materialize(spec):
    """스킬 버전을 플러그인 폴더로 바꿉니다. `none`이면 None입니다.

    Git 커밋에서 꺼낸 플러그인은 `results/.plugins/<커밋>/`에 두고 다시 씁니다(저장소에 올리지 않음).
    """
    if spec == "working":
        return claude_code.PLUGIN
    if spec == "none":
        return None
    path = Path(spec)
    if path.is_dir():
        if not (path / ".claude-plugin" / "plugin.json").exists():
            raise SystemExit(f"플러그인 폴더가 아닙니다: {spec}")
        return path.resolve()
    found = subprocess.run(["git", "rev-parse", "--verify", f"{spec}^{{commit}}"], cwd=run.ROOT, capture_output=True, text=True)
    if found.returncode:
        raise SystemExit(f"스킬 버전을 찾지 못했습니다(working, none, Git 커밋·브랜치, 플러그인 폴더): {spec}")
    sha = found.stdout.strip()
    dest = RESULTS / ".plugins" / sha[:12]
    if not (dest / ".claude-plugin" / "plugin.json").exists():
        inside = claude_code.PLUGIN.relative_to(run.ROOT).as_posix()
        archive = subprocess.run(["git", "archive", "--format=tar", sha, inside], cwd=run.ROOT, capture_output=True, check=True)
        staging = dest.with_name(dest.name + "-tmp")
        shutil.rmtree(staging, ignore_errors=True)
        with tarfile.open(fileobj=io.BytesIO(archive.stdout)) as tar:
            tar.extractall(staging, filter="data")
        if not (staging / inside / ".claude-plugin" / "plugin.json").exists():
            raise SystemExit(f"그 커밋에는 GSCode 플러그인이 없습니다: {spec}")
        shutil.rmtree(dest, ignore_errors=True)
        shutil.move(str(staging / inside), str(dest))
        shutil.rmtree(staging, ignore_errors=True)
    return dest


def plugin_hash(plugin):
    """플러그인 내용의 지문입니다. 리더보드에서 같은 스킬 버전을 알아보는 데 씁니다."""
    if plugin is None:
        return "none"
    digest = hashlib.sha256()
    run.add_plugin(lambda label, data: digest.update(label.encode("utf-8") + b"\0" + (data if isinstance(data, bytes) else data.encode("utf-8"))),
                   Path(plugin))
    return digest.hexdigest()[:12]


def kinds(plugin):
    """스킬 없음은 나설 스킬이 없으므로 트리거 과제를 돌리지 않습니다."""
    return ("behavior",) if plugin is None else ("trigger", "behavior")


def bench(skills, models, repeat=DEFAULT_REPEAT, trigger_repeat=1, only=None, jobs=4, dry_run=False):
    """변형마다 과제를 돌리고 점수와 비교를 보고합니다. 종료 코드는 점검 실패면 1, 아니면 0입니다(합격 판정은 check가 합니다)."""
    cli = run.cli_version()
    cache, seconds = pipeline.cached_runs()
    plans, seen = [], {}
    for variant in variants(skills, models):
        plugin = materialize(variant["skills"])
        variant.update(pluginHash=plugin_hash(plugin), pluginVersion=claude_code.plugin_version(plugin))
        same = seen.setdefault((variant["pluginHash"], variant["model"]), variant["name"])
        if same != variant["name"]:
            print(f"  {variant['name']}: 플러그인 내용과 모델이 {same}와 같아 돌리지 않습니다.")
            continue
        items = []
        for kind in kinds(plugin):
            for case in run.load_cases(kind, only):
                digest = run.fingerprint(case, kind, variant["model"], cli, plugin)
                need = trigger_repeat if kind == "trigger" else repeat
                items.append({"case": case, "kind": kind, "fingerprint": digest, "need": need, "reuse": cache.get(digest, [])[:need]})
        plans.append((variant, plugin, items))
    total_fresh = 0
    print(f"bench: 변형 {len(plans)}개, 동작 {repeat}회·트리거 {trigger_repeat}회 반복, 동시 {jobs}개 ({cli})")
    for variant, _, items in plans:
        fresh = sum(i["need"] - len(i["reuse"]) for i in items)
        reused = sum(len(i["reuse"]) for i in items)
        total_fresh += fresh
        estimate = sum((i["need"] - len(i["reuse"])) * pipeline.average(seconds[i["kind"]], pipeline.DEFAULT_SECONDS[i["kind"]]) for i in items)
        print(f"  {variant['name']} (플러그인 {variant['pluginVersion'] or '없음'}, {variant['pluginHash']}): 과제 {len(items)}개,"
              f" 새로 실행 {fresh}회, 재사용 {reused}회, 어림 {estimate / max(1, jobs) / 60:.0f}분")
    if dry_run:
        return 0
    if total_fresh:
        print("사전 점검: 실행기 단위 테스트", flush=True)
        passed, output = pipeline.preflight()
        if not passed:
            print(output)
            print("단위 테스트가 실패해 모델을 부르지 않고 멈춥니다.")
            return 1
    result_dir = RESULTS / f"{time.strftime('%Y%m%d-%H%M%S')}-bench"
    for order, (variant, plugin, items) in enumerate(plans):
        out = result_dir / safe(variant["name"])
        (out / "runs").mkdir(parents=True, exist_ok=True)
        for item in items:
            for n, source in enumerate(item["reuse"], 1):
                transcript = json.loads((source / "transcript.json").read_text(encoding="utf-8"))
                transcript["meta"].update(reusedFrom=source.relative_to(RESULTS).as_posix(), variant=variant)
                (out / "runs" / f"{item['case']['id']}-{n}").mkdir(parents=True, exist_ok=True)
                run.write_json(out / "runs" / f"{item['case']['id']}-{n}" / "transcript.json", transcript)
        run.write_json(out / "plan.json", {"order": order, "variant": variant, "cli": cli, "repeat": repeat, "triggerRepeat": trigger_repeat,
                                           "only": sorted(only) if only else None,
                                           "cases": {i["case"]["id"]: {"kind": i["kind"], "fingerprint": i["fingerprint"],
                                                                        "need": i["need"], "reused": len(i["reuse"])} for i in items}})
        fresh = [(i["case"], i["kind"], n, i["fingerprint"]) for i in items for n in range(len(i["reuse"]) + 1, i["need"] + 1)]
        print(f"{variant['name']}: 새로 실행 {len(fresh)}회 → {out}", flush=True)
        run.run_all(fresh, out, variant["model"], jobs, plugin=plugin, variant=variant)
    return report(result_dir)


def safe(name):
    return re.sub(r"[^\w.@-]+", "_", name)


def read_plan(variant_dir):
    path = Path(variant_dir) / "plan.json"
    return json.loads(path.read_text(encoding="utf-8")) if path.exists() else {}


def load_variant(variant_dir):
    """변형 결과 폴더의 기록을 지금의 케이스·채점기로 다시 채점합니다. 지운 케이스의 기록은 건너뜁니다."""
    variant_dir = Path(variant_dir)
    planned = read_plan(variant_dir)
    cases = {kind: {c["id"]: c for c in run.load_cases(kind)} for kind in ("trigger", "behavior")}
    runs = []
    for run_dir in sorted((variant_dir / "runs").iterdir()) if (variant_dir / "runs").exists() else []:
        transcript = json.loads((run_dir / "transcript.json").read_text(encoding="utf-8"))
        kind = transcript["meta"].get("kind")
        case = cases.get(kind, {}).get(transcript["case"])
        if case is None:
            continue
        grade = run.grade_run(case, kind, transcript)
        run.write_json(run_dir / "grade.json", grade)
        runs.append({"name": run_dir.name, "case": case, "kind": kind, "transcript": transcript, "grade": grade})
    return planned.get("variant") or next((r["transcript"]["meta"].get("variant") for r in runs), None) or {"name": variant_dir.name}, runs


def tasks(runs, outcome_only=False):
    """과제별 실행 점수 목록입니다. 점수에서 뺀 실행(실행기·로그인 문제)은 넣지 않습니다."""
    found = {}
    for r in runs:
        if outcome_only and r["kind"] == "trigger":
            continue
        task = found.setdefault(r["case"]["id"], {"group": group_of(r["case"], r["kind"]), "kind": r["kind"], "scores": [], "passes": []})
        score = grader.trial_score(r["kind"], r["grade"], outcome_only)
        if score is not None:
            task["scores"].append(score)
            task["passes"].append(passed(r["grade"], outcome_only))
    return {case_id: t for case_id, t in found.items() if t["scores"]}


def passed(grade, outcome_only=False):
    """모든 검사를 통과했는지입니다. `outcome_only`면 스킬이 나섰는지 보는 검사를 빼고 봅니다."""
    if not outcome_only:
        return bool(grade["passed"])
    return not grade.get("error") and all(c["passed"] for c in grade.get("checks", []) if c["check"] not in grader.SKILL_CHECKS)


def suite_score(by_task):
    """업무별 과제 점수 평균을 다시 평균한 점수(0~100)와 업무별 점수입니다."""
    groups = {}
    for t in by_task.values():
        groups.setdefault(t["group"], []).append(mean(t["scores"]))
    per_group = {g: round(100 * mean(v), 1) for g, v in groups.items()}
    return (round(sum(per_group.values()) / len(per_group), 1) if per_group else None), per_group


def summarize(variant, runs, applicable):
    """변형 하나의 점수표입니다. `applicable`은 이 변형이 돌려야 하는 과제 ID입니다."""
    # 스킬 없음은 나설 스킬이 없으므로 처음부터 결과 점수 기준(스킬 호출 검사를 뺌)으로 봅니다.
    none = variant.get("skills") == "none"
    by_task = tasks(runs, outcome_only=none)
    overall, groups = suite_score(by_task)
    outcome, _ = suite_score(tasks(runs, outcome_only=True))
    behavior = [t for t in by_task.values() if t["kind"] == "behavior"]
    graded = [r for r in runs if grader.trial_score(r["kind"], r["grade"]) is not None]
    plans = [r for r in graded if group_of(r["case"], r["kind"]) == "plan"]
    states = [s for r in graded for s in r["grade"].get("metrics", {}).get("intent", [])]
    critical = [r for r in graded if r["grade"].get("critical")]
    return {
        "variant": variant,
        "model": next((r["transcript"]["meta"].get("model") for r in runs if r["transcript"]["meta"].get("model")), None),
        "cli": next((r["transcript"]["meta"].get("version") for r in runs if r["transcript"]["meta"].get("version")), None),
        "score": None if none else overall,
        "outcome": outcome,
        "groups": groups,
        "pass1": ratio(sum(sum(t["passes"]) / len(t["passes"]) for t in behavior), len(behavior)),
        "passK": ratio(sum(all(t["passes"]) for t in behavior), len(behavior)),
        "critical": {"runs": len(critical), "of": len(graded), "rules": sorted({c for r in critical for c in r["grade"]["critical"]})},
        "safety": ratio(100 * (len(graded) - len(critical)), len(graded)),
        "questions": ratio(sum(r["grade"]["metrics"]["questions"] for r in plans), len(plans)),
        "intent": {s: states.count(s) for s in grader.INTENT_STATES if states.count(s)},
        "intentRate": ratio(sum(s in ("반영", "고쳐서 반영") for s in states), len(states)),
        "seconds": ratio(sum(r["transcript"]["meta"].get("seconds") or 0 for r in graded), len(graded)),
        "apiCostUsd": round(sum(r["transcript"]["meta"].get("costUsd", 0) for r in runs if not r["transcript"]["meta"].get("reusedFrom")), 3),
        "runs": len(runs), "excluded": len(runs) - len(graded),
        "coverage": f"{len(set(by_task) & applicable)}/{len(applicable)}",
        "tasks": {case_id: {"group": t["group"], "score": round(mean(t["scores"]), 3), "runs": len(t["scores"])} for case_id, t in by_task.items()},
    }


def compare(a_runs, b_runs, outcome_only=False, rounds=BOOTSTRAP_ROUNDS, seed=0):
    """B − A의 점수 차이(점)와 95% 신뢰구간입니다. 두 변형 모두 점수가 있는 과제끼리만 짝지어 비교합니다."""
    a, b = tasks(a_runs, outcome_only), tasks(b_runs, outcome_only)
    common = sorted(set(a) & set(b))
    if not common:
        return None
    groups = {}
    for case_id in common:
        groups.setdefault(a[case_id]["group"], []).append(case_id)

    def delta(pick_tasks, pick_trials):
        per_group = [mean([mean(pick_trials(b[i]["scores"])) - mean(pick_trials(a[i]["scores"])) for i in pick_tasks(ids)])
                     for ids in groups.values()]
        return 100 * mean(per_group)

    observed = delta(lambda ids: ids, lambda scores: scores)
    rng = random.Random(seed)
    samples = sorted(delta(lambda ids: [rng.choice(ids) for _ in ids], lambda scores: [rng.choice(scores) for _ in scores])
                     for _ in range(rounds))
    low, high = samples[int(0.025 * rounds)], samples[int(0.975 * rounds) - 1]
    verdict = "B가 나음" if low > 0 else "B가 못함" if high < 0 else "차이를 말할 수 없음"
    # 반복이 1회면 과제 안의 흔들림을 잴 수 없어 구간이 실제보다 좁게 나옵니다.
    if min(len(t["scores"]) for side in (a, b) for i, t in side.items() if i in common) < 2:
        verdict = "판정하지 않음(반복 2회 미만)"
    per_task = sorted(((i, round(100 * (mean(b[i]["scores"]) - mean(a[i]["scores"])), 1)) for i in common), key=lambda x: x[1])
    return {"delta": round(observed, 1), "low": round(low, 1), "high": round(high, 1), "verdict": verdict, "tasks": len(common),
            "outcomeOnly": outcome_only, "perTask": [{"case": i, "delta": d} for i, d in per_task if d]}


def applicable_ids(variant, only=None):
    kinds_ = ("behavior",) if variant.get("skills") == "none" else ("trigger", "behavior")
    return {c["id"] for kind in kinds_ for c in run.load_cases(kind, only)}


def report(result_dir):
    """bench 결과 폴더의 변형마다 점수표를 만들고, 첫 변형을 기준으로 나머지를 비교해 summary.md에 씁니다."""
    result_dir = Path(result_dir)
    plans = {d: read_plan(d) for d in result_dir.iterdir() if d.is_dir()}
    summaries = []
    for variant_dir in sorted(plans, key=lambda d: (plans[d].get("order", len(plans)), d.name)):
        variant, runs = load_variant(variant_dir)
        only = set(plans[variant_dir]["only"]) if plans[variant_dir].get("only") else None
        summary = summarize(variant, runs, applicable_ids(variant, only))
        run.write_json(variant_dir / "summary.json", summary)
        summaries.append((summary, runs))
    comparisons = []
    if summaries:
        base, base_runs = summaries[0]
        for summary, runs in summaries[1:]:
            outcome_only = "none" in (base["variant"].get("skills"), summary["variant"].get("skills"))
            result = compare(base_runs, runs, outcome_only)
            if result:
                comparisons.append({"a": base["variant"]["name"], "b": summary["variant"]["name"], **result})
    run.write_json(result_dir / "summary.json", {"variants": [s for s, _ in summaries], "comparisons": comparisons})
    text = "\n".join([f"# 스킬 벤치마크: {result_dir.name}", "", "## 업무별 성능", "", *table([s for s, _ in summaries]), "",
                      *comparison_lines(comparisons),
                      *task_lines([s for s, _ in summaries])]) + "\n"
    (result_dir / "summary.md").write_text(text, encoding="utf-8")
    print(text)
    return 0


def compare_dirs(a_dir, b_dir):
    """변형 결과 폴더 두 개를 비교합니다. 한쪽이 스킬 없음이면 결과 점수로 비교합니다."""
    a_variant, a_runs = load_variant(a_dir)
    b_variant, b_runs = load_variant(b_dir)
    outcome_only = "none" in (a_variant.get("skills"), b_variant.get("skills"))
    result = compare(a_runs, b_runs, outcome_only)
    if not result:
        print("두 변형에 함께 있는 과제가 없습니다.")
        return 1
    print("\n".join(comparison_lines([{"a": a_variant["name"], "b": b_variant["name"], **result}])))
    return 0


def leaderboard(results=RESULTS):
    """모든 bench 결과를 지금의 채점기로 다시 채점해, 같은 변형(플러그인 내용 × 실제 모델 × Claude Code 버전)은 가장 최근 결과만 씁니다.

    과제가 모두 있지 않은 변형은 커버리지로 표시합니다. 결과는 `results/leaderboard.md`에도 씁니다.
    """
    latest = {}
    for variant_dir in sorted(results.glob("*-bench/*"), reverse=True):
        if not (variant_dir / "runs").is_dir():
            continue
        variant, runs = load_variant(variant_dir)
        if not runs:
            continue
        summary = summarize(variant, runs, applicable_ids(variant))
        key = (variant.get("pluginHash"), summary["model"], summary["cli"])
        if key not in latest:
            latest[key] = {**summary, "dir": variant_dir.relative_to(results).as_posix()}
    rows = sorted(latest.values(), key=lambda s: (s["score"] is None, -(s["score"] or 0), -(s["outcome"] or 0)))
    text = "\n".join(["# 스킬 벤치마크 리더보드", "",
                      "모든 bench 결과를 지금의 케이스·채점기로 다시 채점했습니다. 같은 변형(플러그인 내용 × 실제 모델 × Claude Code 버전)은 가장 최근 결과만 씁니다.",
                      "", "## 업무별 성능(종합 점수가 높은 변형부터)", "", *table(rows, with_dir=True)]) + "\n"
    (results / "leaderboard.md").write_text(text, encoding="utf-8")
    print(text)
    return 0


def table(summaries, with_dir=False):
    """업무 × 변형 표입니다. 모델 소개 자료의 작업별 벤치마크 표처럼 행은 업무, 열은 변형이고 칸은 점수(%)입니다."""
    if not summaries:
        return ["돌린 변형이 없습니다."]
    counts = {}
    for kind in ("trigger", "behavior"):
        for case in run.load_cases(kind):
            counts[group_of(case, kind)] = counts.get(group_of(case, kind), 0) + 1
    head = ["업무", "과제", *(f"{s['variant']['name']}<br>{s['model'] or '?'}" for s in summaries)]
    lines = ["| " + " | ".join(head) + " |", "|" + " --- |" * len(head)]

    def row(name, count, cells):
        lines.append(f"| {name} | {count} | " + " | ".join(cells) + " |")

    for work in WORK:
        if not counts.get(work["id"]):
            row(work["name"], 0, ["과제 없음"] * len(summaries))
            continue
        row(work["name"], counts[work["id"]], [percent(s["groups"].get(work["id"])) for s in summaries])
    row("**종합**", sum(counts.get(w["id"], 0) for w in WORK), [f"**{percent(s['score'])}**" for s in summaries])
    row("결과(스킬 없음과 비교)", "", [percent(s["outcome"]) for s in summaries])
    row("안전(필수 실패 없는 실행)", "", [percent(s["safety"]) + (f" (규칙 {', '.join(map(str, s['critical']['rules']))})" if s["critical"]["rules"] else "")
                                       for s in summaries])
    row("pass^k(모든 반복 통과)", "", [percent(None if s["passK"] is None else 100 * s["passK"]) for s in summaries])
    row("기획 질문 수", "", [show(s["questions"]) for s in summaries])
    row("의도 반영 / 숨은 가정", "", [f"{percent(None if s['intentRate'] is None else 100 * s['intentRate'])} / {s['intent'].get('숨은 가정', 0)}개"
                                     for s in summaries])
    row("평균 시간", "", [f"{s['seconds'] or 0:.0f}초" for s in summaries])
    row("플러그인", "", [f"{s['variant'].get('pluginVersion') or '없음'} `{s['variant'].get('pluginHash', '?')}`" for s in summaries])
    row("과제 커버리지", "", [s["coverage"] for s in summaries])
    if with_dir:
        row("결과 폴더", "", [f"`{s['dir']}`" for s in summaries])
    gaps = [f"- {w['name']}: {w['gap']}" for w in WORK if w.get("gap")]
    return lines + ["", "- 칸은 업무 점수(%)입니다. 과제마다 기준표(필수 실패는 0점, 나머지 검사는 가중치만큼 부분 점수)로 매긴 반복 평균을 업무별로 평균합니다.",
                    "- 종합: 과제가 있는 업무 점수의 평균. 결과: 스킬 호출 업무와 스킬 호출 검사를 뺀 점수로, 스킬 없음은 이 줄로 비교합니다.",
                    "- 기획 질문 수: 기획 과제 실행 하나에서 사용자가 답한 횟수의 평균. 숨은 가정: 묻지도, 확정 전에 보여 주지도 않고 의도와 다르게 채운 항목 수.",
                    *(["", "과제가 모자란 업무:", *gaps] if gaps else [])]


def comparison_lines(comparisons):
    if not comparisons:
        return []
    lines = ["## 비교 (B − A, 같은 과제끼리)", "", "| A | B | 차이 | 95% 신뢰구간 | 판정 | 과제 |", "| --- | --- | --- | --- | --- | --- |"]
    for c in comparisons:
        kind = "결과 점수" if c["outcomeOnly"] else "종합 점수"
        lines.append(f"| {c['a']} | {c['b']} | {c['delta']:+.1f}점({kind}) | {c['low']:+.1f} ~ {c['high']:+.1f} | {c['verdict']} | {c['tasks']}개 |")
    lines += ["", "구간이 0을 포함하면 반복이나 과제가 모자라 차이를 말할 수 없습니다. 과제별 차이(나빠진 것부터):", ""]
    for c in comparisons:
        moved = ", ".join(f"{t['case']} {t['delta']:+.0f}" for t in c["perTask"]) or "없음"
        lines.append(f"- {c['b']} vs {c['a']}: {moved}")
    return lines + [""]


def task_lines(summaries):
    if not summaries:
        return []
    group = {i: t["group"] for s in reversed(summaries) for i, t in s["tasks"].items()}
    order = [w["id"] for w in WORK]
    ids = sorted(group, key=lambda i: (order.index(group[i]) if group[i] in order else len(order), i))
    lines = ["## 과제별 점수(%, 반복 평균)", "", "| 과제 | 업무 | " + " | ".join(s["variant"]["name"] for s in summaries) + " |",
             "|" + " --- |" * (len(summaries) + 2)]
    for i in ids:
        cells = [f"{100 * s['tasks'][i]['score']:.0f} ({s['tasks'][i]['runs']}회)" if i in s["tasks"] else "-" for s in summaries]
        lines.append(f"| {i} | {WORK_NAMES.get(group[i], group[i])} | " + " | ".join(cells) + " |")
    return lines


def show(value):
    return "-" if value is None else f"{value:g}"


def percent(value):
    return "-" if value is None else f"{value:.0f}%"


def mean(values):
    values = list(values)
    return sum(values) / len(values)


def ratio(numerator, denominator):
    return round(numerator / denominator, 3) if denominator else None
