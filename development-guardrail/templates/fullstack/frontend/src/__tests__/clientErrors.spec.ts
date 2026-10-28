import { afterEach, describe, it, expect, vi, type Mock } from 'vitest'

import { createApp, defineComponent } from 'vue'
import {
  type ClientErrorReporter,
  createClientErrorReporter,
  installClientErrorReporting,
  toClientErrorReport,
} from '../lib/clientErrors'

type Send = (body: string) => void

function sentBodies(send: Mock<Send>) {
  return send.mock.calls.map(([body]) => JSON.parse(body))
}

describe('toClientErrorReport', () => {
  it('message는 500자, stack은 4000자로 자른다', () => {
    const error = new Error('가'.repeat(600))
    error.stack = 's'.repeat(5000)

    const report = toClientErrorReport(error, '/orders')

    expect(report.message).toHaveLength(500)
    expect(report.message.startsWith('Error: 가')).toBe(true)
    expect(report.stack).toHaveLength(4000)
    expect(report.page).toBe('/orders')
  })

  it('Error가 아닌 값은 문자열로 바꾸고 stack을 보내지 않는다', () => {
    expect(toClientErrorReport('실패', '/')).toEqual({
      message: '실패',
      stack: undefined,
      page: '/',
    })
  })
})

describe('createClientErrorReporter', () => {
  afterEach(() => {
    vi.unstubAllGlobals()
    window.history.replaceState(null, '', '/')
  })

  it('page에는 쿼리와 해시를 뺀 경로만 보낸다', () => {
    window.history.replaceState(null, '', '/orders?user=kim#details')
    const send = vi.fn<Send>()

    createClientErrorReporter(send)(new Error('실패'))

    expect(sentBodies(send)[0].page).toBe('/orders')
  })

  it('한 번 연 화면에서는 10건까지만 보낸다', () => {
    const send = vi.fn<Send>()
    const report = createClientErrorReporter(send)

    for (let i = 0; i < 15; i += 1) report(new Error(`실패 ${i}`))

    expect(send).toHaveBeenCalledTimes(10)
  })

  it('전송이 실패해도 예외를 밖으로 던지지 않는다', () => {
    const report = createClientErrorReporter(() => {
      throw new Error('전송 실패')
    })

    expect(() => report(new Error('실패'))).not.toThrow()
  })

  it('기본 전송은 sendBeacon으로 /api/client-errors에 보낸다', () => {
    const sendBeacon = vi.fn<typeof navigator.sendBeacon>().mockReturnValue(true)
    vi.stubGlobal('navigator', { sendBeacon })

    createClientErrorReporter()(new Error('실패'))

    expect(sendBeacon).toHaveBeenCalledWith('/api/client-errors', expect.any(String))
    expect(JSON.parse(sendBeacon.mock.calls[0]?.[1] as string).message).toBe('Error: 실패')
  })

  it('sendBeacon이 없거나 예외를 던지면 조용히 넘어간다', () => {
    vi.stubGlobal('navigator', {})
    expect(() => createClientErrorReporter()(new Error('실패'))).not.toThrow()

    vi.stubGlobal('navigator', {
      sendBeacon: () => {
        throw new TypeError('막힘')
      },
    })
    expect(() => createClientErrorReporter()(new Error('실패'))).not.toThrow()
  })
})

describe('installClientErrorReporting', () => {
  let uninstall: (() => void) | undefined

  afterEach(() => {
    uninstall?.()
    vi.restoreAllMocks()
  })

  it('Vue 컴포넌트 오류를 보내고 콘솔에도 남긴다', () => {
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {})
    const error = new Error('컴포넌트 실패')
    const app = createApp(
      defineComponent({
        setup() {
          throw error
        },
        render: () => null,
      }),
    )
    const report = vi.fn<ClientErrorReporter>()
    uninstall = installClientErrorReporting(app, report)

    app.mount(document.createElement('div'))

    expect(report).toHaveBeenCalledWith(error)
    expect(consoleError).toHaveBeenCalledWith(error)
  })

  it('브라우저 전역 오류와 처리되지 않은 Promise 거부를 보낸다', () => {
    const report = vi.fn<ClientErrorReporter>()
    uninstall = installClientErrorReporting(createApp({ render: () => null }), report)
    const error = new Error('전역 실패')

    window.dispatchEvent(new ErrorEvent('error', { error, message: error.message }))
    window.dispatchEvent(Object.assign(new Event('unhandledrejection'), { reason: '거부' }))

    expect(report).toHaveBeenNthCalledWith(1, error)
    expect(report).toHaveBeenNthCalledWith(2, '거부')
  })
})
