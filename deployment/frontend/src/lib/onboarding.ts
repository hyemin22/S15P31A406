import { readonly, ref } from 'vue'

export type OnboardingStatus = 'pending' | 'completed' | 'skipped'
const KEY_PREFIX = 'gscode:onboarding:'
const requestedMember = ref<string | null>(null)
export const onboardingRequest = readonly(requestedMember)
const transientPages = new Map<string, OnboardingStatus>()

function pageKey(memberId: string, pageName: string) {
  return `${KEY_PREFIX}${memberId}:page:${pageName}`
}

export function readOnboardingStatus(memberId: string, pageName?: string): OnboardingStatus | null {
  const key = pageName ? pageKey(memberId, pageName) : KEY_PREFIX + memberId
  try {
    const value = localStorage.getItem(key) ?? transientPages.get(key)
    return value === 'pending' || value === 'completed' || value === 'skipped' ? value : null
  } catch {
    return transientPages.get(key) ?? null
  }
}

function write(memberId: string, status: OnboardingStatus, pageName?: string) {
  const key = pageName ? pageKey(memberId, pageName) : KEY_PREFIX + memberId
  try {
    localStorage.setItem(key, status)
    transientPages.delete(key)
  } catch {
    // 저장소가 제한되어도 로그인과 현재 화면의 안내를 계속 사용할 수 있습니다.
    transientPages.set(key, status)
  }
}

/** 인증한 회원과 신규 가입 신호가 일치할 때만 부릅니다. 기록 없음은 신규 가입의 근거가 아닙니다. */
export function requestNewMemberOnboarding(memberId: string) {
  try {
    localStorage.setItem(`${KEY_PREFIX}${memberId}:registered`, '1')
  } catch {
    // 저장소를 쓸 수 없으면 자동 표시는 생략하고 수동 안내를 계속 제공합니다.
  }
  const status = readOnboardingStatus(memberId)
  if (status === 'completed' || status === 'skipped') return
  write(memberId, 'pending')
  requestedMember.value = memberId
}

export function consumeOnboardingRequest(memberId: string): boolean {
  if (requestedMember.value !== memberId) return false
  requestedMember.value = null
  return true
}

/** 신규 가입을 확인한 계정만, 같은 페이지 종류의 첫 방문에서 자동 안내합니다. */
export async function beginPageOnboarding(
  memberId: string,
  pageName: string,
  isCurrent: () => boolean = () => true,
): Promise<boolean> {
  // 잠금이나 공유 기록을 쓸 수 없으면 자동 표시를 생략하고 헤더의 시작 안내를 사용합니다.
  if (!navigator.locks) return false
  try {
    return await navigator.locks.request(pageKey(memberId, pageName), () => {
      if (!isCurrent() || localStorage.getItem(`${KEY_PREFIX}${memberId}:registered`) !== '1')
        return false
      if (readOnboardingStatus(memberId, pageName) !== null) return false
      // 같은 페이지의 기록 확인·저장을 탭 사이에서도 한 번에 처리합니다.
      localStorage.setItem(pageKey(memberId, pageName), 'pending')
      return true
    })
  } catch {
    return false
  }
}

export function finishOnboarding(
  memberId: string,
  status: 'completed' | 'skipped',
  pageName?: string,
) {
  write(memberId, status)
  if (pageName) write(memberId, status, pageName)
  if (requestedMember.value === memberId) requestedMember.value = null
}

export function clearOnboardingRequest() {
  requestedMember.value = null
  transientPages.clear()
}
