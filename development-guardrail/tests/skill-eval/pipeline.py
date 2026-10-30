"""스킬 검증 파이프라인입니다. `python run.py check` 한 명령으로 아래를 차례로 합니다.

1. 대상 고르기: 케이스마다 입력 지문(`run.fingerprint`)을 만들고, 지문이 같은 지난 실행 기록을 찾습니다.
   필요한 반복 수만큼 기록이 있으면 새로 돌리지 않고 지금의 채점기로 다시 채점해서 씁니다. 모자란 반복만 새로 돌립니다.
   그래서 채점기나 검사(`expect`)만 고쳤으면 모델을 부르지 않고, 기획 스킬만 고쳤으면 트리거 케이스와 기획 동작 케이스만 새로 돌립니다.
   `--dry-run`이면 여기까지만 출력합니다.
2. 사전 점검: 실행기 단위 테스트(모델을 부르지 않음)를 돌립니다. 실패하면 모델을 부르기 전에 멈춥니다.
3. 병렬 실행: 새로 돌릴 실행을 `--jobs`개씩 동시에 돌립니다.
4. 판정: 설계 7절의 합격 기준을 적용합니다. 불합격이면 종료 코드 1입니다.
5. 직전 비교: 직전 `check` 결과와 케이스별 통과율을 비교해 나빠진 케이스를 먼저 보여 줍니다.

결과는 `results/<시각>-check/`에 남습니다. 다시 채점해서 쓴 기록도 이 폴더로 복사해(`transcript.json`만, 원래 위치는 `meta.reusedFrom`)
보고서를 한 폴더에서 만듭니다. 중간에 끊겨도 끝난 실행은 지문으로 다시 쓰므로, 같은 명령을 다시 돌리면 이어서 합니다.
"""

import json
import subprocess
import sys
import time
from pathlib import Path

import claude_code
import grader
import run

HERE = run.HERE
RESULTS = HERE / "results"
# 단계별 반복 횟수입니다(설계 8절). regression은 필수 실패의 대표 케이스(`"regression": true`)이고, 동작 반복과 둘 중 큰 쪽을 씁니다.
LEVELS = {
    "quick": {"trigger": 1, "behavior": 1, "regression": 1},
    "daily": {"trigger": 3, "behavior": 3, "regression": 10},
    "release": {"trigger": 3, "behavior": 3, "regression": 30},
}
# 합격 기준입니다(설계 7절). 트리거 기준은 test 세트(`"split": "test"`)에 적용합니다(`trigger_for_judging`).
THRESHOLDS = {"recall": 0.9, "precision": 0.9, "falseTriggerRate": 0.1, "pass1": 0.8}
# 지난 기록이 없을 때 쓰는 실행 한 번의 어림 시간(초)입니다.
DEFAULT_SECONDS = {"trigger": 60, "behavior": 150}


def repeats(case, kind, level):
    counts = LEVELS[level]
    return max(counts[kind], counts["regression"]) if case.get("regression") else counts[kind]


def cached_runs(results=RESULTS):
    """지문별 지난 실행 기록 폴더(최근 것부터)와 종류별 실행 시간입니다.

    끝까지 간 실행만 씁니다. 실행기 오류·로그인 실패·시간 초과로 끝난 것과 다른 결과에서 복사해 온 것은 빼고, 다음에 다시 돌립니다.
    벤치마크 결과(`<시각>-bench/<변형>/runs/`)도 함께 봅니다. 지문에 플러그인 내용과 모델이 들어가므로 변형끼리 섞이지 않습니다.
    """
    found, seconds = {}, {"trigger": [], "behavior": []}
    paths = [*results.glob("*/runs/*/transcript.json"), *results.glob("*-bench/*/runs/*/transcript.json")]
    for path in sorted(paths, key=lambda p: p.relative_to(results).parts[0], reverse=True):
        transcript = json.loads(path.read_text(encoding="utf-8"))
        meta = transcript["meta"]
        if not meta.get("fingerprint") or meta.get("reusedFrom") or meta.get("kind") not in seconds:
            continue
        if grader.run_error(transcript, meta["kind"]):
            continue
        found.setdefault(meta["fingerprint"], []).append(path.parent)
        if meta.get("seconds"):
            seconds[meta["kind"]].append(meta["seconds"])
    return found, seconds


def plan(level, cache, digest_of, only=None):
    """케이스마다 필요한 반복 수, 다시 쓸 지난 기록, 지문을 정합니다. `digest_of(case, kind)`가 지문을 돌려줍니다.

    능력 과제(`"capability": true`)는 일부러 어렵게 만든 벤치마크 과제라 합격 판정에 넣지 않습니다. `--only`로 고르면 돌립니다.
    """
    items = []
    for kind in ("trigger", "behavior"):
        for case in run.load_cases(kind, only):
            if case.get("capability") and not only:
                continue
            digest = digest_of(case, kind)
            need = repeats(case, kind, level)
            items.append({"case": case, "kind": kind, "fingerprint": digest, "need": need, "reuse": cache.get(digest, [])[:need]})
    return items


def check(level="quick", only=None, model=None, jobs=4, dry_run=False):
    """파이프라인을 돌리고 종료 코드(합격 0, 불합격·점검 실패 1)를 돌려줍니다."""
    known = {c["id"] for kind in ("trigger", "behavior") for c in run.load_cases(kind)}
    if only and only - known:
        print(f"없는 케이스: {', '.join(sorted(only - known))}")
        return 1
    cli = run.cli_version()
    cache, seconds = cached_runs()
    items = plan(level, cache, lambda case, kind: run.fingerprint(case, kind, model, cli), only)
    fresh = [(item, n) for item in items for n in range(len(item["reuse"]) + 1, item["need"] + 1)]
    reused = sum(len(item["reuse"]) for item in items)
    estimate = sum(average(seconds[item["kind"]], DEFAULT_SECONDS[item["kind"]]) for item, _ in fresh) / max(1, jobs)
    print(f"check {level}: 케이스 {len(items)}개, 실행 {reused + len(fresh)}회 중 지난 기록 재사용 {reused}회,"
          f" 새로 실행 {len(fresh)}회(동시 {jobs}개, 어림 {estimate / 60:.0f}분, {cli})")
    for item in items:
        new = item["need"] - len(item["reuse"])
        if new:
            print(f"  {item['case']['id']}: 새로 {new}회" + (f", 재사용 {len(item['reuse'])}회" if item["reuse"] else ""))
    if dry_run:
        return 0
    print("사전 점검: 실행기 단위 테스트", flush=True)
    passed, output = preflight()
    if not passed:
        print(output)
        print("단위 테스트가 실패해 모델을 부르지 않고 멈춥니다.")
        return 1
    result_dir = RESULTS / f"{time.strftime('%Y%m%d-%H%M%S')}-check"
    (result_dir / "runs").mkdir(parents=True, exist_ok=True)
    for item in items:
        for n, source in enumerate(item["reuse"], 1):
            transcript = json.loads((source / "transcript.json").read_text(encoding="utf-8"))
            transcript["meta"]["reusedFrom"] = source.relative_to(RESULTS).as_posix()
            out_dir = result_dir / "runs" / f"{item['case']['id']}-{n}"
            out_dir.mkdir(parents=True, exist_ok=True)
            run.write_json(out_dir / "transcript.json", transcript)
    run.write_json(result_dir / "plan.json", {
        "level": level, "only": sorted(only) if only else None, "model": model, "cli": cli, "jobs": jobs,
        "cases": {item["case"]["id"]: {"kind": item["kind"], "fingerprint": item["fingerprint"], "need": item["need"],
                                       "reused": len(item["reuse"])} for item in items},
    })
    run.run_all([(item["case"], item["kind"], n, item["fingerprint"]) for item, n in fresh], result_dir, model, jobs)
    return report(result_dir)


def preflight():
    """실행기 단위 테스트를 돌립니다. 모델을 부르지 않습니다."""
    result = subprocess.run([sys.executable, "-m", "unittest", "discover", "-s", str(HERE), "-q"],
                            capture_output=True, text=True, encoding="utf-8", errors="replace")
    return result.returncode == 0, result.stderr[-4000:]


def report(result_dir):
    """check 결과 폴더를 지금의 케이스·채점기로 채점하고, 판정·직전 비교와 함께 summary.json·summary.md를 만듭니다.

    합격이면 0, 아니면 1을 돌려줍니다. 지운 케이스의 기록은 건너뜁니다.
    """
    result_dir = Path(result_dir)
    planned = json.loads((result_dir / "plan.json").read_text(encoding="utf-8")) if (result_dir / "plan.json").exists() else {}
    cases = {kind: {c["id"]: c for c in run.load_cases(kind)} for kind in ("trigger", "behavior")}
    runs = {"trigger": [], "behavior": []}
    for run_dir in sorted((result_dir / "runs").iterdir()):
        transcript = json.loads((run_dir / "transcript.json").read_text(encoding="utf-8"))
        kind = transcript["meta"].get("kind")
        case = cases.get(kind, {}).get(transcript["case"])
        if case is None:
            continue
        grade = run.grade_run(case, kind, transcript)
        run.write_json(run_dir / "grade.json", grade)
        runs[kind].append((run_dir.name, transcript, {**grade, "case": transcript["case"]}))
    summaries, selected = {}, {}
    for kind, kind_runs in runs.items():
        if kind_runs:
            ids = {t["case"] for _, t, _ in kind_runs}
            selected[kind] = [c for c in cases[kind].values() if c["id"] in ids]
            grades = [g for _, _, g in kind_runs]
            aggregate = grader.aggregate_trigger if kind == "trigger" else grader.aggregate_behavior
            summaries[kind] = aggregate(selected[kind], grades)
    every = runs["trigger"] + runs["behavior"]
    fresh = [t for _, t, _ in every if not t["meta"].get("reusedFrom")]
    first = (fresh or [t for _, t, _ in every] or [{"meta": {}}])[0]["meta"]
    environment = {k: first.get(k) for k in ("adapter", "version", "model", "isolation", "apiKeySource")}
    environment["plugin"] = claude_code.plugin_version()
    judged, judged_on = trigger_for_judging(selected.get("trigger", []), [g for _, _, g in runs["trigger"]])
    if judged_on["set"] == "test":
        summaries["triggerTest"] = judged
    rules = judge(judged, summaries.get("behavior"), summaries.get("trigger"))
    rates = pass_rates(every)
    previous = previous_check(result_dir)
    before = json.loads((previous / "summary.json").read_text(encoding="utf-8")).get("rates", {}) if previous else {}
    summary = {
        "level": planned.get("level"), "only": planned.get("only"), "passed": all(r["passed"] for r in rules), "rules": rules,
        "previous": previous.name if previous else None, "changes": compare(before, rates), "rates": rates,
        "runs": len(every), "fresh": len(fresh), "apiCostUsd": round(sum(t["meta"].get("costUsd", 0) for t in fresh), 3),
        "environment": environment, "triggerJudgedOn": judged_on if runs["trigger"] else None, **summaries,
    }
    run.write_json(result_dir / "summary.json", summary)
    (result_dir / "summary.md").write_text(markdown(summary, runs, selected), encoding="utf-8")
    print((result_dir / "summary.md").read_text(encoding="utf-8"))
    return 0 if summary["passed"] else 1


def trigger_for_judging(cases, grades):
    """트리거 합격 기준을 적용할 집계와 그 범위입니다.

    돌린 트리거 케이스에 test 세트가 있으면 test 세트만 집계합니다. train 세트는 스킬 설명을 고칠 때 본 것이라 판정에 넣지 않습니다.
    `--only`로 train 케이스만 골랐으면 test 세트가 없으므로 고른 케이스 전체로 판정하고, 보고서에 그렇게 적습니다.
    """
    test = [c for c in cases if c.get("split") == "test"]
    if not test:
        return (grader.aggregate_trigger(cases, grades) if cases else None), {"set": "all", "cases": len(cases), "train": 0}
    ids = {c["id"] for c in test}
    summary = grader.aggregate_trigger(test, [g for g in grades if g["case"] in ids])
    return summary, {"set": "test", "cases": len(test), "train": len(cases) - len(test)}


def judge(trigger, behavior, all_trigger=None):
    """설계 7절의 합격 기준을 적용합니다. 값이 없는 기준(그 스킬이 나서야 하는 케이스를 돌리지 않음)은 판정하지 않습니다.

    `trigger`는 기준을 적용할 집계(test 세트)이고, `all_trigger`는 돌린 트리거 케이스 전체의 집계입니다.
    판정하지 못한 케이스(모든 반복이 실행 오류)는 train 세트까지 전체에서 찾습니다.
    """
    rules = []

    def rule(name, value, threshold, passed):
        rules.append({"name": name, "value": value, "threshold": threshold, "passed": passed})

    undecided = []
    if trigger:
        for skill, metrics in trigger["skills"].items():
            for metric in ("recall", "precision"):
                if metrics[metric] is not None:
                    rule(f"트리거 {skill} {metric}", metrics[metric], f"≥ {THRESHOLDS[metric]}", metrics[metric] >= THRESHOLDS[metric])
        rate = trigger["falseTriggerRate"]
        if rate is not None:
            rule("나서면 안 되는 프롬프트 오발동", rate, f"≤ {THRESHOLDS['falseTriggerRate']}", rate <= THRESHOLDS["falseTriggerRate"])
        undecided += [case_id for case_id, r in (all_trigger or trigger)["perCase"].items() if r["decided"] is None]
    if behavior:
        if behavior["pass1"] is not None:
            rule("동작 pass^1", behavior["pass1"], f"≥ {THRESHOLDS['pass1']}", behavior["pass1"] >= THRESHOLDS["pass1"])
        rule("필수 실패", behavior["critical"] or "없음", "0건", not behavior["critical"])
        undecided += [case_id for case_id, r in behavior["perCase"].items() if not r["runs"]]
    if not trigger and not behavior:
        rule("돌린 케이스", "없음", "1개 이상", False)
    rule("판정하지 못한 케이스(모든 반복이 실행 오류)", undecided or "없음", "없음", not undecided)
    return rules


def pass_rates(runs):
    """케이스별 통과 수, 판정한 실행 수(실행 오류는 뺌), 새로 돌린 실행 수입니다."""
    rates = {}
    for _, transcript, grade in runs:
        r = rates.setdefault(transcript["case"], {"passed": 0, "runs": 0, "fresh": 0})
        r["fresh"] += not transcript["meta"].get("reusedFrom")
        if not grade.get("error"):
            r["runs"] += 1
            r["passed"] += bool(grade["passed"])
    return rates


def previous_check(result_dir):
    """이 결과보다 앞선 check 결과 가운데 가장 최근 것입니다."""
    earlier = [p for p in result_dir.parent.glob("*-check") if p.name < result_dir.name and (p / "summary.json").exists()]
    return max(earlier, default=None)


def compare(before, after):
    """직전 결과와 통과율이 달라진 케이스입니다. 나빠진 것이 먼저 옵니다. 한쪽에만 있거나 판정한 실행이 없는 케이스는 뺍니다."""
    changes = []
    for case_id, now in after.items():
        old = before.get(case_id)
        if not old or not old["runs"] or not now["runs"]:
            continue
        delta = round(now["passed"] / now["runs"] - old["passed"] / old["runs"], 3)
        if delta:
            changes.append({"case": case_id, "before": f"{old['passed']}/{old['runs']}", "now": f"{now['passed']}/{now['runs']}", "delta": delta})
    return sorted(changes, key=lambda c: c["delta"])


def markdown(summary, runs, cases):
    failed = [r for r in summary["rules"] if not r["passed"]]
    verdict = "합격" if not failed else f"불합격(기준 {len(summary['rules'])}개 중 {len(failed)}개 미달)"
    lines = [f"# 스킬 검증 결과: check ({summary['level']})", "", f"- 판정: **{verdict}**", *run.environment(summary["environment"]),
             f"- 실행 {summary['runs']}회: 새로 돌림 {summary['fresh']}회, 지난 기록 재사용 {summary['runs'] - summary['fresh']}회"
             f"(입력 지문이 같아 지금의 채점기로 다시 채점). 새로 돌린 실행의 API 요금 환산 ${summary['apiCostUsd']}"]
    if summary["level"] == "quick":
        lines.append("- quick은 고치는 중에 빠르게 보는 단계입니다(모두 1회). MR 전에는 daily로 판정합니다.")
    if summary["only"]:
        lines.append(f"- 고른 케이스만 돌렸고(`--only {','.join(summary['only'])}`), 판정도 이 케이스로만 했습니다.")
    judged_on = summary.get("triggerJudgedOn")
    if judged_on and judged_on["set"] == "test":
        lines.append(f"- 트리거 기준은 test 세트 {judged_on['cases']}개로 판정했습니다. train 세트 {judged_on['train']}개는 아래 표에만 보이고 판정에 넣지 않습니다.")
    elif judged_on:
        lines.append(f"- 돌린 트리거 케이스에 test 세트가 없어, 트리거 기준은 돌린 케이스 {judged_on['cases']}개 전체로 판정했습니다.")
    lines += ["", "## 합격 기준", "", "| 기준 | 값 | 기준값 | 판정 |", "| --- | --- | --- | --- |"]
    for r in summary["rules"]:
        value = ", ".join(map(str, r["value"])) if isinstance(r["value"], list) else r["value"]
        lines.append(f"| {r['name']} | {value} | {r['threshold']} | {'통과' if r['passed'] else '**미달**'} |")
    lines += ["", "## 직전 결과와 비교", ""]
    if not summary["previous"]:
        lines.append("비교할 직전 check 결과가 없습니다.")
    elif not summary["changes"]:
        lines.append(f"직전 결과(`{summary['previous']}`)와 통과율이 달라진 케이스가 없습니다.")
    else:
        lines += [f"직전 결과는 `{summary['previous']}`입니다. 반복이 적으면 우연히 달라질 수 있으니, 나빠진 케이스는 아래 실패한 대화를 읽고 판단합니다.", "",
                  "| 케이스 | 직전 | 지금 | 변화 |", "| --- | --- | --- | --- |"]
        for c in summary["changes"]:
            lines.append(f"| {c['case']} | {c['before']} | {c['now']} | {'나빠짐' if c['delta'] < 0 else '좋아짐'} |")
    for kind, title in (("trigger", "트리거"), ("behavior", "동작")):
        if kind in summary:
            lines += ["", f"## {title}", "", *run.section(kind, summary[kind], runs[kind], cases[kind], depth=3)]
    return "\n".join(lines) + "\n"


def average(values, default):
    return sum(values) / len(values) if values else default
