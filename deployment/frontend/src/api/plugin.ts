import { authorizedFetch } from './http'
import type { LauncherClient } from '@/lib/launcher'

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
