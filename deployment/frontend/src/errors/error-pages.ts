export const errorPages = {
  400: {
    label: 'INVALID REQUEST',
    title: '요청을 확인해 주세요',
    description: '로그인 요청이 만료되었거나 올바르지 않습니다.',
    hint: '플랫폼으로 돌아가 앱을 다시 열어 주세요.',
    icon: 'request',
  },
  401: {
    label: 'SIGN IN REQUIRED',
    title: '로그인이 필요해요',
    description: '로그인이 만료되었거나 아직 로그인하지 않았습니다.',
    hint: '회사 계정으로 로그인한 뒤 다시 이용해 주세요.',
    icon: 'lock',
  },
  403: {
    label: 'ACCESS RESTRICTED',
    title: '접근 권한이 없어요',
    description: '이 페이지는 접근 권한이 있는 사용자만 볼 수 있습니다.',
    hint: '접근이 필요하다면 담당자에게 문의해 주세요.',
    icon: 'lock',
  },
  404: {
    label: 'PAGE NOT FOUND',
    title: '페이지를 찾을 수 없어요',
    description: '주소가 올바르지 않거나 현재 이용할 수 없는 앱입니다.',
    hint: '주소를 확인하거나 플랫폼에서 다른 앱을 찾아보세요.',
    icon: 'search',
  },
  409: {
    label: 'REQUEST CONFLICT',
    title: '이미 처리된 요청이에요',
    description: '다른 탭에서 로그인 요청을 먼저 처리했을 수 있습니다.',
    hint: '플랫폼으로 돌아가 이용하려는 앱을 다시 열어 주세요.',
    icon: 'request',
  },
  429: {
    label: 'TOO MANY REQUESTS',
    title: '잠시 쉬어갈까요?',
    description: '진행 중인 로그인 요청이 너무 많습니다.',
    hint: '사용하지 않는 로그인 탭을 닫고 잠시 후 다시 시도해 주세요.',
    icon: 'clock',
  },
  500: {
    label: 'SOMETHING WENT WRONG',
    title: '잠시 문제가 생겼어요',
    description: '요청을 처리하는 중 예상하지 못한 문제가 발생했습니다.',
    hint: '잠시 후 다시 시도해 주세요. 문제가 계속되면 관리자에게 문의해 주세요.',
    icon: 'service',
  },
  502: {
    label: 'CONNECTION INTERRUPTED',
    title: '연결이 잠시 끊겼어요',
    description: '앱과 원활하게 연결하지 못했습니다.',
    hint: '잠시 후 다시 접속해 주세요.',
    icon: 'service',
  },
  503: {
    label: 'TEMPORARILY UNAVAILABLE',
    title: '잠시 이용할 수 없어요',
    description: '지금은 서비스에 연결할 수 없습니다.',
    hint: '잠시 후 다시 시도해 주세요. 문제가 계속되면 관리자에게 문의해 주세요.',
    icon: 'service',
  },
  504: {
    label: 'CONNECTION TIMED OUT',
    title: '응답이 조금 늦어지고 있어요',
    description: '서비스가 응답하는 데 예상보다 오래 걸리고 있습니다.',
    hint: '잠시 후 다시 접속해 주세요.',
    icon: 'clock',
  },
} as const

// Gateway에 맞는 경로가 없는 앱 주소(배포 전 앱, 등록되지 않은 주소)의 404 화면입니다. 정적 게이트웨이가 응답합니다.
export const gatewayNotFoundPage = {
  ...errorPages[404],
  title: '존재하지 않거나 아직 접속할 수 없는 페이지예요',
  intro:
    'GSCode는 직원이 AI와 함께 만든 업무 앱을 회사 기준에 맞게 확인하고 배포해 함께 쓰는 사내 앱 플랫폼입니다.',
  description: '주소가 잘못되었거나, 아직 배포되지 않은 앱일 수 있습니다.',
  hint: '앱을 배포하는 중이라면 배포가 끝난 뒤 다시 접속해 주세요. 다른 앱은 플랫폼에서 찾을 수 있습니다.',
} as const

export type ErrorStatus = keyof typeof errorPages

export function errorStatus(value: unknown): ErrorStatus {
  const code = Number(value)
  return Object.prototype.hasOwnProperty.call(errorPages, code) ? (code as ErrorStatus) : 500
}
