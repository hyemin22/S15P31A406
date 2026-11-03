# Claude 배포 질문 어댑터

Claude 환경에서만 읽는다. 기존 AskUserQuestion을 사용해 한 번에 질문 하나, 선택지 2~4개를 표시한다. label·description은 response-style.md의 원래 문구를 유지하고 공통 형식 본문을 먼저 쓴다. 직접 입력(Other)을 받는다. 복수 선택 질문이면 실제 multiSelect 기능으로 함께 받는다.

도구가 없거나 선택지를 모두 표현할 수 없으면 [선택지 보여 주기](../response-style.md#3-선택지-보여-주기)의 번호형으로 받는다. 다른 클라이언트의 질문 도구나 로컬 선택 화면으로 대체하지 않는다. 도구 표시·추천·사전 선택은 동의가 아니며 실제 답변 전에는 commit·push·배포·공개 요청을 실행하지 않는다.

인증이 필요하면 /mcp에서 현재 GSCode 연결(시작 도우미는 gscode-start-claude, 직접 설치는 gscode) 인증을 안내하고 사용자가 직접 브라우저 동의를 하게 한다.
