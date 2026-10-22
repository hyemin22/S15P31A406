// AI 도구(Codex · Claude Code) MCP 연결. 연결 정보는 인증 서버가 가지고 있으므로 인증 서버 API를 부릅니다(ADR 0020).
import { authorizedFetch } from './http'

/** 도구 종류. 도구가 등록할 때 스스로 적은 이름으로 정하므로 실제 도구인지는 보장하지 않습니다. 목록에 없으면 ETC입니다. */
export type AiTool = 'CODEX' | 'CLAUDE_CODE' | 'ETC'

export const AI_TOOL_LABELS: Record<AiTool, string> = {
  CODEX: 'Codex',
  CLAUDE_CODE: 'Claude Code',
  ETC: '기타 도구',
}

/** 연결된 AI 도구 하나. 연결 해제 전까지 도구가 스스로 토큰을 갱신합니다. */
export interface AiConnection {
  connectionId: string
  tool: AiTool
  /** 에이전트 식별자(OAuth client_id). 도구가 PC에 저장해 다시 씁니다. */
  clientId: string
  connectedAt: string
  /** 마지막으로 토큰을 갱신한 일시 */
  lastUsedAt: string
  /** 이때까지 쓰지 않으면 연결이 정리됩니다. */
  expiresAt: string
}

/** 동의 화면에 보일 도구 등록 정보. 이름은 도구가 등록할 때 스스로 적은 값입니다. */
export interface AiClient {
  clientId: string
  clientName: string
  tool: AiTool
  redirectUris: string[]
}

export function authOrigin(): string {
  const url = new URL(import.meta.env.VITE_AUTH_BASE_URL)
  if (url.protocol !== 'https:' || url.username || url.password)
    throw new Error('인증 서버 설정을 확인해 주세요.')
  return url.origin
}

export async function listAiConnections(signal?: AbortSignal): Promise<AiConnection[]> {
  const response = await authorizedFetch(`${authOrigin()}/api/v1/users/me/ai-connections`, {
    signal,
  })
  return (await response.json()).data
}

export async function disconnectAiConnection(connectionId: string): Promise<void> {
  await authorizedFetch(
    `${authOrigin()}/api/v1/users/me/ai-connections/${encodeURIComponent(connectionId)}`,
    { method: 'DELETE' },
  )
}

export async function getAiClient(clientId: string, signal?: AbortSignal): Promise<AiClient> {
  const response = await authorizedFetch(
    `${authOrigin()}/api/v1/oauth/clients/${encodeURIComponent(clientId)}`,
    { signal },
  )
  return (await response.json()).data
}
