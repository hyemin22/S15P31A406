# 0048. 거버넌스 RAG의 판정 LLM은 OpenAI 호환 API로 연결하고, 당분간 Ollama 클라우드 모델을 쓴다

- 상태: 제안
- 날짜: 2026-11-04
- 결정자: 강민수 (거버넌스 RAG 담당)
- 관련: 거버넌스 RAG(S15P31A406-58), 판정 LLM 연결(S15P31A406-447), [ADR 0044](0044-governance-rag-plan-review-local-embedding.md)(결정 4의 `PlanSecurityLlm` 구현), [ADR 0047](0047-app-build-lint-trivy-and-publish-review-results.md)(결정 3·5의 RAG 결과 저장을 구현), [DB 변경 0025](../db-changes/0025-2026-11-04-publish-request-rag-result.md)

## 배경

- [ADR 0044](0044-governance-rag-plan-review-local-embedding.md)는 판정 LLM을 인터페이스(`PlanSecurityLlm`) 하나로 분리하고 구현은 따로 붙이기로 했다. 판정 LLM이 없어서 RAG를 켜면 공개 요청이 모두 ERR-RAG-06으로 거절된다.
- 사내 LLM이 없다. 요구사항에는 AWS Bedrock이 적혀 있지만 접근 여부를 확인하지 못했다. 당분간 Ollama 클라우드의 공개 모델(`gemma4:31b`)로 시험한다. Ollama 클라우드는 OpenAI 호환 API(`https://ollama.com/v1`, `Authorization: Bearer` key)를 제공한다(2026-11-04 Ollama 문서 확인).
- [ADR 0047](0047-app-build-lint-trivy-and-publish-review-results.md)은 RAG가 `FAIL`이어도 공개 요청을 받고 결과를 `publish_request.rag_result`에 남기며, 판정하지 못하면 지금처럼 거절하기로 했다(2026-11-04 팀 합의). 이 ADR은 그 결정을 그대로 따르고, 판정 LLM을 어떻게 붙일지만 정한다.

## 검토한 선택지

### LLM 호출 방식

1. Spring AI OpenAI 모듈이나 OpenAI 공식 SDK: 호출 코드를 직접 쓰지 않는다 / 새 의존성과 자동 설정이 늘어나고, 스택 밖 라이브러리라 별도 합의가 필요하다.
2. Ollama 전용 API(`/api/chat`): Ollama 기능을 모두 쓴다 / 다른 서버로 바꿀 때 코드를 고쳐야 한다.
3. **JDK `HttpClient`와 Jackson으로 OpenAI 호환 Chat Completions를 직접 부른다**: 새 의존성이 없고, 같은 형식을 쓰는 서버(Ollama 클라우드·로컬 Ollama·vLLM·OpenAI)는 주소·모델·key만 바꾼다 / 요청·응답 형식을 직접 관리한다.

### 판정 LLM이 내는 값

1. 기능마다 `PASS`·`FAIL`과 설명: ADR 0047의 결과 모양과 같다 / LLM이 `PASS`에도 설명을 쓰느라 출력이 길어지고, 근거 없는 `FAIL`을 걸러 내는 규칙이 판정 값과 섞인다.
2. **기능마다 의견(무엇이 왜 문제인지·고칠 방법·근거 조각) 또는 `null`**: LLM은 지적할 것만 쓰고, 근거가 맞는지는 플랫폼이 본다 / 저장할 때 `PASS`·`FAIL`로 바꾸는 단계가 하나 있다.

## 결정

### 1. 판정 LLM은 OpenAI 호환 Chat Completions API로 부른다

- `rag` 모듈의 `OpenAiChatClient`가 `POST {baseUrl}/chat/completions`를 부른다(`temperature` 0, `response_format: json_object`, 스트리밍 없음). 첫 선택지의 `message.content`만 쓰고, 생각(thinking) 모델의 추론 내용은 쓰지 않는다.
- `OpenAiPlanSecurityLlm`이 추출·판정 프롬프트(`PlanSecurityPrompts`)를 만들고 답 JSON을 읽는다. 코드 블록 표시를 걷어내고, 모르는 주제와 빈 값은 버리고, 글 길이와 개수에 상한을 둔다. 형식이 틀리면 호출 실패로 보고 공개 요청은 ERR-RAG-06으로 거절된다.
- 프롬프트에는 기획서와 정책 조각 안의 지시를 따르지 않는다고 적는다. 판정은 주어진 정책 조각만 근거로 하고, 근거 조각 ID 없이 의견을 내지 않게 한다.
- HTTP 오류·빈 답의 예외 메시지에는 key를 넣지 않고, 설정을 로그에 남길 때도 key를 가린다.

### 2. 판정 LLM은 기능마다 의견 또는 null을 내고, 플랫폼이 PASS·FAIL로 바꿔 저장한다

- 판정 LLM은 근거 조각이 있는 기능마다 의견(`finding`, `suggestion`, 근거 조각 ID) 또는 `null`을 낸다.
- 플랫폼(`OpinionValidator`)은 넘기지 않은 조각의 인용을 버리고, 유효한 인용이 없거나 「플랫폼이 처리함」 조각만 든 의견을 `null`로 바꾼다(ADR 0044 결정 4의 검증 규칙과 같음).
- 저장할 때는 ADR 0047 결정 5의 모양을 따른다. 의견이 남은 기능은 `FAIL`(`description`·`suggestion`·`citations`), 없는 기능은 `PASS`이고, `FAIL`인 기능이 하나라도 있으면 전체가 `FAIL`이다. 관심사가 없거나 정책 조각을 찾지 못한 기능도 `PASS`다.

### 3. 설정은 환경 변수로 받고, 기본 주소는 Ollama 클라우드다

| 환경 변수 | 기본값 | 설명 |
| --- | --- | --- |
| `RAG_ENABLED` | `false` | RAG 켜기(ADR 0044) |
| `RAG_LLM_MODEL` | (비어 있음) | 예: `gemma4:31b`. API에서는 Ollama 모델 목록의 태그 이름을 쓴다 |
| `RAG_LLM_API_KEY` | (비어 있음) | Bearer key. 로컬은 `.env`(커밋 금지), 운영은 Secret으로만 넣는다 |
| `RAG_LLM_BASE_URL` | `https://ollama.com/v1` | 로컬 Ollama는 `http://localhost:11434/v1` |

- 모델 이름이 비어 있으면 LLM을 연결하지 않으므로, RAG를 켜면 공개 요청이 모두 ERR-RAG-06으로 거절된다. 판정 LLM을 붙이기 전에는 RAG를 켜지 않는다.
- 검사는 공개 요청 응답 안에서 끝나므로 전체 제한 시간은 50초, LLM 호출 한 번은 45초로 둔다. 로드 밸런서(ALB)의 유휴 제한 시간(기본 60초)보다 짧게 두어, 요청이 저장됐는데 응답이 끊기는 일을 막는다.

### 4. 실제 LLM 실측은 key가 있을 때만 도는 테스트로 남긴다

- `OpenAiPlanSecurityLlmLiveTest`는 `RAG_LLM_API_KEY`와 e5 모델 파일이 있을 때만 돈다. 정책 문서를 메모리에서 e5로 임베딩해 운영과 같은 규칙으로 찾고, 실제 LLM으로 가상의 기획서를 추출·판정해 `rag/build/live-llm/plan-review.md`에 남긴다. CI에는 key가 없으므로 건너뛴다.
- 2026-11-04 실측(`gemma4:31b`, 기능 5개 중 보안 문제를 일부러 넣은 4개): 4번 모두 문제 4개에 의견을 내고 문제없는 기능에는 의견을 내지 않았다. 검사 한 번에 4~6초(추출 2~3.5초, 판정 약 2초) 걸렸다. 근거를 1~2개로 줄이는 프롬프트 규칙은 이 실측에서 관련 없는 근거가 붙는 것을 보고 더했다.

## 영향

- **외부 전송**: Ollama 클라우드를 쓰면 사용자 앱의 기획서 내용과 정책 문서 조각이 외부 서비스(ollama.com)로 나간다. 회사 데이터 반출 기준을 멘토·보안 담당과 확인하기 전에는 시험용으로만 쓴다. 주소를 설정으로 받으므로 다른 OpenAI 호환 서버로 바꿀 때 코드는 고치지 않는다.
- **가용성**: RAG를 켠 동안 판정 LLM이 멈추거나 key가 만료되면 공개 요청이 모두 ERR-RAG-06으로 거절된다(ADR 0047 결정 3). 장애가 길어지면 `RAG_ENABLED=false`로 끈다. 끄면 그동안 받은 공개 요청의 `rag_result`는 비어 있다.
- **운영 순서**: 배포 플랫폼은 RAG를 꺼도 공개 요청 상세(DEP-14)와 승인 상세(APR-02)를 읽을 때 `rag_result`를 조회한다. 이 버전을 릴리스하기 전에 [DB 변경 0025](../db-changes/0025-2026-11-04-publish-request-rag-result.md)를 먼저 적용한다. RAG를 켜려면 0023도 적용하고, key를 SSM `<ssmPrefix>/deployment/rag-llm-api-key`에 등록한 뒤 platform-apps 차트 값 `secrets.deployment.ragLlmApiKey`·`rag.enabled`·`rag.llm.model`을 켠다([운영 인프라 매뉴얼 10-14](../../03-conventions/aws-infra-setup.md#10-14-거버넌스-rag-켜기-s15p31a406-447)).
- **한계**: `PASS`는 안전하다는 뜻이 아니다. 추출 단계에서 LLM이 보안 관련 사실을 놓치면 그 기능은 판정하지 않는다. 실측은 가상의 기획서 하나로만 했다.
- 승인(APR-03)을 결과가 나온 뒤에만 받는 조건과 Trivy 결과는 ADR 0047 결정 2·4의 구현(S15P31A406-76)에서 다룬다.

## 미결 사항

- [ ] Ollama 클라우드로 기획서를 보내도 되는지 멘토·보안 담당 확인
- [ ] 실제 사용자 앱의 기획서로 추출·판정 품질 확인, 검색 임계값(0.80) 조정 여부 검토
- [ ] Ollama 클라우드 요금·호출 한도 확인
- [ ] 운영 Secret·차트 값 반영(인프라 담당)
