import { authorizedFetch } from './http'
import type { LauncherClient } from '@/lib/launcher'

/** 공통 설치기는 ZIP 응답을 EXE로 저장하지 않습니다. 이전 서버는 기존 설치 안내로 연결합니다. */
export async function downloadInstaller(): Promise<string> {
  const response = await authorizedFetch('/api/v1/plugins/gscode/download?format=exe')
  const contentType = response.headers.get('Content-Type')?.split(';')[0]?.trim().toLowerCase()
  if (contentType === 'application/zip') {
    throw new Error(
      '현재 서버는 ZIP 설치 파일을 제공하고 있어요. 아래 직접 설치 안내를 이용해 주세요.',
    )
  }
  if (
    !contentType ||
    ![
      'application/vnd.microsoft.portable-executable',
      'application/x-msdownload',
      'application/octet-stream',
    ].includes(contentType)
  ) {
    throw new Error('설치 파일을 받지 못했어요. 잠시 후 다시 시도해 주세요.')
  }
  const blob = await response.blob()
  const signature = new Uint8Array(await blob.slice(0, 2).arrayBuffer())
  if (signature[0] !== 0x4d || signature[1] !== 0x5a) {
    throw new Error('설치 파일 형식을 확인하지 못했어요. 잠시 후 다시 시도해 주세요.')
  }
  const disposition = response.headers.get('Content-Disposition') ?? ''
  const filename =
    /^attachment; filename="(GSCode-Setup-\d+\.\d+\.\d+\.exe)"$/i.exec(disposition)?.[1] ??
    'GSCode-Setup.exe'
  const url = URL.createObjectURL(blob)
  try {
    const link = document.createElement('a')
    link.href = url
    link.download = filename
    document.body.append(link)
    link.click()
    link.remove()
  } finally {
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  }
  return filename
}

/** GUIDE-05는 로그인한 사용자가 설치 파일을 받는 바이너리 API입니다. */
export async function downloadStarter(
  client: LauncherClient = 'codex',
  includeDocker = false,
): Promise<void> {
  if (client !== 'codex' && client !== 'claude') throw new Error('사용할 AI 도구를 확인해 주세요.')
  const query = new URLSearchParams({ client, includeDocker: String(includeDocker) })
  const response = await authorizedFetch('/api/v1/plugins/gscode/download?' + query.toString())
  if (!response.headers.get('Content-Type')?.includes('application/zip')) {
    throw new Error('설치 파일을 받지 못했어요. 잠시 후 다시 시도해 주세요.')
  }
  const blob = await response.blob()
  const url = URL.createObjectURL(blob)
  try {
    const link = document.createElement('a')
    link.href = url
    const checksum = response.headers.get('X-Content-SHA256') ?? ''
    const prefix = `GSCode-Start-${client === 'claude' ? 'Claude' : 'Codex'}-Windows-`
    link.download = /^[a-f0-9]{64}$/i.test(checksum)
      ? prefix + checksum.slice(0, 8).toLowerCase() + '.zip'
      : prefix + 'latest.zip'
    document.body.append(link)
    link.click()
    link.remove()
  } finally {
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  }
}
