"""배포 플랫폼 백엔드 소스에서 MCP 도구 목록을 만듭니다. mock 서버의 `tools.json`은 이 결과입니다.

실제 서버(`McpToolRegistry`)와 같은 규칙을 따릅니다.
- `@McpApi`를 단 컨트롤러 메서드 하나가 도구 하나입니다. 설명은 `<description> (<apiId>)`입니다.
- 경로 변수·요청 파라미터·요청 본문 필드를 입력의 최상위 속성으로 펼치고, 모르는 입력은 받지 않습니다.
- 필수는 경로 변수, 기본값이 없고 null을 받지 않는 요청 파라미터, 본문의 `@NotBlank`·`@NotNull`·`@NotEmpty` 필드입니다.

    python backend_tools.py          # tools.json과 다르면 차이를 보여 줍니다
    python backend_tools.py --write  # tools.json을 다시 만듭니다
"""

import json
import re
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
BACKEND = ROOT / "deployment" / "backend" / "src" / "main" / "kotlin"
TOOLS = HERE / "tools.json"
STRING = r'"(?:[^"\\]|\\.)*"'
REQUIRED = ("NotBlank", "NotNull", "NotEmpty")
INTEGER = {"Int", "Long", "Short"}
NUMBER = {"Double", "Float", "BigDecimal"}
COLLECTION = {"List", "Set", "Collection"}


def sources():
    return "\n".join(p.read_text(encoding="utf-8") for p in sorted(BACKEND.rglob("*.kt")))


def strings(text):
    return "".join(json.loads(s.replace("\\$", "$")) for s in re.findall(STRING, text))


def closing(text, start):
    """`text[start]`의 여는 괄호와 짝이 맞는 닫는 괄호 위치입니다. 문자열 안의 괄호는 세지 않습니다."""
    depth, i = 0, start
    while i < len(text):
        if text[i] == '"':
            i = re.compile(STRING).match(text, i).end()
            continue
        depth += {"(": 1, ")": -1}.get(text[i], 0)
        if depth == 0:
            return i
        i += 1
    raise ValueError("괄호가 닫히지 않았습니다.")


def split_top(text):
    """괄호·꺾쇠·문자열 밖의 쉼표로 나눕니다."""
    parts, depth, current, i = [], 0, "", 0
    while i < len(text):
        if text[i] == '"':
            end = re.compile(STRING).match(text, i).end()
            current += text[i:end]
            i = end
            continue
        depth += {"(": 1, "<": 1, ")": -1, ">": -1}.get(text[i], 0)
        if text[i] == "," and depth == 0:
            parts.append(current)
            current = ""
        else:
            current += text[i]
        i += 1
    return [p.strip() for p in parts + [current] if p.strip()]


def strip_comments(text):
    return re.sub(r"/\*.*?\*/|//[^\n]*", "", text, flags=re.S)


def enum_values(src, name):
    match = re.search(rf"enum class {name}\s*(?:\([^)]*\))?\s*\{{", src)
    if not match:
        return None
    body = strip_comments(src[match.end():src.index("}", match.end())]).split(";")[0]
    # 값마다 생성자 인자가 여럿일 수 있어(`DEV_DEPLOY(InquiryCategory.PLATFORM, "확인용 배포")`) 괄호 · 문자열 밖의 쉼표로 나눕니다.
    return [re.match(r"\w+", v).group(0) for v in split_top(body)]


def schema(src, kotlin_type):
    kotlin_type = kotlin_type.strip().rstrip("?")
    generic = re.fullmatch(r"(\w+)<(.+)>", kotlin_type)
    if generic and generic.group(1) in COLLECTION:
        return {"type": "array", "items": schema(src, generic.group(2))}
    name = kotlin_type.split(".")[-1]
    if name == "String":
        return {"type": "string"}
    if name == "Boolean":
        return {"type": "boolean"}
    if name in INTEGER:
        return {"type": "integer"}
    if name in NUMBER:
        return {"type": "number"}
    values = enum_values(src, name)
    if values is not None:
        return {"type": "string", "enum": values}
    return {"type": "object"}


def description(annotations):
    match = re.search(r"@(?:field:)?(?:[\w.]+\.)?Schema\(\s*description\s*=\s*((?:" + STRING + r"\s*\+?\s*)+)", annotations)
    return strings(match.group(1)) if match else None


def body_inputs(src, class_name):
    start = re.search(rf"data class {class_name}\s*\(", src)
    if not start:
        raise ValueError(f"요청 본문 클래스가 없습니다: {class_name}")
    params = src[start.end():closing(src, start.end() - 1)]
    inputs = []
    for param in split_top(strip_comments(params)):
        field = re.search(r"va[lr]\s+(\w+)\s*:\s*([^=]+?)\s*(?:=.*)?$", param, re.S)
        annotations = param[: field.start()]
        required = any(re.search(rf"@field:{a}\b", annotations) for a in REQUIRED)
        inputs.append((field.group(1), field.group(2), required, description(annotations)))
    return inputs


def method_inputs(src, params):
    inputs = []
    for param in split_top(strip_comments(params)):
        match = re.search(r"(\w+)\s*:\s*([^=]+?)\s*(?:=.*)?$", param, re.S)
        annotations, name, kotlin_type = param[: match.start()], match.group(1), match.group(2)
        if "@PathVariable" in annotations:
            inputs.append((name, kotlin_type, True, description(annotations)))
        elif "@RequestParam" in annotations:
            options = re.search(r"@RequestParam(\([^)]*\))?", annotations).group(1) or ""
            optional = "required = false" in options or "defaultValue" in options or kotlin_type.strip().endswith("?")
            alias = re.search(r'(?:name|value)\s*=\s*"([^"]+)"|\(\s*"([^"]+)"', options)
            inputs.append(((alias and (alias.group(1) or alias.group(2))) or name, kotlin_type, not optional, description(annotations)))
        elif "@RequestBody" in annotations:
            inputs += body_inputs(src, kotlin_type.strip().rstrip("?").split(".")[-1])
    return inputs


def read_tools():
    """백엔드 소스의 MCP 도구 목록을 실제 서버의 tools/list와 같은 모양으로 돌려줍니다."""
    src = sources()
    tools = []
    for match in re.finditer(r"@McpApi\(", src):
        end = closing(src, match.end() - 1)
        args = src[match.end():end]
        name = re.search(r'name\s*=\s*"([^"]+)"', args).group(1)
        api_id = re.search(r'apiId\s*=\s*"([^"]+)"', args).group(1)
        text = strings(re.search(r"description\s*=\s*((?:" + STRING + r"\s*\+?\s*)+)", args).group(1))
        flag = lambda key: bool(re.search(rf"{key}\s*=\s*true", args))
        fun = re.compile(r"fun\s+\w+\s*\(").search(src, end)
        params = src[fun.end():closing(src, fun.end() - 1)]
        inputs = method_inputs(src, params)
        properties = {}
        for input_name, kotlin_type, _, desc in inputs:
            properties[input_name] = schema(src, kotlin_type)
            if desc:
                properties[input_name]["description"] = desc
        tools.append({
            "name": name,
            "description": f"{text} ({api_id})"[:4096],
            "inputSchema": {
                "type": "object",
                "properties": properties,
                "required": [n for n, _, required, _ in inputs if required],
                "additionalProperties": False,
            },
            "annotations": {"readOnlyHint": flag("readOnly"), "destructiveHint": flag("destructive"), "openWorldHint": False},
            "_meta": {"anthropic/requiresUserInteraction": flag("requiresUserInteraction")},
        })
    return sorted(tools, key=lambda t: t["name"])


def render(tools):
    lines = ",\n".join("  " + json.dumps(t, ensure_ascii=False) for t in tools)
    return f"[\n{lines}\n]\n"


def main():
    expected = render(read_tools())
    if "--write" in sys.argv:
        TOOLS.write_text(expected, encoding="utf-8")
        print(f"{TOOLS.name}: 도구 {len(read_tools())}개를 썼습니다.")
        return
    current = TOOLS.read_text(encoding="utf-8") if TOOLS.exists() else ""
    if current == expected:
        print(f"{TOOLS.name}이 백엔드와 같습니다.")
        return
    mine = {t["name"]: t for t in json.loads(current or "[]")}
    for tool in read_tools():
        if mine.pop(tool["name"], None) != tool:
            print(f"다름: {tool['name']}")
    for name in mine:
        print(f"백엔드에 없음: {name}")
    sys.exit(1)


if __name__ == "__main__":
    main()
