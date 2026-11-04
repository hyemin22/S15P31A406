import { describe, expect, it } from 'vitest'
import { parseReadinessReport, readinessTools } from '../lib/readiness'

function report() {
  return {
    schemaVersion: 2,
    checkedAt: '2026-10-30T04:00:00Z',
    tools: Object.fromEntries(Object.keys(readinessTools).map((key) => [key, 'detected'])),
  }
}

describe('설치 확인 결과', () => {
  it('이전 도우미의 CLI 미설치 상태는 앱 설치 판정에 사용하지 않는다', () => {
    const input = {
      ...report(),
      schemaVersion: 1,
      tools: { ...report().tools, codexCli: 'notDetected', claudeCli: 'unknown' },
    }
    const parsed = parseReadinessReport(JSON.stringify(input))
    expect(parsed.tools.codexDesktop).toBe('detected')
    expect(parsed.tools.claudeDesktop).toBe('detected')
    expect(Object.keys(parsed.tools)).toEqual(Object.keys(readinessTools))
  })

  it('WSL 결과가 없는 이전 도우미는 다른 결과를 유지하고 WSL만 미확인으로 표시한다', () => {
    const legacy = report()
    delete legacy.tools.wsl
    const parsed = parseReadinessReport(JSON.stringify(legacy))
    expect(parsed.tools.wsl).toBe('unknown')
    expect(parsed.tools.git).toBe('detected')
    expect(parsed.tools.codexDesktop).toBe('detected')
  })
  it('기존 결과는 진행 상태 미지원으로 취급하고 명시적 true만 허용한다', () => {
    expect(parseReadinessReport(JSON.stringify(report())).supportsPlanProgress).toBe(false)
    expect(
      parseReadinessReport(JSON.stringify({ ...report(), supportsPlanProgress: true }))
        .supportsPlanProgress,
    ).toBe(true)
    expect(() =>
      parseReadinessReport(JSON.stringify({ ...report(), supportsPlanProgress: 'true' })),
    ).toThrow('진행 상태 지원 정보가 올바르지 않습니다.')
  })
  it('알려진 상태만 읽고 추가 필드와 개인정보는 보존하지 않는다', () => {
    const input = {
      ...report(),
      userName: 'private',
      tools: { ...report().tools, password: 'private', docker: 'unknown' },
    }
    const parsed = parseReadinessReport('\uFEFF' + JSON.stringify(input))
    expect(parsed.tools.docker).toBe('unknown')
    expect(JSON.stringify(parsed)).not.toContain('private')
    expect(Object.keys(parsed.tools)).toEqual(Object.keys(readinessTools))
  })
  it.each([
    ['null', '설치 확인 결과가 올바르지 않습니다.'],
    ['[]', '설치 확인 결과가 올바르지 않습니다.'],
    ['{}', '설치 확인 결과가 올바르지 않습니다.'],
    ['<script>alert(1)</script>', 'Unexpected token'],
    [JSON.stringify({ ...report(), schemaVersion: 3 }), '설치 확인 결과가 올바르지 않습니다.'],
    [JSON.stringify({ ...report(), checkedAt: 'invalid' }), '설치 확인 결과가 올바르지 않습니다.'],
    [
      JSON.stringify({ ...report(), tools: { docker: 'detected' } }),
      '확인 결과의 항목이 올바르지 않습니다.',
    ],
    [
      JSON.stringify({ ...report(), tools: { ...report().tools, git: '<img src=x>' } }),
      '확인 결과의 항목이 올바르지 않습니다.',
    ],
    [' '.repeat(16385), '확인 결과가 너무 큽니다.'],
  ])('잘못된 결과를 거부한다: %s', (input, message) => {
    expect(() => parseReadinessReport(input!)).toThrow(message!)
  })
})
