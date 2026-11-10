import { vi } from 'vitest'

/** 같은 이름의 요청만 직렬화해 브라우저의 탭 간 잠금을 재현합니다. */
export function stubWebLocks() {
  const original = Object.getOwnPropertyDescriptor(navigator, 'locks')
  const tails = new Map<string, Promise<void>>()
  const request = vi.fn<(name: string, action: () => unknown) => Promise<unknown>>(
    async (name, action) => {
      const previous = tails.get(name) ?? Promise.resolve()
      let release!: () => void
      const tail = new Promise<void>((resolve) => {
        release = resolve
      })
      tails.set(name, tail)
      await previous
      try {
        return await action()
      } finally {
        release()
        if (tails.get(name) === tail) tails.delete(name)
      }
    },
  )
  Object.defineProperty(navigator, 'locks', { configurable: true, value: { request } })
  return {
    request,
    restore() {
      if (original) Object.defineProperty(navigator, 'locks', original)
      else Reflect.deleteProperty(navigator, 'locks')
    },
  }
}
