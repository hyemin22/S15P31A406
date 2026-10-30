// 아이콘 대응표(icons.ts)의 이름이 모두 ICONS.md에 있는 사내 아이콘 이름인지 확인합니다.
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import { ICON_MAP, resolveIcon } from '../icons'

function iconNames(): Set<string> {
  const markdown = readFileSync(resolve(__dirname, '../ICONS.md'), 'utf8')
  const names = new Set<string>()
  for (const [, name] of markdown.matchAll(/`([^`]+)`/g)) {
    names.add(name!)
    // `_solid`만 있는 이름도 기본 이름으로 대응표에 둘 수 있습니다.
    if (name!.endsWith('_solid')) names.add(name!.slice(0, -'_solid'.length))
  }
  return names
}

describe('ICON_MAP', () => {
  const names = iconNames()

  it('ICONS.md에서 이름 목록을 읽는다', () => {
    expect(names.size).toBeGreaterThan(1000)
    expect(names.has('search-md')).toBe(true)
  })

  it('모든 키가 ICONS.md에 있는 이름이다', () => {
    const unknown = Object.keys(ICON_MAP).filter((key) => !names.has(key))
    expect(unknown).toEqual([])
  })

  it('모든 값이 정의된 아이콘 컴포넌트다', () => {
    const missing = Object.entries(ICON_MAP)
      .filter(([, component]) => component === undefined || component === null)
      .map(([key]) => key)
    expect(missing).toEqual([])
  })

  it('_solid 이름도 같은 아이콘으로 찾는다', () => {
    expect(resolveIcon('info-circle_solid')).toMatchObject({ solid: true, base: 'info-circle' })
    expect(resolveIcon('없는-이름')).toBeNull()
  })
})
