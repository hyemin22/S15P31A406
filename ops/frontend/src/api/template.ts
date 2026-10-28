// 표준 템플릿 관리 API. TMPL-04 관리자 목록, TMPL-05 수정(docs/wiki/02-architecture/api-spec.md, S15P31A406-358).
// 배포 플랫폼 백엔드의 API지만 운영 관리 주소의 같은 경로를 Gateway가 배포 플랫폼 백엔드로 보내므로 상대 경로로 부릅니다
// (docs/conventions/api.md §1). 관리자만 부를 수 있습니다(아니면 403).
import { request } from '@/api/client'

export type TemplateStatus = 'ACTIVE' | 'DEPRECATED'

/** 템플릿이 정하는 앱 타입(서버의 TemplateAppTypes). 새 템플릿은 쓰지 않는 지난 타입은 넣지 않습니다. */
export type TemplateAppType = 'STATIC_WEBSITE' | 'FE_BE'

/** 화면에 보일 상태 이름. 선택지 순서도 이 순서입니다. */
export const TEMPLATE_STATUS_LABELS: Record<TemplateStatus, string> = {
  ACTIVE: '지원 중',
  DEPRECATED: '지원 종료',
}

/** 화면에 보일 앱 타입 이름. 대응에 없는 값이면 서버 값을 그대로 보여 줍니다. */
export const TEMPLATE_APP_TYPE_LABELS: Record<TemplateAppType, string> = {
  STATIC_WEBSITE: '정적 앱',
  FE_BE: '프론트 + 백엔드',
}

export interface AdminTemplate {
  templateId: number
  /** gscode.yaml의 type과 같은 이름입니다. 앱 타입이 이름으로 정해져 바꿀 수 없습니다. */
  name: string
  description: string | null
  repoUrl: string
  status: TemplateStatus
  /** 이 템플릿으로 만드는 앱 타입. 대응이 없는 템플릿이면 null이고 새 프로젝트에 쓸 수 없습니다. */
  appType: string | null
  /** 이 템플릿으로 만든 앱 수(폐기된 앱 제외) */
  appCount: number
  updatedAt: string
}

/** 수정 본문. 설명 · 저장소 주소 · 상태를 모두 다시 보냅니다. */
export interface TemplateBody {
  description: string | null
  repoUrl: string
  status: TemplateStatus
}

/** TMPL-04 관리자 템플릿 목록(지원 종료 포함, 등록 순) */
export async function getAdminTemplates(): Promise<AdminTemplate[]> {
  return (await request<{ data: AdminTemplate[] }>('/api/v1/admin/templates')).data
}

/**
 * TMPL-05 템플릿 수정. 저장소 주소가 틀리거나 플랫폼 GitLab에서 읽을 수 없으면 400(error.fields의 repoUrl),
 * 마지막 지원 중 템플릿을 지원 종료하면 ERR-TMPL-02(409)입니다.
 */
export async function updateTemplate(
  templateId: number,
  body: TemplateBody,
): Promise<AdminTemplate> {
  return (
    await request<{ data: AdminTemplate }>(`/api/v1/admin/templates/${templateId}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    })
  ).data
}
