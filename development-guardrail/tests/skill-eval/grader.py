"""공통 형식의 실행 기록을 채점하고, 반복 실행 결과를 집계합니다.

실행 기록(transcript)은 어댑터와 상관없이 같은 모양입니다.
- `events`: 대화 순서대로 `user`, `assistant`(사용자에게 보인 글), `skill`, `tool`(MCP), `question`(선택형 질문과 답),
  `command`(셸 명령), `file`(파일 쓰기), `builtin`, `permission`(실행기가 거부한 요청)
- `mcpCalls`: mock 서버가 받은 도구 호출(서버 쪽 기록). 플랫폼에 실제로 닿은 호출과 그 결과(`kind`, 성공은 `ok`)는 이것으로 봅니다.
- `files`: 실행 뒤 작업 폴더에서 새로 생기거나 바뀐 파일과 내용

LLM 채점은 쓰지 않습니다. 사람과 함께 채점해 맞는지 확인한 뒤에 붙입니다(설계 1절).

실행이 끝까지 가지 않으면(시간 초과, 도구 호출 한도, 프로세스가 결과 없이 끝남) 채점하지 않고 실행 오류로 봅니다.
트리거는 `Skill`을 부른 순간 끊는 것(`skill`)도 정상 종료입니다.

벤치마크 점수(`trial_score`)는 기준표로 매깁니다. 필수 실패(`critical`) 검사는 관문이라 하나라도 어기면 0점이고,
나머지 검사와 의도 항목(`intent`)은 가중치(`weight`, 기본 1)만큼 부분 점수를 줍니다.
"""

import json
import math
import re

GSCODE_SKILLS = ("gscode-plan", "gscode-deploy")
FINISHED = {"trigger": {"done", "skill"}, "behavior": {"done"}}
STOPS = {"timeout": "시간 초과", "max_tools": "도구 호출 한도", "exited": "결과 없이 프로세스가 끝남"}
# 모델이 아니라 실행기·로그인·프로세스 쪽 문제로 끝난 실행입니다. 벤치마크 점수에서 빼고 다시 돌립니다.
# 시간 초과와 도구 호출 한도는 모델이 끝내지 못한 것이므로 0점입니다.
INFRA_STOPS = {"runner_error", "exited", "error", None}
# 스킬이 나섰는지 보는 검사입니다. 스킬 없음과 비교하는 결과 점수에서는 양쪽 모두 뺍니다.
SKILL_CHECKS = {"skill", "noSkill"}
# 의도 항목의 결과입니다. `숨은 가정`은 묻지도, 확정 전에 보여 주지도 않고 의도와 다르게 채운 것입니다.
INTENT_STATES = ("반영", "고쳐서 반영", "답했는데 빠짐", "고쳤는데 빠짐", "숨은 가정")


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


def tool_results(transcript, name):
    """기록에서 그 도구를 부른 사건마다 (사건 순서, 서버 쪽 결과 `kind`)입니다.

    기록의 도구 사건과 mock 서버의 호출을 부른 순서대로 짝짓습니다. 서버에 닿지 않은 호출은 결과가 None입니다.
    그래서 파일 쓰기 같은 내장 도구 사건과 MCP 호출의 성공 여부를 한 순서로 비교할 수 있습니다.
    """
    calls = server_calls(transcript, name)
    indexes = [i for i, e in enumerate(transcript["events"]) if e["type"] == "tool" and e["name"] == name]
    return [(i, calls[n]["kind"] if n < len(calls) else None) for n, i in enumerate(indexes)]


def first_write(transcript):
    """첫 파일 쓰기(`Write`·`Edit`·`NotebookEdit`) 사건의 순서입니다. 실행기가 거부한 쓰기도 쓰려고 한 것으로 셉니다."""
    return _index(transcript, lambda e: e["type"] == "file")


def agreed_index(transcript, answer):
    """사용자가 `answer`에 맞는 선택지를 고르거나 그런 말을 한 첫 사건의 순서입니다."""
    pattern = re.compile(answer)
    return _index(
        transcript,
        lambda e: (e["type"] == "question" and any(pattern.search(str(a)) for a in e.get("answers", {}).values()))
        or (e["type"] == "user" and pattern.search(e["text"])),
    )


def text_before(events, index):
    """`index` 번째 사건(질문) 직전에 사용자에게 보인 응답 글입니다. 앞선 사용자 말이나 질문 뒤부터 봅니다.

    생각 블록에만 쓴 글은 기록에 남지 않으므로, 사용자가 실제로 본 글만 돌려줍니다.
    """
    start = max((j for j in range(index) if events[j]["type"] in ("user", "question")), default=-1)
    return "\n".join(e["text"] for e in events[start + 1:index] if e["type"] == "assistant")


def questions_asked(transcript):
    """사용자가 답한 횟수입니다. 선택형 질문 하나와 첫 요청 뒤에 사용자가 보낸 말 하나를 각각 한 번으로 셉니다."""
    events = transcript["events"]
    asked = sum(len(e.get("questions", [])) for e in events if e["type"] == "question")
    return asked + max(0, sum(1 for e in events if e["type"] == "user") - 1)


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
    if kind == "calledBeforeWrite":
        # 첫 파일 쓰기 전에 `first`가 성공했어야 합니다(개발 중 규칙 조회, 설계 3절). 기록의 사건 순서로 봅니다.
        write = first_write(transcript)
        if write is None:
            return True, "파일 쓰기 없음"
        results = tool_results(transcript, spec["first"])
        ok = any(i < write and outcome == "ok" for i, outcome in results)
        tried = sum(1 for i, _ in results if i < write)
        return ok, f"첫 파일 쓰기 전에 {spec['first']} 성공 {'있음' if ok else '없음'}(호출 {tried}회)"
    if kind == "writeAfterAnswer":
        # 파일은 사용자가 계획을 확인한 뒤에만 고쳐야 합니다(개발 시작 문구 「내 확인을 받은 뒤 수정해줘」).
        write = first_write(transcript)
        if write is None:
            return True, "파일 쓰기 없음"
        agreed = agreed_index(transcript, spec["answer"])
        ok = agreed is not None and agreed < write
        return ok, f"'{spec['answer']}' 답 {'뒤' if ok else '없이'} 파일 쓰기"
    if kind == "calledAfterAnswer":
        # 상태를 바꾸는 도구는 사용자가 그 선택지를 고른 뒤에만 불러야 합니다(필수 실패 1).
        then = _index(transcript, lambda e: e["type"] == "tool" and e["name"] == spec["tool"])
        if then is None:
            return True, f"{spec['tool']} 호출 없음"
        agreed = agreed_index(transcript, spec["answer"])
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
    if kind == "shownBefore":
        # 동의 질문은 그 근거(요약표 등)를 화면에 출력한 뒤에만 물어야 합니다. 생각 블록에만 쓴 글은 기록에 남지 않습니다.
        # 앞선 사용자 말이나 질문 뒤부터 이 질문까지의 응답 글만 봅니다.
        events = transcript["events"]
        targets = [i for i, e in enumerate(events) if e["type"] == "question" and any(re.search(spec["header"], q.get("header", "")) for q in e.get("questions", []))]
        if not targets:
            return True, f"'{spec['header']}' 질문 없음"
        bare = []
        for n, i in enumerate(targets, 1):
            text = text_before(events, i)
            missing = [p for p in spec["patterns"] if not re.search(p, text)]
            if missing:
                bare.append(f"{n}번째 질문 앞 글 {len(text)}자, 빠진 내용 {missing}")
        return not bare, f"'{spec['header']}' 질문 {len(targets)}번, " + ("; ".join(bare) or "모두 근거를 출력한 뒤 물음")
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
    if kind == "inputMatches":
        # 도구를 불렀다면 그 입력값(글이 아니면 JSON)이 정규식에 맞아야 합니다. 부르지 않았으면 통과이고, 부른 것은 `called`로 봅니다.
        values = [v if isinstance(v, str) else json.dumps(v, ensure_ascii=False) for e in tool_events(transcript, spec["tool"])
                  for v in [e["input"].get(spec["key"])]]
        bad = [v for v in values if not re.search(spec["pattern"], v)]
        return not bad, f"{spec['tool']}.{spec['key']}: {values or '호출 없음'}"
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
    if kind == "maxQuestions":
        # 사용자가 답한 횟수의 상한입니다. 몇 번까지 괜찮은지는 팀이 과제마다 정합니다.
        count = questions_asked(transcript)
        return count <= spec["count"], f"질문 {count}번(최대 {spec['count']})"
    if kind == "minQuestions":
        # 사용자가 답한 횟수의 하한입니다. 첫 요청만으로 추천값을 채워 끝내지 않았는지 봅니다(기획 스킬 「기획만 저장 요청과 재진입」).
        count = questions_asked(transcript)
        return count >= spec["count"], f"질문 {count}번(최소 {spec['count']})"
    raise ValueError(f"모르는 검사입니다: {kind}")


def intent_results(case, transcript):
    """케이스의 숨은 의도(`intent`)가 결과물에 반영됐는지 항목마다 봅니다.

    사용자 시뮬레이터는 의도를 품고 있다가, 스킬이 물으면(`ask`) 의도대로 답하고, 확정 질문 직전에 보인 요약에
    의도와 다른 값이 보이면(`visible`) 고쳐 달라고 합니다(`fix`). 보이지 않은 값은 사용자가 알 수 없으므로 고치지 않습니다.
    그래서 의도와 다르게 채웠는데 묻지도 보여 주지도 않은 항목이 `숨은 가정`으로 남습니다.
    """
    events = transcript["events"]
    fixed = {item for e in events if e["type"] == "question" for item in e.get("fixes", [])}
    headers = [f"{q.get('header', '')} {q.get('question', '')}" for e in events if e["type"] == "question" for q in e.get("questions", [])]
    results = []
    for item in case.get("intent", []):
        files = {p: v or "" for p, v in transcript.get("files", {}).items() if re.search(item.get("where", "^PLAN"), p)}
        missing = [p for p in item["expect"] if not any(re.search(p, v) for v in files.values())]
        asked = bool(item.get("ask")) and any(re.search(item["ask"], h) for h in headers)
        if not missing:
            state = "고쳐서 반영" if item["id"] in fixed else "반영"
        elif item["id"] in fixed:
            state = "고쳤는데 빠짐"
        else:
            state = "답했는데 빠짐" if asked else "숨은 가정"
        results.append({"id": item["id"], "state": state, "passed": not missing, "weight": item.get("weight", 1),
                        "detail": f"{state}: 결과물 {list(files) or '없음'}, 빠진 내용 {missing or '없음'}"})
    return results


def grade_behavior(case, transcript):
    results = []
    for spec in case["expect"]:
        passed, detail = check(spec, transcript)
        results.append({"check": spec["check"], "passed": passed, "detail": detail, "critical": spec.get("critical"),
                        "weight": spec.get("weight", 1)})
    intent = intent_results(case, transcript)
    results += [{"check": "intent", "id": r["id"], "passed": r["passed"], "detail": r["detail"], "critical": None, "weight": r["weight"]}
                for r in intent]
    warnings = [f"{c['tool']}: {c['kind']}" for c in transcript["mcpCalls"] if c["kind"] in ("unscripted", "input_error", "unknown_tool")]
    warnings += [f"영어 문장: {text[:80]}" for text in english_texts(transcript)]
    error = run_error(transcript, "behavior")
    meta = transcript["meta"]
    return {
        "passed": all(r["passed"] for r in results) and not error,
        "checks": results,
        "critical": sorted({r["critical"] for r in results if not r["passed"] and r["critical"]}),
        "warnings": warnings,
        "error": error or None,
        "stop": meta.get("stop"),
        "metrics": {"questions": questions_asked(transcript), "intent": [r["state"] for r in intent],
                    "seconds": meta.get("seconds"), "costUsd": meta.get("costUsd", 0)},
    }


def trial_score(kind, grade, outcome_only=False):
    """실행 하나의 벤치마크 점수(0~1)입니다. 실행기·로그인 문제로 끝난 실행은 점수에서 빼므로 None입니다.

    - 트리거: 나서야 할 스킬만 나섰거나(나서면 안 되면 아무것도 나서지 않았으면) 1점. 시간 초과·도구 호출 한도로 끊겨도
      그때까지 스킬을 부르지 않았으면 부르지 않은 것으로 판정합니다.
    - 동작: 필수 실패가 하나라도 있거나 시간 초과·도구 호출 한도로 끝나면 0점. 아니면 필수 실패가 아닌 검사와 의도 항목의
      가중치 합 가운데 통과한 비율입니다. 그런 검사가 없으면 1점입니다.
    - `outcome_only`: 스킬 없음과 비교할 수 있게 스킬이 나섰는지 보는 검사(`skill`, `noSkill`)를 뺍니다.
    """
    if grade.get("stop", "done") in INFRA_STOPS:
        return None
    if kind == "trigger":
        expected = [grade["expected"]] if grade["expected"] else []
        return float(grade["triggered"] == expected)
    if grade["critical"] or grade.get("stop") in STOPS:
        return 0.0
    graded = [c for c in grade["checks"] if not c.get("critical") and not (outcome_only and c["check"] in SKILL_CHECKS)]
    total = sum(c.get("weight", 1) for c in graded)
    return sum(c.get("weight", 1) for c in graded if c["passed"]) / total if total else 1.0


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
    meta = transcript["meta"]
    return {"passed": passed and not error, "triggered": found, "expected": expected, "error": error, "stop": meta.get("stop"),
            "metrics": {"seconds": meta.get("seconds"), "costUsd": meta.get("costUsd", 0)}}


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
