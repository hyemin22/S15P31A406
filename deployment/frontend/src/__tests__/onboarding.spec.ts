import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  clearOnboardingRequest,
  beginPageOnboarding,
  consumeOnboardingRequest,
  finishOnboarding,
  onboardingRequest,
  readOnboardingStatus,
  requestNewMemberOnboarding,
} from '@/lib/onboarding'
import { stubWebLocks } from './helpers/webLocks'

let locks: ReturnType<typeof stubWebLocks>

beforeEach(() => {
  localStorage.clear()
  clearOnboardingRequest()
  locks = stubWebLocks()
})
afterEach(() => {
  locks.restore()
  vi.restoreAllMocks()
})

describe('회원별 온보딩 기록', () => {
  it('신규 회원은 각 페이지의 첫 방문에서만 자동 안내를 시작한다', async () => {
    requestNewMemberOnboarding('11')
    expect(await beginPageOnboarding('11', 'app-store')).toBe(true)
    expect(await beginPageOnboarding('11', 'app-store')).toBe(false)
    finishOnboarding('11', 'completed', 'app-store')
    expect(await beginPageOnboarding('11', 'dashboard')).toBe(true)
    finishOnboarding('11', 'skipped', 'dashboard')
    expect(await beginPageOnboarding('11', 'inquiry-list')).toBe(true)
    expect(readOnboardingStatus('11', 'app-store')).toBe('completed')
    expect(readOnboardingStatus('11', 'dashboard')).toBe('skipped')
    expect(readOnboardingStatus('11', 'inquiry-list')).toBe('pending')
    expect(await beginPageOnboarding('22', 'app-store')).toBe(false)
  })

  it('재로그인에도 본 페이지를 반복하지 않고 아직 안 본 페이지는 안내한다', async () => {
    requestNewMemberOnboarding('11')
    expect(await beginPageOnboarding('11', 'app-store')).toBe(true)
    clearOnboardingRequest()
    expect(await beginPageOnboarding('11', 'app-store')).toBe(false)
    expect(await beginPageOnboarding('11', 'ai-connections')).toBe(true)
  })

  it('기존 회원이 수동으로 안내를 열어도 신규 회원 자동 안내 대상이 되지 않는다', async () => {
    finishOnboarding('11', 'completed', 'app-store')
    expect(await beginPageOnboarding('11', 'dashboard')).toBe(false)
    expect(await beginPageOnboarding('11', 'inquiry-list')).toBe(false)
  })

  it('기록이 없어도 자동 요청하지 않고 신규 가입 신호로만 대기 상태를 만든다', () => {
    expect(readOnboardingStatus('11')).toBeNull()
    expect(consumeOnboardingRequest('11')).toBe(false)
    requestNewMemberOnboarding('11')
    expect(readOnboardingStatus('11')).toBe('pending')
    expect(consumeOnboardingRequest('22')).toBe(false)
    expect(consumeOnboardingRequest('11')).toBe(true)
    expect(consumeOnboardingRequest('11')).toBe(false)
  })

  it.each(['completed', 'skipped'] as const)(
    '%s는 재로그인과 중복 콜백에서 유지하고 다른 계정과 분리한다',
    (status) => {
      requestNewMemberOnboarding('11')
      finishOnboarding('11', status)
      requestNewMemberOnboarding('11')
      expect(onboardingRequest.value).toBeNull()
      requestNewMemberOnboarding('22')
      expect(readOnboardingStatus('11')).toBe(status)
      expect(readOnboardingStatus('22')).toBe('pending')
    },
  )

  it('사이트 데이터를 지워도 신규 신호 없이 자동으로 시작하지 않는다', async () => {
    requestNewMemberOnboarding('11')
    finishOnboarding('11', 'completed')
    localStorage.clear()
    expect(readOnboardingStatus('11')).toBeNull()
    expect(consumeOnboardingRequest('11')).toBe(false)
    expect(await beginPageOnboarding('11', 'dashboard')).toBe(false)
  })

  it('표시 기록을 공유할 수 없으면 자동 안내를 생략한다', async () => {
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('quota')
    })
    requestNewMemberOnboarding('11')
    expect(await beginPageOnboarding('11', 'app-store')).toBe(false)
    expect(await beginPageOnboarding('11', 'dashboard')).toBe(false)
  })

  it('저장소가 차단되면 자동 안내를 생략하고 수동 완료 처리를 계속 제공한다', async () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new Error('blocked')
    })
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('blocked')
    })
    expect(() => requestNewMemberOnboarding('11')).not.toThrow()
    expect(consumeOnboardingRequest('11')).toBe(true)
    expect(await beginPageOnboarding('11', 'app-store')).toBe(false)
    expect(await beginPageOnboarding('11', 'dashboard')).toBe(false)
    expect(() => finishOnboarding('11', 'completed', 'app-store')).not.toThrow()
  })

  it('여러 탭이 동시에 같은 페이지를 시작해도 한 탭만 표시한다', async () => {
    requestNewMemberOnboarding('11')
    const started = await Promise.all(
      Array.from({ length: 8 }, () => beginPageOnboarding('11', 'app-store')),
    )
    expect(started.filter(Boolean)).toHaveLength(1)
    expect(readOnboardingStatus('11', 'app-store')).toBe('pending')
    expect(await beginPageOnboarding('11', 'dashboard')).toBe(true)
  })

  it('잠금을 기다리는 동안 페이지를 떠나면 기록하거나 표시하지 않는다', async () => {
    requestNewMemberOnboarding('11')
    let release!: () => void
    const gate = navigator.locks.request(
      'gscode:onboarding:11:page:app-store',
      () =>
        new Promise<void>((resolve) => {
          release = resolve
        }),
    )
    await Promise.resolve()
    let current = true
    const started = beginPageOnboarding('11', 'app-store', () => current)
    current = false
    release()
    await gate
    expect(await started).toBe(false)
    expect(readOnboardingStatus('11', 'app-store')).toBeNull()
    expect(await beginPageOnboarding('11', 'app-store')).toBe(true)
  })

  it('Web Locks가 없거나 잠금 요청이 실패해도 로그인 흐름을 방해하지 않는다', async () => {
    requestNewMemberOnboarding('11')
    locks.request.mockRejectedValueOnce(new Error('unavailable'))
    expect(await beginPageOnboarding('11', 'app-store')).toBe(false)
    Object.defineProperty(navigator, 'locks', { configurable: true, value: undefined })
    expect(await beginPageOnboarding('11', 'app-store')).toBe(false)
    expect(readOnboardingStatus('11', 'app-store')).toBeNull()
  })
})
