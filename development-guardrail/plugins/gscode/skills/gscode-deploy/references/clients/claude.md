# Claude 배포 질문 어댑터

Claude 환경에서만 읽는다. 단일 선택은 기존 AskUserQuestion을 사용해 한 번에 질문 하나, 선택지 2~4개를 표시한다. label·description은 response-style.md의 원래 문구를 유지하고 공통 형식 본문을 먼저 쓴다. 직접 입력(Other)을 받는다. 복수 선택은 제공된 `gscode-choice.select_multiple`을 우선 사용하고 MCP 미지원 시 AskUserQuestion의 실제 multiSelect 기능으로 받는다.

복수 선택을 지원하지 않으면 [채팅 선택 UI](../../../gscode-plan/references/choice-ui.md)의 누적 선택을 사용한다. 질문 도구가 없으면 제한을 알리고 해당 결정을 미확정으로 두며 별도 선택 페이지를 만들지 않는다. 다른 클라이언트의 질문 도구·인증으로 대체하지 않는다. 도구 표시·추천·사전 선택은 동의가 아니며 실제 답변 전에는 commit·push·배포·공개 요청을 실행하지 않는다.

인증이 필요하면 /mcp에서 현재 GSCode 연결(시작 도우미는 gscode-start-claude, 직접 설치는 gscode) 인증을 안내하고 사용자가 직접 브라우저 동의를 하게 한다.
