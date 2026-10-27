import { beforeEach, describe, expect, it } from 'vitest'
import { RECENT_APP_LIMIT, useRecentApps } from '@/lib/recentApps'

const KEY = 'gscode:recent-apps:v1:11'
const { recentApps, loadRecentApps, recordVisit, forgetVisit, onStorage } = useRecentApps()

function names() {
  return recentApps.value.map((app) => app.name)
}

beforeEach(() => {
  localStorage.clear()
  loadRecentApps('11')
})

describe('최근 방문 앱', () => {
  it('최근에 연 앱이 맨 앞이고 5개를 넘으면 가장 먼저 들어온 것부터 지운다', () => {
    for (let id = 1; id <= RECENT_APP_LIMIT + 2; id++)
      recordVisit('11', { projectId: id, name: `앱 ${id}`, environment: 'live' })

    expect(names()).toEqual(['앱 7', '앱 6', '앱 5', '앱 4', '앱 3'])
    expect(JSON.parse(localStorage.getItem(KEY)!)).toHaveLength(RECENT_APP_LIMIT)
  })

  it('같은 앱을 다시 열면 맨 앞으로 옮기고, 확인용과 운영은 따로 기억한다', () => {
    recordVisit('11', { projectId: 1, name: '가 앱', environment: 'live' })
    recordVisit('11', { projectId: 2, name: '나 앱', environment: 'live' })
    recordVisit('11', { projectId: 1, name: '가 앱', environment: 'preview' })
    recordVisit('11', { projectId: 1, name: '가 앱(새 이름)', environment: 'live' })

    expect(recentApps.value.map((app) => `${app.name}:${app.environment}`)).toEqual([
      '가 앱(새 이름):live',
      '가 앱:preview',
      '나 앱:live',
    ])
  })

  it('계정마다 따로 저장하고 다른 계정의 기록을 보여 주지 않는다', () => {
    recordVisit('11', { projectId: 1, name: '내 앱', environment: 'live' })
    loadRecentApps('22')
    expect(names()).toEqual([])
    recordVisit('22', { projectId: 2, name: '남의 앱', environment: 'live' })
    loadRecentApps('11')
    expect(names()).toEqual(['내 앱'])
    loadRecentApps(null)
    expect(names()).toEqual([])
  })

  it('깨진 저장값은 조용히 지우고, 형식이 틀린 항목과 중복은 빼고 읽는다', () => {
    localStorage.setItem(KEY, '{not json')
    loadRecentApps('11')
    expect(names()).toEqual([])
    expect(localStorage.getItem(KEY)).toBeNull()

    localStorage.setItem(KEY, JSON.stringify({ projectId: 1 }))
    loadRecentApps('11')
    expect(names()).toEqual([])

    localStorage.setItem(
      KEY,
      JSON.stringify([
        { projectId: 1, name: '정상', environment: 'live', visitedAt: 1 },
        { projectId: 1, name: '중복', environment: 'live', visitedAt: 2 },
        { projectId: -1, name: '음수', environment: 'live', visitedAt: 1 },
        { projectId: 3, name: '', environment: 'live', visitedAt: 1 },
        { projectId: 4, name: '환경', environment: 'prod', visitedAt: 1 },
        { projectId: 5, name: '<script>', environment: 'preview', visitedAt: 1, token: 'x' },
        null,
      ]),
    )
    loadRecentApps('11')
    expect(names()).toEqual(['정상', '<script>'])
    expect(JSON.parse(localStorage.getItem(KEY)!)).toEqual([
      { projectId: 1, name: '정상', environment: 'live', visitedAt: 1 },
      { projectId: 5, name: '<script>', environment: 'preview', visitedAt: 1 },
    ])
  })

  it('더 이상 열 수 없는 앱은 기록에서 뺀다', () => {
    recordVisit('11', { projectId: 1, name: '가 앱', environment: 'live' })
    recordVisit('11', { projectId: 1, name: '가 앱', environment: 'preview' })
    forgetVisit('11', 1, 'preview')
    expect(recentApps.value.map((app) => app.environment)).toEqual(['live'])
    forgetVisit('11', 1, 'live')
    expect(names()).toEqual([])
    expect(localStorage.getItem(KEY)).toBeNull()
  })

  it('다른 탭에서 바꾼 기록을 따라간다', () => {
    localStorage.setItem(
      KEY,
      JSON.stringify([{ projectId: 9, name: '다른 탭', environment: 'live', visitedAt: 1 }]),
    )
    onStorage(new StorageEvent('storage', { key: 'gscode:recent-apps:v1:22' }))
    expect(names()).toEqual([])
    onStorage(new StorageEvent('storage', { key: KEY }))
    expect(names()).toEqual(['다른 탭'])
  })
})
