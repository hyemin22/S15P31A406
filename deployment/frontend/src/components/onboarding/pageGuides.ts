export interface GuideStep {
  target: string
  title: string
  text: string
}

const PAGE_GUIDES: Record<string, GuideStep[]> = {
  'app-store': [
    {
      target: '[data-onboarding="store"] h1',
      title: '필요한 앱을 먼저 찾아보세요',
      text: '앱 스토어에서 사내에 공개된 앱을 찾아 바로 사용할 수 있어요. 만들려는 앱과 비슷한 앱이 있는지도 먼저 살펴보세요.',
    },
    {
      target: '[data-onboarding="store-search"]',
      title: '앱을 검색하고 분류로 좁혀보세요',
      text: '앱 이름이나 설명으로 검색할 수 있어요. 분류를 고르거나 이름순 · 최신순으로 정렬해 필요한 앱을 찾아보세요.',
    },
    {
      target:
        '[data-onboarding="store-results"] .app-store__card, [data-onboarding="store-results"] .app-store__empty',
      title: '앱을 살펴보고 열어보세요',
      text: '앱 카드의 상세에서 소개를 확인하고, 열기로 앱을 사용할 수 있어요. 자주 쓰는 앱은 별표를 눌러 즐겨찾기에 더하세요.',
    },
  ],
  dashboard: [
    {
      target: '[data-onboarding="dashboard"] h1',
      title: '내 앱은 여기서 관리해요',
      text: '앱 만들기에서 내가 담당한 앱의 진행 상황과 다음에 할 일을 확인해요. 새 앱을 만들거나 기존 앱을 고칠 때 이 화면을 이용하세요.',
    },
    {
      target: '[data-onboarding="create"]',
      title: '아이디어를 AI와 함께 앱으로',
      text: '새 앱 만들기를 누르면 GSCode 설치와 기획 시작을 안내해요. Codex · Claude Code와 기획을 정리하고, 프로젝트 생성에 동의하면 프로젝트와 저장소가 만들어져요.',
    },
    {
      target: '[data-onboarding="dashboard-projects"] h3',
      title: '확인한 뒤 공개를 요청하세요',
      text: '내 앱에서 확인용 배포를 진행하고 화면을 검토해요. 공개 요청을 보내 승인받으면 사내에 공개돼요. 앱별 진행 상황과 다음 할 일도 이곳에서 확인하세요.',
    },
  ],
  'inquiry-list': [
    {
      target: '[data-onboarding="inquiries"] h1',
      title: '해결하기 어려운 문제를 문의하세요',
      text: 'AI로 해결하기 어려운 오류나 정책 질문을 관리자에게 전달하는 곳이에요. 먼저 비슷한 문의와 답변이 있는지 살펴보세요.',
    },
    {
      target: '[data-onboarding="inquiry-filters"]',
      title: '필요한 문의를 찾아보세요',
      text: '검색어 · 카테고리 · 문의 유형 · 상태로 목록을 좁힐 수 있어요. 내 문의를 고르면 내가 올린 문의의 처리 상황을 확인할 수 있어요.',
    },
    {
      target: '[data-onboarding="inquiry-create"]',
      title: '새 문의를 작성하세요',
      text: '문의 쓰기에서 문제 상황과 필요한 내용을 적어 접수해요. 접수한 문의를 열어 답변과 처리 상태를 확인할 수 있어요.',
    },
  ],
  'ai-connections': [
    {
      target: '[data-onboarding="ai-connections"] h1',
      title: 'AI 도구 연결을 확인해요',
      text: 'Codex · Claude Code가 처음 플랫폼 기능을 사용할 때 브라우저에서 연결에 동의해요. 토큰은 도구가 보관하고 갱신하므로 직접 복사할 필요가 없어요.',
    },
    {
      target: '[data-onboarding="connection-list"] h3',
      title: '쓰지 않는 연결은 해제하세요',
      text: '연결된 도구의 마지막 사용 시각과 정리 예정일을 확인할 수 있어요. 쓰지 않는 도구는 연결 해제로 끊을 수 있어요.',
    },
  ],
  'approval-list': [
    {
      target: '[data-onboarding="approvals"] h1',
      title: '공개 요청을 검토해요',
      text: '배포 승인에서 대기 중인 공개 요청을 확인해요. 검토를 눌러 요청 내용과 검사 결과를 살펴보고 승인하거나 보완을 요청할 수 있어요.',
    },
    {
      target: '[data-onboarding="approval-tabs"] [role="tablist"]',
      title: '대기 중인 요청과 처리 결과를 구분해요',
      text: '대기 탭에서 검토할 요청을 찾고, 처리 완료 탭에서 이전 처리 결과를 확인해요. 본인이 요청한 공개 요청은 직접 승인할 수 없어요.',
    },
  ],
}

const DETAIL_GUIDES: Record<string, { title: string; text: string }> = {
  'app-detail': {
    title: '앱 정보를 확인하세요',
    text: '앱의 소개 · 담당자 · 서비스 주소를 확인하는 화면이에요. 내가 담당한 앱이면 관리 영역에서 수정과 배포 작업을 이어갈 수 있어요.',
  },
  'app-viewer': {
    title: '앱을 사용해 보세요',
    text: '포털 안에서 앱을 사용하는 화면이에요. 앱 정보로 소개를 확인하고, 새로고침하거나 새 탭에서 열 수 있어요.',
  },
  'project-repository': {
    title: '저장소와 개발 시작을 확인하세요',
    text: '이 앱의 저장소와 개발 시작 방법을 확인하는 화면이에요. 안내에 따라 AI 도구에서 앱 개발을 이어가세요.',
  },
  'dev-deploy': {
    title: '확인용 배포를 진행하세요',
    text: '이 앱의 확인용 배포를 요청하고 진행 상황을 확인해요. 배포가 끝나면 확인용 주소에서 실제 화면을 검토하세요.',
  },
  'publish-request': {
    title: '공개할 내용을 확인하세요',
    text: '변경 내용과 사용 데이터를 확인하고 공개 요청을 제출하는 화면이에요. 확인용 화면을 먼저 검토한 뒤 요청하세요.',
  },
  'publish-request-status': {
    title: '요청의 처리 상황을 확인하세요',
    text: '공개 요청의 진행 상황과 승인자의 의견을 확인해요. 보완 요청이 있으면 의견에 따라 앱을 고치고 다시 요청하세요.',
  },
  'project-transfer': {
    title: '이관할 앱 정보를 확인하세요',
    text: '이관할 프로젝트의 정보를 입력하는 화면이에요. 화면에 표시된 데이터 처리 안내를 확인한 뒤 진행하세요.',
  },
  'approval-review': {
    title: '요청 내용과 검사 결과를 검토하세요',
    text: '공개 요청 내용과 검사 결과를 확인해요. 검토 후 승인하거나, 고쳐야 할 내용을 적어 보완을 요청할 수 있어요.',
  },
  'inquiry-new': {
    title: '문제 상황을 자세히 적어주세요',
    text: '문의 유형과 관련 앱을 고르고 문제 상황을 적어 접수해요. 화면에서 안내하는 첨부 기능으로 필요한 자료를 함께 올릴 수 있어요.',
  },
  'inquiry-edit': {
    title: '문의 내용을 고쳐주세요',
    text: '내가 올린 문의의 내용을 수정하는 화면이에요. 변경할 내용을 확인한 뒤 저장하세요.',
  },
  'inquiry-detail': {
    title: '답변과 처리 상태를 확인하세요',
    text: '접수한 문의의 내용과 관리자 답변을 확인해요. 내가 올린 진행 중인 문의에는 답글로 추가 설명을 전달할 수 있어요.',
  },
  account: {
    title: '내 정보를 확인하세요',
    text: '로그인한 계정의 이름 · 부서 · 역할을 확인하는 화면이에요. 사용자 정보는 회사 로그인 정보와 연동돼요.',
  },
  notifications: {
    title: '내 알림을 확인하세요',
    text: '나에게 도착한 알림과 읽지 않은 알림을 확인해요. 알림에 연결된 화면에서 자세한 내용을 살펴볼 수 있어요.',
  },
}

export function pageGuide(routeName: unknown, pageTitle: unknown): GuideStep[] {
  const name = typeof routeName === 'string' ? routeName : ''
  if (PAGE_GUIDES[name]) return PAGE_GUIDES[name]
  const detail = DETAIL_GUIDES[name]
  if (detail) return [{ target: '.app-main h1', ...detail }]
  return [
    {
      target: '.app-main h1',
      title: typeof pageTitle === 'string' ? pageTitle : '시작 안내',
      text: '왼쪽 메뉴에서 앱 스토어 · 앱 만들기 · 문의하기 · AI 도구 연결을 선택할 수 있어요. 각 화면에서 상단 시작 안내를 눌러 사용 방법을 확인하세요.',
    },
  ]
}
