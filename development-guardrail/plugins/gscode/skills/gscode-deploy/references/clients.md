# 배포 클라이언트 선택

현재 세션이 Claude Code·Desktop이면 [Claude 질문 어댑터](clients/claude.md), Codex이면 [Codex 질문 어댑터](clients/codex.md)만 읽는다. [공통 선택 UI](../../gscode-plan/references/choice-ui.md)에 따라 실제 채팅 질문 UI를 사용한다. 복수 선택 미지원 시 항목 선택과 추가/완료/수정 UI로 전체 선택을 누적한다. 질문 도구가 없으면 제한을 알리고 미확정으로 두며 별도 선택 페이지는 사용하지 않는다. 번호형·텍스트 답변을 자동 요구하거나 다른 클라이언트의 인증으로 전환하지 않는다.

업무 선택지와 commit·push·배포·공개 요청의 실제 사용자 동의 조건은 공통 SKILL.md와 response-style.md를 따른다. 어댑터는 질문 표시만 담당하며 승인 범위를 바꾸지 않는다.
