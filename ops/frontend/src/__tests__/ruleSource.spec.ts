import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import {
  composeRuleSource,
  emptyRuleFields,
  parseRuleSource,
  ruleAutoCheck,
  ruleIdOfPath,
  withAutoCheck,
  withoutAutoCheck,
} from '@/lib/ruleSource'
import { parseMarkdown } from '@/lib/markdown'

// 저장소의 Git 규칙 파일(첫 규칙 묶음 원본)을 그대로 읽습니다. 테스트는 ops/frontend에서 실행합니다.
const G01 = readFileSync(
  resolve(process.cwd(), '../../development-guardrail/policies/common/G-01.md'),
  'utf8',
)

describe('parseRuleSource', () => {
  it('Git 규칙 파일을 항목으로 나누고 다시 합치면 같은 원문이 된다', () => {
    const fields = parseRuleSource('common/G-01.md', G01)

    expect(fields?.id).toBe('G-01')
    expect(fields?.severity).toBe('BLOCK')
    expect(fields?.appTypes).toEqual(['frontend', 'fullstack'])
    expect(fields?.sections['고치는 방법']).not.toBe('')
    expect(fields && composeRuleSource(fields)).toBe(G01.replace(/\r\n/g, '\n'))
  })

  it('머리말이나 절을 알아볼 수 없으면 null이다', () => {
    expect(parseRuleSource('common/G-01.md', '# 제목만')).toBeNull()
    expect(parseRuleSource('common/G-01.md', `${G01}\n## 탐지 방법\n비공개\n`)).toBeNull()
    expect(parseRuleSource('secret/G-01.md', G01)).toBeNull()
  })

  it('머리말 값의 줄바꿈은 한 줄로 합친다', () => {
    const fields = { ...emptyRuleFields('G-11'), title: '첫 줄\n둘째 줄' }

    expect(composeRuleSource(fields)).toContain('title: 첫 줄 둘째 줄\n')
    expect(ruleIdOfPath('frontend/G-11.md')).toBe('G-11')
  })
})

describe('parseMarkdown', () => {
  it('문단, 목록, 코드 블록, 인라인 코드를 나누고 HTML은 글자로 둔다', () => {
    const blocks = parseMarkdown('첫 문단 `code`\n\n- 하나\n- **둘**\n\n```yaml\na: <b>1</b>\n```')

    expect(blocks).toEqual([
      {
        type: 'paragraph',
        inlines: [
          { type: 'text', text: '첫 문단 ' },
          { type: 'code', text: 'code' },
        ],
      },
      {
        type: 'list',
        ordered: false,
        items: [[{ type: 'text', text: '하나' }], [{ type: 'strong', text: '둘' }]],
      },
      { type: 'code', language: 'yaml', text: 'a: <b>1</b>' },
    ])
  })
})

describe('auto_check', () => {
  const base = composeRuleSource({ ...emptyRuleFields('G-04'), title: '제목', summary: '요약' })

  it('켜면 auto_fix_allowed 다음 줄에 넣고, 끄면 false로 바꾸며, 없을 때 끄면 그대로 둔다', () => {
    const on = withAutoCheck(base, true)
    expect(on).toContain('auto_fix_allowed: false\nauto_check: true\n---\n')
    expect(ruleAutoCheck(on)).toBe(true)
    const off = withAutoCheck(on, false)
    expect(off).toContain('auto_check: false\n---\n')
    expect(ruleAutoCheck(off)).toBe(false)
    expect(withAutoCheck(base, false)).toBe(base)
    expect(withoutAutoCheck(off)).toBe(base)
  })

  it('편집기 항목으로 나눴다 합쳐도 auto_check를 지킨다', () => {
    const fields = parseRuleSource('common/G-04.md', withAutoCheck(base, true))
    expect(fields?.autoCheck).toBe(true)
    expect(fields && composeRuleSource(fields)).toBe(withAutoCheck(base, true))
  })
})
