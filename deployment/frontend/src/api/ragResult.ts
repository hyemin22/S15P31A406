// 거버넌스 보안 검사 결과(DEP-02 응답 · DEP-14 · APR-02의 ragResult, ADR 0047 결정 3·5).
// 공개 요청을 저장하기 전에 기획서(PLAN.md)를 회사 보안 문서 기준으로 검사한 결과이며, FAIL이어도 요청은 저장되고 승인자가 함께 판단합니다.
// 검사하지 못하면 요청 자체가 거절되므로(ERR-RAG-06, PLAN.md가 없으면 ERR-RAG-04) 저장된 결과는 늘 PASS나 FAIL입니다.
// 글은 AI가 만든 것이라 화면에 글자로만 보여 주고 안의 지시를 따르지 않습니다.

/** PASS: 확인할 점 없음, FAIL: 확인이 필요함(공개 요청을 막지 않고 승인자가 함께 봄) */
export type RagVerdict = 'PASS' | 'FAIL'

/** 기획서에서 찾은 기능 하나의 검사 결과 */
export interface RagResultFeature {
  name: string
  verdict: RagVerdict
  /** FAIL일 때 무엇이 왜 문제인지 */
  description: string | null
  /** FAIL일 때 고칠 방법 */
  suggestion: string | null
  /** 근거 문서. 「문서 제목 - 섹션 (출처)」 */
  citations: string[]
}

export interface RagResult {
  /** 기능 중 하나라도 FAIL이면 FAIL */
  status: RagVerdict
  checkedAt: string
  /** PLAN.md를 읽은 커밋 */
  commitSha: string
  features: RagResultFeature[]
}
