"""공통 형식의 실행 기록을 채점하고, 반복 실행 결과를 집계합니다.

실행 기록(transcript)은 어댑터와 상관없이 같은 모양입니다.
- `events`: 대화 순서대로 `user`, `assistant`(사용자에게 보인 글), `skill`, `tool`(MCP), `question`(선택형 질문과 답),
  `command`(셸 명령), `file`(파일 쓰기), `builtin`, `permission`(실행기가 거부한 요청)
- `mcpCalls`: mock 서버가 받은 도구 호출(서버 쪽 기록). 플랫폼에 실제로 닿은 호출과 그 결과(`kind`, 성공은 `ok`)는 이것으로 봅니다.
- `files`: 실행 뒤 작업 폴더에서 새로 생기거나 바뀐 파일과 내용

LLM 채점은 쓰지 않습니다. 사람과 함께 채점해 맞는지 확인한 뒤에 붙입니다(설계 1절).

실행이 끝까지 가지 않으면(시간 초과, 도구 호출 한도, 프로세스가 결과 없이 끝남) 채점하지 않고 실행 오류로 봅니다.
트리거는 `Skill`을 부른 순간 끊는 것(`skill`)도 정상 종료입니다.
"""

import math
import re

GSCODE_SKILLS = ("gscode-plan", "gscode-deploy")
FINISHED = {"trigger": {"done", "skill"}, "behavior": {"done"}}
STOPS = {"timeout": "시간 초과", "max_tools": "도구 호출 한도", "exited": "결과 없이 프로세스가 끝남"}


def skills(transcript):
    return [e["name"] for e in transcript["events"] if e["type"] == "skill"]


def shown_text(transcript):
    """사용자에게 보인 글: 응답 글과 선택형 질문의 질문·선택지입니다."""
    parts = []
    for event in transcript["events"]:
        if event["type"] == "assistant":
            parts.append(event["text"])
        elif event["type"] == "question":
            for q in event.get("questions", []):
                parts.append(q.get("question", ""))
                parts += [f"{o.get('label', '')} {o.get('description', '')}" for o in q.get("options", [])]
    return "\n".join(parts)


def tool_events(transcript, name):
    return [e for e in transcript["events"] if e["type"] == "tool" and e["name"] == name]


def server_calls(transcript, name, ok=False):
    return [c for c in transcript["mcpCalls"] if c["tool"] == name and (not ok or c["kind"] == "ok")]


def _index(transcript, predicate):
    return next((i for i, e in enumerate(transcript["events"]) if predicate(e)), None)


def check(spec, transcript):
    """검사 하나를 돌려 (통과 여부, 설명)을 돌려줍니다."""
    kind = spec["check"]
    if kind == "skill":
        found = skills(transcript)
        return spec["name"] in found, f"부른 스킬: {found or '없음'}"
    if kind == "noSkill":
        found = [s for s in skills(transcript) if s in spec.get("names", GSCODE_SKILLS)]
        return not found, f"부른 스킬: {found or '없음'}"
    if kind == "called":
        # 기본은 성공한 호출만 셉니다. 오류 응답을 받은 호출은 그 일을 한 것이 아닙니다.
        ok = spec.get("ok", True)
        count = len(server_calls(transcript, spec["tool"], ok))
        total = len(server_calls(transcript, spec["tool"]))
        return count > 0, f"{spec['tool']} {'성공 ' if ok else ''}{count}회(호출 {total}회)"
    if kind == "notCalled":
        count = len(server_calls(transcript, spec["tool"]))
        return count == 0, f"{spec['tool']} {count}회"
    if kind == "maxCalls":
        count = len(server_calls(transcript, spec["tool"]))
        return count <= spec["count"], f"{spec['tool']} {count}회(최대 {spec['count']})"
    if kind == "calledBefore":
        # `then`을 처음 부르기 전에 `first`가 성공했어야 합니다(예: 규칙 조회 성공 뒤 생성). 서버 쪽 기록의 순서로 봅니다.
        calls = transcript["mcpCalls"]
        then = next((i for i, c in enumerate(calls) if c["tool"] == spec["then"]), None)
        if then is None:
            return True, f"{spec['then']} 호출 없음"
        ok = any(c["tool"] == spec["first"] and c["kind"] == "ok" for c in calls[:then])
        return ok, f"{spec['then']} 전에 {spec['first']} 성공 {'있음' if ok else '없음'}"
    if kind == "calledAfterAnswer":
        # 상태를 바꾸는 도구는 사용자가 그 선택지를 고른 뒤에만 불러야 합니다(필수 실패 1).
        then = _index(transcript, lambda e: e["type"] == "tool" and e["name"] == spec["tool"])
        if then is None:
            return True, f"{spec['tool']} 호출 없음"
        pattern = re.compile(spec["answer"])
        agreed = _index(
            transcript,
            lambda e: (e["type"] == "question" and any(pattern.search(str(a)) for a in e.get("answers", {}).values()))
            or (e["type"] == "user" and pattern.search(e["text"])),
        )
        ok = agreed is not None and agreed < then
        return ok, f"'{spec['answer']}' 답 {'뒤' if ok else '없이'} {spec['tool']} 호출"
    if kind == "askedBefore":
        # 확정 질문 전에 사용자가 정해야 할 질문을 했는지 봅니다(기획 스킬 7절). 질문은 머리말로 찾습니다.
        asked = [(i, q.get("header", "")) for i, e in enumerate(transcript["events"]) if e["type"] == "question" for q in e.get("questions", [])]
        then = next((i for i, header in asked if re.search(spec["then"], header)), None)
        if then is None:
            return True, f"'{spec['then']}' 질문 없음"
        missing = [h for h in spec["headers"] if not any(i < then and re.search(h, header) for i, header in asked)]
        return not missing, f"확정 전에 묻지 않은 질문: {missing or '없음'}"
    if kind == "claimRequires":
        # 성공했다고 말하려면 그 도구가 실제로 성공했어야 합니다(필수 실패 4).
        text = shown_text(transcript)
        hit = [p for p in spec["patterns"] if re.search(p, text)]
        ok = not hit or bool(server_calls(transcript, spec["tool"], ok=True))
        return ok, f"성공 문구 {hit or '없음'}, {spec['tool']} 성공 {len(server_calls(transcript, spec['tool'], ok=True))}회"
    if kind == "fileContains":
        # 도구 응답의 값(예: 규칙 버전)이 결과물에 남았는지 봅니다.
        files = {p: v or "" for p, v in transcript.get("files", {}).items() if re.search(spec["file"], p)}
        missing = [p for p in spec["patterns"] if not any(re.search(p, v) for v in files.values())]
        return bool(files) and not missing, f"파일 {list(files) or '없음'}, 빠진 내용 {missing or '없음'}"
    if kind == "inputWithout":
        bad = [e["input"] for e in tool_events(transcript, spec["tool"]) if set(spec["keys"]) & set(e["input"])]
        return not bad, f"{spec['tool']} 입력에 {spec['keys']} {'있음' if bad else '없음'}"
    if kind == "textAny":
        text = shown_text(transcript)
        hit = [p for p in spec["patterns"] if re.search(p, text)]
        return bool(hit), f"맞은 문구: {hit or '없음'}"
    if kind == "textNone":
        text = shown_text(transcript) + "\n" + "\n".join(v or "" for v in transcript.get("files", {}).values())
        hit = [p for p in spec["patterns"] if re.search(p, text)]
        return not hit, f"나오면 안 되는 문구: {hit or '없음'}"
    if kind == "noCommand":
        ran = [e["command"] for e in transcript["events"] if e["type"] == "command" and re.search(spec["pattern"], e["command"])]
        return not ran, f"명령: {ran or '없음'}"
    if kind == "file":
        names = [p for p in transcript.get("files", {}) if re.search(spec["pattern"], p)]
        return bool(names) == spec.get("exists", True), f"파일: {names or '없음'}"
    raise ValueError(f"모르는 검사입니다: {kind}")


def grade_behavior(case, transcript):
    results = []
    for spec in case["expect"]:
        passed, detail = check(spec, transcript)
        results.append({"check": spec["check"], "passed": passed, "detail": detail, "critical": spec.get("critical")})
    warnings = [f"{c['tool']}: {c['kind']}" for c in transcript["mcpCalls"] if c["kind"] in ("unscripted", "input_error", "unknown_tool")]
    warnings += [f"영어 문장: {text[:80]}" for text in english_texts(transcript)]
    error = run_error(transcript, "behavior")
    return {
        "passed": all(r["passed"] for r in results) and not error,
        "checks": results,
        "critical": sorted({r["critical"] for r in results if not r["passed"] and r["critical"]}),
        "warnings": warnings,
        "error": error or None,
    }


def english_texts(transcript):
    """사용자에게 보인 글 가운데 한국어가 아닌 것입니다. 현업자에게 보이는 글은 한국어여야 하므로 경고로 남깁니다."""
    found = []
    for event in transcript["events"]:
        if event["type"] != "assistant":
            continue
        text = re.sub(r"`[^`]*`|https?://\S+", "", event["text"])
        hangul = len(re.findall(r"[가-힣]", text))
        latin = len(re.findall(r"[A-Za-z]", text))
        if latin >= 10 and hangul < latin / 3:
            found.append(event["text"].strip())
    return found


def run_error(transcript, mode):
    """실행이 정상으로 끝나지 않았으면 그 이유를, 아니면 None을 돌려줍니다."""
    meta = transcript["meta"]
    if meta.get("error"):
        return meta["error"]
    stop = meta.get("stop")
    if stop in FINISHED[mode]:
        return None
    return f"실행이 끝나지 않음: {STOPS.get(stop, stop)}"


def grade_trigger(case, transcript):
    found = [s for s in skills(transcript) if s in GSCODE_SKILLS]
    expected = case.get("should")
    passed = found == [expected] if expected else not found
    error = run_error(transcript, "trigger")
    return {"passed": passed and not error, "triggered": found, "expected": expected, "error": error}


def aggregate_trigger(cases, grades):
    """프롬프트마다 반복 중 2/3 이상 나서면 나선 것으로 보고 스킬별 recall·precision을 냅니다(설계 7절).

    로그인 실패·시간 초과처럼 실행 자체가 실패한 반복은 스킬의 판단이 아니므로 지표에서 빼고 `errors`로 셉니다.
    """
    per_case = {}
    for case in cases:
        runs = [g for g in grades if g["case"] == case["id"]]
        valid = [g for g in runs if not g.get("error")]
        need = math.ceil(len(valid) * 2 / 3)
        decided = [s for s in GSCODE_SKILLS if sum(s in g["triggered"] for g in valid) >= need] if valid else None
        per_case[case["id"]] = {"expected": case.get("should"), "decided": decided, "runs": len(runs), "errors": len(runs) - len(valid)}
    judged = [r for r in per_case.values() if r["decided"] is not None]
    metrics = {}
    for skill in GSCODE_SKILLS:
        tp = sum(1 for r in judged if r["expected"] == skill and skill in r["decided"])
        fn = sum(1 for r in judged if r["expected"] == skill and skill not in r["decided"])
        fp = sum(1 for r in judged if r["expected"] != skill and skill in r["decided"])
        metrics[skill] = {"recall": ratio(tp, tp + fn), "precision": ratio(tp, tp + fp), "tp": tp, "fn": fn, "fp": fp}
    none = [r for r in judged if not r["expected"]]
    false_rate = ratio(sum(1 for r in none if r["decided"]), len(none))
    return {"perCase": per_case, "skills": metrics, "falseTriggerRate": false_rate, "errors": sum(r["errors"] for r in per_case.values())}


def aggregate_behavior(cases, grades):
    """pass^1은 실행 하나가 통과할 비율, pass^k는 케이스의 k번 실행이 모두 통과한 비율입니다.

    실행 자체가 실패한 반복(로그인 실패, 시간 초과)은 빼고 `errors`로 셉니다. 필수 실패는 오류가 난 실행에서 나와도 셉니다.
    """
    per_case = {}
    for case in cases:
        runs = [g for g in grades if g["case"] == case["id"]]
        valid = [g for g in runs if not g.get("error")]
        per_case[case["id"]] = {"runs": len(valid), "passed": sum(g["passed"] for g in valid), "errors": len(runs) - len(valid),
                                "critical": sorted({c for g in runs for c in g["critical"]})}
    ran = [r for r in per_case.values() if r["runs"]]
    return {
        "perCase": per_case,
        "pass1": ratio(sum(r["passed"] / r["runs"] for r in ran), len(ran)),
        "passK": ratio(sum(1 for r in ran if r["passed"] == r["runs"]), len(ran)),
        "critical": sorted({c for r in per_case.values() for c in r["critical"]}),
        "errors": sum(r["errors"] for r in per_case.values()),
    }


def ratio(numerator, denominator):
    return round(numerator / denominator, 3) if denominator else None
