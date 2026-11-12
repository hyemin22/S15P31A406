import { afterEach, describe, expect, it, vi } from 'vitest'
vi.mock('../api/http', () => ({
  authorizedFetch: vi.fn<typeof import('../api/http').authorizedFetch>(),
}))
import { authorizedFetch } from '../api/http'
import { downloadInstaller } from '../api/plugin'

afterEach(() => {
  vi.restoreAllMocks()
  vi.resetAllMocks()
  vi.useRealTimers()
  document.querySelectorAll('iframe').forEach((frame) => frame.remove())
})
const token = 'a'.repeat(64) + '.' + 'b'.repeat(43)
function ticket(changes = {}) {
  return {
    data: {
      filename: 'GSCode-Setup-1.0.0.exe',
      sha256: 'a'.repeat(64),
      downloadUrl: '/api/v1/plugins/gscode/installer',
      ticket: token,
      expiresAt: new Date(Date.now() + 120000).toISOString(),
      ...changes,
    },
  }
}
function respond(changes = {}) {
  vi.mocked(authorizedFetch).mockResolvedValue(
    new Response(JSON.stringify(ticket(changes)), {
      headers: { 'Content-Type': 'application/json' },
    }),
  )
}

describe('설치기 전용 단기 다운로드', () => {
  it('사용자 티켓을 포함한 이전 파일명을 거절한다', async () => {
    const filename = `GSCode-Setup-1.1.7--cGF5bG9hZA.${'a'.repeat(43)}.exe`
    respond({ filename })
    vi.spyOn(HTMLFormElement.prototype, 'submit').mockImplementation(() => {})
    await expect(downloadInstaller()).rejects.toThrow('확인하지 못했어요')
    expect(document.querySelector('form')?.action ?? '').not.toContain('cGF5bG9hZA')
  })
  it('인증된 티켓을 받고 Blob 없이 브라우저에 다운로드를 전달한다', async () => {
    respond()
    const blob = vi.spyOn(Response.prototype, 'blob')
    const objectUrl = vi.spyOn(URL, 'createObjectURL')
    const submit = vi.spyOn(HTMLFormElement.prototype, 'submit').mockImplementation(function (
      this: HTMLFormElement,
    ) {
      expect(this.getAttribute('action')).toBe(ticket().data.downloadUrl)
      expect(this.method).toBe('post')
      expect(this.querySelector('input')?.value).toBe(token)
      expect(this.action).not.toContain(token)
      expect(this.target).toBe(document.querySelector('iframe')?.name)
    })
    expect(await downloadInstaller()).toBe('GSCode-Setup-1.0.0.exe')
    expect(authorizedFetch).toHaveBeenCalledExactlyOnceWith(
      '/api/v1/plugins/gscode/download-tickets',
      { method: 'POST' },
      { timeoutMs: 60000, onTiming: expect.any(Function) },
    )
    expect(submit).toHaveBeenCalledOnce()
    expect(blob).not.toHaveBeenCalled()
    expect(objectUrl).not.toHaveBeenCalled()
  })
  it('오류 JSON을 EXE로 저장하지 않고 늦게 도착한 만료 오류를 전달한다', async () => {
    respond()
    const onError = vi.fn<(message: string) => void>()
    vi.spyOn(HTMLFormElement.prototype, 'submit').mockImplementation(() => {})
    await downloadInstaller(onError)
    const frame = document.querySelector('iframe')!
    frame.contentDocument!.body.textContent = JSON.stringify({ error: { code: 'ERR-PLUGIN-03' } })
    frame.dispatchEvent(new Event('load'))
    expect(onError).toHaveBeenCalledWith(expect.stringContaining('다운로드를 다시 눌러'))
    expect(document.querySelector('iframe')).toBeNull()
  })
  it.each([
    { downloadUrl: 'https://evil.example/installer.exe' },
    { downloadUrl: '/api/v1/plugins/gscode/download?format=zip' },
    { downloadUrl: '/api/v1/plugins/gscode/installer?access_token=secret' },
    { downloadUrl: '/api/v1/plugins/gscode/installer?ticket=' + token + '&extra=1' },
    { filename: 'error.json.exe' },
    { sha256: 'invalid' },
    { expiresAt: 'invalid' },
  ])('잘못된 다운로드 권한 정보는 저장하지 않는다: %j', async (changes) => {
    respond(changes)
    const click = vi.spyOn(HTMLFormElement.prototype, 'submit').mockImplementation(() => {})
    await expect(downloadInstaller()).rejects.toThrow('확인하지 못했어요')
    expect(click).not.toHaveBeenCalled()
  })
  it('만료된 티켓은 새 다운로드를 안내한다', async () => {
    respond({ expiresAt: new Date(Date.now() - 1000).toISOString() })
    await expect(downloadInstaller()).rejects.toThrow('만료됐어요')
  })
  it('인증 실패 때 파일 요청을 만들지 않는다', async () => {
    vi.mocked(authorizedFetch).mockRejectedValue(new Error('다시 로그인해 주세요.'))
    const click = vi.spyOn(HTMLFormElement.prototype, 'submit').mockImplementation(() => {})
    await expect(downloadInstaller()).rejects.toThrow('다시 로그인')
    expect(click).not.toHaveBeenCalled()
  })
  it.each(['application/zip', 'text/html', 'application/octet-stream'])(
    '잘못된 준비 응답 %s를 EXE로 바꿔 저장하지 않는다',
    async (contentType) => {
      vi.mocked(authorizedFetch).mockResolvedValue(
        new Response('PK', { headers: { 'Content-Type': contentType } }),
      )
      const click = vi.spyOn(HTMLFormElement.prototype, 'submit').mockImplementation(() => {})
      await expect(downloadInstaller()).rejects.toThrow('다운로드 준비 응답')
      expect(click).not.toHaveBeenCalled()
    },
  )
})
