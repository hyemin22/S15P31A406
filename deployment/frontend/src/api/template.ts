// 표준 템플릿(TMPL-01 목록) API. 백엔드가 구현되어 있어 바로 호출합니다.

import type { AppType } from './project'
import { get } from './http'

export interface Template {
  templateId: number
  /** 템플릿 형태. gscode.yaml의 type과 같은 값(frontend, fullstack)입니다. */
  name: string
  description: string | null
}

// 템플릿마다 배포 방식이 정해져 있습니다. Jenkins 검사(infra/jenkins/ci/verify.sh)가 앱 타입과 gscode.yaml의 type을 이 짝으로 맞춰 봅니다.
const TEMPLATE_APP_TYPES: Record<string, AppType> = {
  frontend: 'STATIC_WEBSITE',
  fullstack: 'FE_BE',
}

/** 프로젝트 등록 때 보낼 앱 타입. 모르는 템플릿이면 null이라 등록할 수 없습니다. */
export function templateAppType(template: Template): AppType | null {
  return TEMPLATE_APP_TYPES[template.name] ?? null
}

/** TMPL-01 템플릿 목록(지원 중인 템플릿만, 등록 순) */
export function listTemplates(): Promise<Template[]> {
  return get<Template[]>('/templates')
}
