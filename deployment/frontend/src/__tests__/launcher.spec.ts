import { describe, expect, it } from 'vitest'
import { planLaunchUrl, projectLaunchUrl } from '../lib/launcher'
const id = 'a12e4a15-1e13-4fe8-89f0-02d3c20e7b7e'
describe('시작 도우미 주소', () => {
  it('특수문자를 데이터로 인코딩하고 서버·토큰·명령어를 전달하지 않는다', () => {
    const idea = '매출 & $(테스트) + "기획"'
    const url = new URL(planLaunchUrl(idea, id, true))
    expect(url.searchParams.get('idea')).toBe(idea)
    expect([...url.searchParams.keys()]).toEqual(['requestId', 'idea', 'saveOnly'])
    expect(projectLaunchUrl(7)).toBe('gscode://project?projectId=7')
  })
  it('Claude를 명시하고 기존 Codex 링크는 유지한다', () => {
    expect(new URL(planLaunchUrl('매출 앱', id, false, 'claude')).searchParams.get('client')).toBe(
      'claude',
    )
    expect(projectLaunchUrl(7, 'claude')).toBe('gscode://project?projectId=7&client=claude')
    // 런타임에 외부 값이 들어와도 도구 이름을 명령으로 사용하지 않는다.
    // @ts-expect-error 잘못된 외부 도구 값
    expect(() => projectLaunchUrl(7, 'other')).toThrow('사용할 AI 도구')
  })
  it('빈 설명·길이 초과·잘못된 작업 번호를 거절한다', () => {
    expect(() => planLaunchUrl(' ', id, false)).toThrow('앱 설명은 1~500자로 적어 주세요.')
    expect(() => planLaunchUrl('x'.repeat(501), id, false)).toThrow(
      '앱 설명은 1~500자로 적어 주세요.',
    )
    expect(() => planLaunchUrl('앱', '../bad', false)).toThrow('새 기획을 다시 시작해 주세요.')
    for (const value of [0, -1, 1.5, NaN, Number.MAX_SAFE_INTEGER + 1])
      expect(() => projectLaunchUrl(value)).toThrow('앱 번호가 올바르지 않아요.')
  })
})
