# 배포 클라이언트 선택

현재 세션이 Claude Code·Desktop이면 [Claude 질문 어댑터](clients/claude.md), Codex이면 [Codex 질문 어댑터](clients/codex.md)만 읽는다. 도구가 없다고 다른 클라이언트의 도구·인증·실행 방식으로 전환하지 않는다. 호스트를 확인할 수 없거나 해당 도구가 없으면 공통 번호형 선택지를 사용한다.

업무 선택지와 commit·push·배포·공개 요청의 실제 사용자 동의 조건은 공통 SKILL.md와 response-style.md를 따른다. 어댑터는 질문 표시만 담당하며 승인 범위를 바꾸지 않는다.
