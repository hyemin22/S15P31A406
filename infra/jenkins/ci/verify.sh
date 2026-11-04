#!/usr/bin/env bash
# Verify 단계: 이 폴더의 검사(checks/)를 모두 실행합니다. 검사는 개발 규칙과 상관없이 infra/jenkins에 정의된 대로만 동작합니다.
# 개발 규칙은 AI 에이전트가 MCP로 읽는 안내이고, 규칙을 바꿔도 Jenkins 검사는 바뀌지 않습니다(ADR 0040).
# 구조 검사(G-04)가 실패해도 나머지 검사(G-14 마이그레이션, G-04 Lint 설정 보호, G-01·G-15 비밀정보)를 이어서 실행해 위반을 한 번에 알립니다.
source "$(dirname "$0")/lib.sh"

mkdir -p "$CI_STATE"
: >"$CI_STATE/failures.jsonl"
: >"$CI_STATE/warnings.jsonl"

failed=0
bash "$CI_DIR/checks/structure.sh" || failed=1
bash "$CI_DIR/checks/migration.sh" || failed=1
bash "$CI_DIR/checks/lint-config.sh" || failed=1
bash "$CI_DIR/checks/secrets.sh" || failed=1
[ "$failed" -eq 0 ] || exit 1
