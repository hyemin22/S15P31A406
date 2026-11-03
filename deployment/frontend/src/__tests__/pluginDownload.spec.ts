import { afterEach, describe, expect, it, vi } from 'vitest'
vi.mock('../api/http', () => ({ authorizedFetch: vi.fn<typeof fetch>() }))
import { authorizedFetch } from '../api/http'
import { downloadInstaller, downloadStarter } from '../api/plugin'
afterEach(() => {
  vi.restoreAllMocks()
  vi.resetAllMocks()
  vi.useRealTimers()
})
describe('공통 NSIS 설치 파일 다운로드', () => {
  it.each([
    'application/vnd.microsoft.portable-executable',
    'application/x-msdownload',
    'application/octet-stream',
  ])('%s 응답의 실행 파일을 공통 이름으로 받고 임시 URL을 정리한다', async (contentType) => {
    vi.useFakeTimers()
    vi.mocked(authorizedFetch).mockResolvedValue(
      new Response(new Uint8Array([0x4d, 0x5a]), {
        headers: {
          'Content-Type': contentType,
          'Content-Disposition': 'attachment; filename="GSCode-Setup-1.0.0.exe"',
          'X-Content-SHA256': 'a'.repeat(64),
        },
      }),
    )
    vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:gscode-installer')
    const revoke = vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {})
    const filenames: string[] = []
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
      this: HTMLAnchorElement,
    ) {
      filenames.push(this.download)
    })
    expect(await downloadInstaller()).toBe('GSCode-Setup-1.0.0.exe')
    expect(authorizedFetch).toHaveBeenCalledExactlyOnceWith(
      '/api/v1/plugins/gscode/download?format=exe',
    )
    expect(filenames).toEqual(['GSCode-Setup-1.0.0.exe'])
    vi.advanceTimersByTime(1000)
    expect(revoke).toHaveBeenCalledWith('blob:gscode-installer')
  })
  it('기존 서버의 ZIP을 EXE로 바꿔 저장하지 않는다', async () => {
    vi.mocked(authorizedFetch).mockResolvedValue(
      new Response(new Uint8Array([0x50, 0x4b]), {
        headers: { 'Content-Type': 'application/zip' },
      }),
    )
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    await expect(downloadInstaller()).rejects.toThrow(
      '현재 서버는 ZIP 설치 파일을 제공하고 있어요.',
    )
    expect(click).not.toHaveBeenCalled()
  })
  it.each([
    ['text/html', '<html>login</html>', '설치 파일을 받지 못했어요. 잠시 후 다시 시도해 주세요.'],
    ['application/octet-stream', 'PK', '설치 파일 형식을 확인하지 못했어요. 잠시 후 다시 시도해 주세요.'],
    ['application/x-msdownload', '', '설치 파일 형식을 확인하지 못했어요. 잠시 후 다시 시도해 주세요.'],
  ])('잘못된 설치 파일(%s)은 저장하지 않는다', async (contentType, body, message) => {
    vi.mocked(authorizedFetch).mockResolvedValue(
      new Response(body, { headers: { 'Content-Type': contentType } }),
    )
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    await expect(downloadInstaller()).rejects.toThrow(message)
    expect(click).not.toHaveBeenCalled()
  })
})
describe('시작 도우미 다운로드', () => {
  it('인증된 ZIP 응답만 파일로 내려받고 임시 URL을 정리한다', async () => {
    vi.useFakeTimers()
    vi.mocked(authorizedFetch).mockResolvedValue(
      new Response(new Uint8Array([80, 75]), { headers: { 'Content-Type': 'application/zip' } }),
    )
    const create = vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:gscode-download')
    const revoke = vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {})
    let filename = ''
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
      this: HTMLAnchorElement,
    ) {
      filename = this.download
    })
    await downloadStarter()
    expect(authorizedFetch).toHaveBeenCalledWith(
      '/api/v1/plugins/gscode/download?client=codex&includeDocker=false',
    )
    expect(create).toHaveBeenCalledOnce()
    expect(filename).toBe('GSCode-Start-Codex-Windows-latest.zip')
    vi.advanceTimersByTime(1000)
    expect(revoke).toHaveBeenCalledWith('blob:gscode-download')
  })
  it('설치 파일이 바뀌면 다른 파일명으로 저장해 이전 압축 폴더와 구분한다', async () => {
    vi.useFakeTimers()
    vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:gscode-download')
    vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {})
    const filenames: string[] = []
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
      this: HTMLAnchorElement,
    ) {
      filenames.push(this.download)
    })
    for (const checksum of ['a'.repeat(64), 'b'.repeat(64)]) {
      vi.mocked(authorizedFetch).mockResolvedValue(
        new Response(new Uint8Array([80, 75]), {
          headers: { 'Content-Type': 'application/zip', 'X-Content-SHA256': checksum },
        }),
      )
      await downloadStarter()
    }
    expect(filenames).toEqual([
      'GSCode-Start-Codex-Windows-aaaaaaaa.zip',
      'GSCode-Start-Codex-Windows-bbbbbbbb.zip',
    ])
  })
  it('Claude는 별도 주소·파일명을 사용하고 Docker 선택을 전달한다', async () => {
    vi.mocked(authorizedFetch).mockResolvedValue(
      new Response(new Uint8Array([80, 75]), { headers: { 'Content-Type': 'application/zip' } }),
    )
    vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:gscode-download')
    let filename = ''
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
      this: HTMLAnchorElement,
    ) {
      filename = this.download
    })
    await downloadStarter('claude', true)
    expect(authorizedFetch).toHaveBeenCalledWith(
      '/api/v1/plugins/gscode/download?client=claude&includeDocker=true',
    )
    expect(filename).toBe('GSCode-Start-Claude-Windows-latest.zip')
  })
  it('잘못된 HTML 응답이나 인증 실패는 다운로드 완료로 처리하지 않는다', async () => {
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    vi.mocked(authorizedFetch).mockResolvedValue(
      new Response('<html>not a ZIP</html>', { headers: { 'Content-Type': 'text/html' } }),
    )
    await expect(downloadStarter()).rejects.toThrow('설치 파일을 받지 못했어요.')
    vi.mocked(authorizedFetch).mockRejectedValue(new Error('unauthorized'))
    await expect(downloadStarter()).rejects.toThrow('unauthorized')
    expect(click).not.toHaveBeenCalled()
  })
})
