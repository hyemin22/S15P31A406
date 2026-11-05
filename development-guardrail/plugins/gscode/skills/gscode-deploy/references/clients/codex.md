# Codex 배포 질문

Codex 환경에서만 적용한다. request_user_input_async 또는 현재 모드에서 허용된 질문 도구를 실제로 호출한다. 질문 하나의 title에는 짧은 문장, options에는 라벨·설명을 넣고 긴 설명은 본문에 둔다.

[채팅 선택 UI](../../../gscode-plan/references/choice-ui.md)에 따라 복수 선택은 `gscode-choice.select_multiple` MCP를 우선 사용하고, 미지원 시 항목 선택 → 추가 선택/선택 완료/선택 수정으로 누적한다. 임의 multiSelect 필드를 추가하거나 별도 선택 웹페이지·로컬 서버를 만들지 않는다. 도구가 없거나 실패하면 제한을 알리고 미확정으로 둔다. 실제 응답 전에는 동의로 기록하거나 외부 요청을 실행하지 않는다.
