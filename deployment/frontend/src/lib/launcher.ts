/** 실행 주소에는 작업 ID와 사용자 입력만 담습니다. 토큰·실행 명령·저장소 URL을 넣지 않습니다. */
export type LauncherClient = 'codex' | 'claude'

// Windows 기본 동적 포트 범위 밖에서 설치 확인과 기획 상태 전달에 사용합니다.
export const LAUNCHER_STATUS_PORT = 48731

export function clientName(client: LauncherClient): string {
  return client === 'claude' ? 'Claude Code' : 'Codex'
}

function checkClient(client: LauncherClient): void {
  if (client !== 'codex' && client !== 'claude') throw new Error('사용할 AI 도구를 확인해 주세요.')
}

export function planLaunchUrl(
  idea: string,
  requestId: string,
  saveOnly: boolean,
  client: LauncherClient = 'codex',
  progressPort?: number,
): string {
  checkClient(client)
  if (!idea.trim() || idea.trim().length > 500) throw new Error('앱 설명은 1~500자로 적어 주세요.')
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(requestId)) {
    throw new Error('새 기획을 다시 시작해 주세요.')
  }
  const query = new URLSearchParams({ requestId, idea: idea.trim(), saveOnly: String(saveOnly) })
  if (client === 'claude') query.set('client', client)
  if (progressPort !== undefined) {
    if (
      !Number.isInteger(progressPort) ||
      (progressPort !== LAUNCHER_STATUS_PORT && (progressPort < 49152 || progressPort > 65535))
    )
      throw new Error('진행 상태 연결 포트가 올바르지 않습니다.')
    query.set('progressPort', String(progressPort))
  }
  const url = 'gscode://plan?' + query.toString()
  if (url.length > 6000) throw new Error('앱 설명을 조금 줄여 주세요.')
  return url
}

export function projectLaunchUrl(projectId: number, client: LauncherClient = 'codex'): string {
  checkClient(client)
  if (!Number.isSafeInteger(projectId) || projectId <= 0)
    throw new Error('앱 번호가 올바르지 않아요.')
  return 'gscode://project?projectId=' + projectId + (client === 'claude' ? '&client=claude' : '')
}
