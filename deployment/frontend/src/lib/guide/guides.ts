// 포털 가이드(GUIDE-01, S15P31A406-39). 사용 매뉴얼의 내용을 할 일 단위로 나눈 가이드 문서입니다.
// 캡처 위 표시(marks)의 좌표는 이미지 크기에 대한 백분율이고, n은 같은 구역 steps의 n과 짝입니다.
// steps에서 n이 없는 단계는 화면에 표시가 없는 일(다른 화면에서 하는 일 · AI가 하는 일)이라 숫자 대신 점을 붙입니다.
// 캡처의 이름 · 사번 · 이메일 · AWS 계정 번호는 예시 값으로 바꾼 것입니다.

export type GuideRole = 'all' | 'maker' | 'approver' | 'admin'
export type GuideMarkPosition = 'left' | 'right' | 'below' | 'in'

export interface GuideMark {
  n: number
  x: number
  y: number
  w: number
  h: number
  /** 번호를 테두리의 어느 쪽에 붙일지 */
  pos: GuideMarkPosition
}

export interface GuideShot {
  /** src/assets/guide/ 안의 파일 이름 */
  image: string
  alt: string
  width: number
  height: number
  marks: GuideMark[]
}

export interface GuideStep {
  text: string
  /** 캡처 위 표시 번호. 없으면 화면에 표시가 없는 단계입니다. */
  n?: number
}

export interface GuideTerm {
  term: string
  desc: string
}

/** 다른 가이드(slug)나 같은 가이드의 구역(anchor)으로 가는 링크 */
export interface GuideLink {
  label: string
  slug?: string
  anchor?: string
}

export interface GuideChoice {
  title: string
  body: string
  link: GuideLink
}

export interface GuideSection {
  title?: string
  body?: string
  /** AI 도구에 그대로 보낼 문구 */
  prompt?: string
  shot?: GuideShot
  steps?: GuideStep[]
  /** 차례로 지나가는 단계 이름 */
  stages?: string[]
  terms?: GuideTerm[]
  checklist?: string[]
  choices?: GuideChoice[]
  tip?: string
  tipLink?: GuideLink
}

export interface GuideBefore {
  text: string
  slug?: string
}

export interface GuideTrouble {
  q: string
  a: string
  link?: GuideLink
}

export interface Guide {
  slug: string
  title: string
  chapter: string
  roles: GuideRole[]
  /** 화면 위치(메뉴 경로) */
  menu: string
  lead: string
  before?: GuideBefore[]
  sections: GuideSection[]
  tip?: string
  /** 되돌릴 수 없는 일을 알리는 주의 문장 */
  warning?: string
  /** AI 도구에 말해서 같은 일을 하는 방법 */
  ai?: { prompt: string; body: string }
  trouble?: GuideTrouble[]
}

export const GUIDE_ROLES: { value: GuideRole; text: string }[] = [
  { value: 'all', text: '모든 직원' },
  { value: 'maker', text: '현업자' },
  { value: 'approver', text: '승인자' },
  { value: 'admin', text: '관리자' },
]

export const GUIDE_ROLE_LABELS: Record<GuideRole, string> = {
  all: '모든 직원',
  maker: '현업자',
  approver: '승인자',
  admin: '관리자',
}

export const GUIDES: Guide[] = [
  {
    slug: 'gscode-overview',
    title: 'GSCode 소개',
    chapter: 'GSCode 소개',
    roles: ['all'],
    menu: '포털 › 가이드',
    lead: 'GSCode는 AI로 만든 업무 앱이 회사 기준을 따르게 하고, 검사와 승인을 거쳐 사내에 공개하는 플랫폼입니다.',
    sections: [
      {
        title: '두 가지 구성',
        terms: [
          {
            term: '하네스 가드레일',
            desc: 'AI 도구(Codex · Claude Code)에서 씁니다. AI가 만드는 코드가 회사 규칙을 따르도록 안내하며, 표준 템플릿 · 회사 규칙 · 로컬 검사로 이루어집니다. 기획부터 구현까지 AI와 대화하며 진행합니다.',
          },
          {
            term: '배포 플랫폼',
            desc: '배포 포털 · 운영 관리 화면에서 씁니다. 만든 앱을 검사하고 승인을 거쳐 배포하며, 공개된 앱은 앱 스토어에서 찾습니다.',
          },
        ],
      },
      {
        title: '전체 흐름',
        body: '확인용 배포까지는 승인 없이 진행하고, 사내에 공개하려면 승인자의 배포 승인이 필요합니다.',
        stages: [
          '기획',
          '저장소 생성',
          '시안 확인',
          '구현 · 검사',
          '확인용 배포',
          '공개 요청',
          '배포 승인',
          '운영',
        ],
        tip: '배포가 실패하거나 승인자가 보완을 요청하면 구현 · 검사로 돌아가 다시 진행합니다.',
      },
      {
        title: '꼭 알아야 할 용어',
        terms: [
          {
            term: '확인용 배포',
            desc: '승인 없이 만든 사람이 직접 하는 배포입니다. 만든 앱을 실제 환경에서 확인할 때 씁니다.',
          },
          {
            term: '공개 요청',
            desc: '확인한 버전을 사내에 공개해 달라는 요청입니다. 사내 전체 · 부서 · 사용자 중에서 공개 범위를 고릅니다.',
          },
          {
            term: '배포 승인',
            desc: '승인자가 공개 요청을 심사해 승인하거나 보완을 요청하는 단계입니다. 심사 중에는 확인용 배포를 할 수 없습니다.',
          },
        ],
      },
      {
        title: '역할별로 할 수 있는 일',
        terms: [
          {
            term: '모든 직원',
            desc: '앱 스토어에서 앱을 찾아 쓰고, 막히는 일은 관리자에게 문의합니다.',
          },
          {
            term: '현업자',
            desc: 'AI와 함께 앱을 만들어 확인용 배포로 확인하고 공개 요청을 보냅니다.',
          },
          {
            term: '승인자',
            desc: '공개 요청의 내용 · 사용 데이터 · 보안 검사 결과를 보고 판정합니다.',
          },
          {
            term: '관리자',
            desc: '서비스 상태와 사용자 · 데이터 소스 · 템플릿을 관리하고, 배포 승인도 합니다.',
          },
        ],
      },
    ],
  },
  {
    slug: 'login-and-layout',
    title: '로그인과 화면 구성',
    chapter: '시작하기',
    roles: ['all'],
    menu: '로그인 화면 · 포털 공통',
    lead: '회사 계정으로 포털에 로그인하고, 화면의 기본 구성을 익힙니다.',
    sections: [
      {
        title: '로그인',
        shot: {
          image: 'login-and-layout-1.webp',
          alt: '로그인',
          width: 1440,
          height: 700,
          marks: [{ n: 1, x: 36.7, y: 50.1, w: 26.5, h: 6.6, pos: 'left' }],
        },
        steps: [
          { n: 1, text: '포털 주소로 접속해 「회사 계정으로 로그인」을 누릅니다.' },
          { text: 'Microsoft 로그인 화면에서 회사 계정으로 로그인합니다.' },
        ],
      },
      {
        title: '화면 구성',
        shot: {
          image: 'login-and-layout-2.webp',
          alt: '앱 만들기',
          width: 1440,
          height: 700,
          marks: [
            { n: 1, x: 88.1, y: 0.7, w: 10.1, h: 5.4, pos: 'left' },
            { n: 2, x: 0, y: 8.1, w: 17.1, h: 25.1, pos: 'right' },
          ],
        },
        steps: [
          { n: 1, text: '상단 헤더에는 포털 전환 · 알림 · 내 정보 · 로그아웃 버튼이 있습니다.' },
          {
            n: 2,
            text: '좌측 메뉴에서 앱 스토어 · 앱 만들기 · 문의하기 · 배포 승인 · AI 도구 연결로 이동합니다.',
          },
        ],
      },
    ],
    tip: '역할에 따라 보이는 메뉴가 다릅니다. 「배포 승인」은 승인자와 관리자에게, 포털 전환 버튼은 관리자에게만 보입니다.',
  },
  {
    slug: 'notifications-and-account',
    title: '알림과 내 정보',
    chapter: '시작하기',
    roles: ['all'],
    menu: '상단 헤더',
    lead: '헤더의 알림과 내 정보 버튼으로 새 소식과 내 계정 정보를 확인합니다.',
    sections: [
      {
        title: '알림',
        shot: {
          image: 'notifications-and-account-1.webp',
          alt: '알림',
          width: 1440,
          height: 700,
          marks: [
            { n: 1, x: 90.1, y: 0.7, w: 2.6, h: 5.4, pos: 'left' },
            { n: 2, x: 92.2, y: 9.3, w: 5.6, h: 4.9, pos: 'left' },
          ],
        },
        steps: [
          { n: 1, text: '헤더의 알림 버튼을 누르면 알림 화면이 열립니다.' },
          {
            n: 2,
            text: '알림을 누르면 관련 화면으로 이동하고, 「모두 읽음」으로 한 번에 읽음 처리합니다.',
          },
        ],
      },
      {
        title: '내 정보',
        shot: {
          image: 'notifications-and-account-2.webp',
          alt: '내 정보 창',
          width: 1440,
          height: 700,
          marks: [
            { n: 1, x: 92.6, y: 0.7, w: 2.6, h: 5.4, pos: 'left' },
            { n: 2, x: 30.6, y: 34.1, w: 6.1, h: 4.9, pos: 'left' },
          ],
        },
        steps: [
          { n: 1, text: '헤더의 내 정보 버튼을 누릅니다.' },
          {
            n: 2,
            text: '이름 · 이메일 · 역할 · 부서를 확인하고, 창에서 바로 로그아웃할 수 있습니다.',
          },
        ],
      },
    ],
  },
  {
    slug: 'find-apps',
    title: '앱 찾기와 열기',
    chapter: '앱 사용하기',
    roles: ['all'],
    menu: '포털 › 앱 스토어',
    lead: '앱 스토어에서 사내에 공개된 앱을 찾아 엽니다.',
    sections: [
      {
        shot: {
          image: 'find-apps.webp',
          alt: '앱 스토어',
          width: 1440,
          height: 900,
          marks: [
            { n: 1, x: 2.8, y: 11.4, w: 4, h: 2.9, pos: 'right' },
            { n: 2, x: 19.8, y: 15.9, w: 31.3, h: 3.8, pos: 'left' },
            { n: 3, x: 35.3, y: 68.2, w: 3.2, h: 3.8, pos: 'left' },
            { n: 4, x: 38.7, y: 68.2, w: 3.9, h: 3.8, pos: 'left' },
          ],
        },
        steps: [
          { n: 1, text: '좌측 메뉴에서 「앱 스토어」를 누릅니다.' },
          { n: 2, text: '검색창과 분류(전체 · 대시보드 · 기타), 정렬로 필요한 앱을 찾습니다.' },
          { n: 3, text: '카드의 「상세」를 누르면 앱 상세가 열리고, 소개와 정보를 확인합니다.' },
          { n: 4, text: '「열기」를 누르면 포털 안에서 앱이 열립니다.' },
        ],
      },
    ],
    tip: '앱 스토어에는 공개되어 운영 중인 앱만 보입니다.',
  },
  {
    slug: 'favorites-and-recent',
    title: '즐겨찾기와 최근 방문',
    chapter: '앱 사용하기',
    roles: ['all'],
    menu: '포털 › 앱 보기 · 좌측 메뉴',
    lead: '자주 쓰는 앱은 즐겨찾기에 더하고, 최근에 연 앱은 좌측 메뉴에서 다시 엽니다.',
    sections: [
      {
        shot: {
          image: 'favorites-and-recent.webp',
          alt: '앱 보기',
          width: 1440,
          height: 900,
          marks: [
            { n: 1, x: 25.9, y: 6.8, w: 2.1, h: 3.3, pos: 'left' },
            { n: 2, x: 0.9, y: 46.2, w: 3.3, h: 2.7, pos: 'right' },
            { n: 3, x: 0.9, y: 53.3, w: 3.5, h: 2.7, pos: 'right' },
          ],
        },
        steps: [
          { n: 1, text: '앱 화면 위나 앱 스토어 카드의 별표를 눌러 즐겨찾기에 더합니다.' },
          { n: 2, text: '「즐겨찾기」에 5개까지 보이고, 더 많으면 「전체 보기」로 찾습니다.' },
          { n: 3, text: '최근에 연 앱은 「최근 방문」에 5개까지 남습니다.' },
        ],
      },
    ],
    tip: '최근 방문 기록은 지금 쓰는 브라우저에만 저장됩니다.',
  },
  {
    slug: 'inquiry',
    title: '문의 쓰기와 답 확인',
    chapter: '문의하기',
    roles: ['all'],
    menu: '포털 › 문의하기',
    lead: '가이드나 AI로 해결하기 어려운 오류 · 정책 질문은 관리자에게 문의하고 답을 확인합니다.',
    sections: [
      {
        title: '문의 쓰기',
        shot: {
          image: 'inquiry-1.webp',
          alt: '문의 쓰기',
          width: 1440,
          height: 700,
          marks: [
            { n: 1, x: 17.8, y: 9.3, w: 5.6, h: 4.3, pos: 'left' },
            { n: 2, x: 19.2, y: 28.1, w: 78.9, h: 6.6, pos: 'left' },
          ],
        },
        steps: [
          { n: 1, text: '「문의하기」에서 「문의 쓰기」를 엽니다.' },
          {
            n: 2,
            text: '제목 · 카테고리 · 문의 유형 · 내용을 적고, 필요하면 관련 앱과 오류 메시지를 함께 적습니다.',
          },
        ],
      },
      {
        title: '답 확인',
        shot: {
          image: 'inquiry-2.webp',
          alt: '문의 목록',
          width: 1440,
          height: 700,
          marks: [
            { n: 1, x: 70.9, y: 20, w: 8.8, h: 4.9, pos: 'left' },
            { n: 2, x: 44.1, y: 48.4, w: 15.1, h: 7, pos: 'left' },
          ],
        },
        steps: [
          { n: 1, text: '문의 목록에서 상태로 걸러 내 문의를 찾습니다.' },
          {
            n: 2,
            text: '문의를 누르면 관리자의 답을 보고 「답 달기」나 「글 고치기」를 할 수 있습니다.',
          },
        ],
      },
    ],
    ai: {
      prompt: '관리자에게 문의해 줘',
      body: 'AI가 대화에서 필요한 내용만 추려 초안을 보여 주고, 동의를 받아 접수합니다.',
    },
  },
  {
    slug: 'install',
    title: '설치 프로그램 받기와 설치',
    chapter: 'AI 개발 환경 준비',
    roles: ['maker'],
    menu: '포털 › 앱 만들기 › 새 앱 만들기',
    lead: '앱을 만들기 전에, GSCode 설치 프로그램으로 필요한 도구를 PC에 한 번에 설치합니다.',
    sections: [
      {
        title: '설치 프로그램 받기',
        shot: {
          image: 'install-1.webp',
          alt: '새 앱 만들기 창',
          width: 1367,
          height: 665,
          marks: [
            { n: 1, x: 22.2, y: 18.9, w: 22.5, h: 6.6, pos: 'left' },
            { n: 2, x: 22.2, y: 80.8, w: 51.5, h: 6.6, pos: 'left' },
          ],
        },
        steps: [
          {
            n: 1,
            text: '「새 앱 만들기」를 누르고 「GSCode 설치 프로그램 다운로드」로 설치 파일을 받습니다.',
          },
          {
            n: 2,
            text: '설치를 마치면 「설치 여부 확인」으로 Git · Codex · Claude · WSL2 · Docker가 「설치 확인」인지 봅니다.',
          },
        ],
      },
      {
        title: '설치 프로그램 실행',
        shot: {
          image: 'install-2.webp',
          alt: 'GSCode 시작 도우미 설치 화면',
          width: 1060,
          height: 515,
          marks: [
            { n: 1, x: 38.7, y: 42.1, w: 23, h: 39, pos: 'left' },
            { n: 2, x: 61.4, y: 89.1, w: 11.7, h: 6.2, pos: 'below' },
          ],
        },
        steps: [
          {
            n: 1,
            text: '내려받은 설치 파일을 실행하고 설치할 구성 요소(시작 도우미 · WSL2 · Docker · Git · Codex · Claude)를 확인합니다.',
          },
          {
            n: 2,
            text: '「설치」를 누릅니다. 이미 있는 프로그램은 다시 쓰고, 재부팅이 필요하면 재부팅 뒤 다시 실행합니다.',
          },
        ],
      },
    ],
    tip: '설치 프로그램은 Windows PC용이며, PC마다 처음 한 번만 설치합니다.',
  },
  {
    slug: 'ai-connection',
    title: 'AI 도구 연결',
    chapter: 'AI 개발 환경 준비',
    roles: ['maker'],
    menu: 'AI 도구 연결 동의 화면 · 포털 › 설정 › AI 도구 연결',
    lead: 'Codex · Claude Code가 GSCode 기능을 쓸 수 있게 연결하고, 연결 상태를 관리합니다.',
    sections: [
      {
        title: '연결 동의',
        shot: {
          image: 'ai-connection-1.webp',
          alt: 'AI 도구 연결 동의',
          width: 1000,
          height: 486,
          marks: [
            { n: 1, x: 20.8, y: 2.9, w: 58.4, h: 21.6, pos: 'left' },
            { n: 2, x: 50.3, y: 79.4, w: 28.9, h: 12.6, pos: 'left' },
          ],
        },
        steps: [
          {
            n: 1,
            text: 'AI 도구가 처음 GSCode에 연결할 때 브라우저에 연결 동의 화면이 열립니다. 연결할 도구와 허용할 내용을 확인합니다.',
          },
          { n: 2, text: '「동의하고 연결」을 누르면 AI 도구에서 GSCode 기능을 쓸 수 있습니다.' },
        ],
      },
      {
        title: '연결 확인과 해제',
        shot: {
          image: 'ai-connection-2.webp',
          alt: 'AI 도구 연결',
          width: 1440,
          height: 700,
          marks: [
            { n: 1, x: 2.8, y: 50.7, w: 5.1, h: 3.7, pos: 'right' },
            { n: 2, x: 89.8, y: 31.6, w: 6.5, h: 4.9, pos: 'left' },
          ],
        },
        steps: [
          { n: 1, text: '좌측 메뉴 「AI 도구 연결」에서 연결된 도구를 확인합니다.' },
          { n: 2, text: '더 쓰지 않는 연결은 「연결 해제」로 끊습니다.' },
        ],
      },
    ],
    tip: '토큰을 복사하거나 직접 입력하지 않습니다. 7일 동안 쓰지 않은 연결은 자동으로 끊깁니다.',
  },
  {
    slug: 'start-planning',
    title: '기획 시작하기',
    chapter: '앱 기획하고 만들기',
    roles: ['maker'],
    menu: '포털 › 앱 만들기 › 새 앱 만들기 → Codex',
    lead: '포털에서 만들고 싶은 앱을 한두 문장으로 적으면 AI 도구가 열리고 기획이 시작됩니다.',
    before: [{ text: 'GSCode 설치 프로그램으로 필요한 도구를 설치했습니다.', slug: 'install' }],
    sections: [
      {
        title: '포털에서 기획 시작',
        shot: {
          image: 'start-planning-1.webp',
          alt: '새 앱 만들기 창',
          width: 834,
          height: 405,
          marks: [
            { n: 1, x: 3.7, y: 1.7, w: 90, h: 58.3, pos: 'left' },
            { n: 2, x: 3.7, y: 62.5, w: 90, h: 11.1, pos: 'below' },
          ],
        },
        steps: [
          {
            n: 1,
            text: '「기획에 사용할 AI」를 고르고 「만들고 싶은 앱」에 한두 문장으로 적습니다.',
          },
          { n: 2, text: '「Codex에서 기획 시작」을 누르면 Codex가 열립니다.' },
        ],
      },
      {
        title: 'Codex에서 문구 보내기',
        shot: {
          image: 'start-planning-2.webp',
          alt: 'Codex: 준비된 기획 시작 문구',
          width: 1220,
          height: 593,
          marks: [
            { n: 1, x: 9.6, y: 65.3, w: 81.6, h: 23.8, pos: 'left' },
            { n: 2, x: 87.8, y: 90.6, w: 3.8, h: 7.8, pos: 'left' },
          ],
        },
        steps: [
          {
            n: 1,
            text: '준비된 기획 시작 문구가 입력창에 들어와 있습니다. 「이 폴더를 신뢰할까요?」가 나오면 「폴더 신뢰」를 누릅니다.',
          },
          { n: 2, text: '보내기 버튼을 누르면 AI가 기획을 시작합니다.' },
        ],
      },
    ],
    tip: '기획을 확인하고 동의해야 프로젝트가 만들어집니다. GSCode 로그인 · 연결 동의 화면이 나오면 직접 진행합니다.',
  },
  {
    slug: 'plan-and-approve',
    title: '기획서 작성과 생성 승인',
    chapter: '앱 기획하고 만들기',
    roles: ['maker'],
    menu: 'AI 도구 (Codex · Claude Code)',
    lead: 'AI가 쓴 기획서와 데이터 · 보안 주의사항을 확인하고, 승인하면 프로젝트와 저장소가 만들어집니다.',
    sections: [
      {
        title: '기획서 초안',
        shot: {
          image: 'plan-and-approve-1.webp',
          alt: 'Codex: 기획서 초안',
          width: 1120,
          height: 545,
          marks: [{ n: 1, x: 6.7, y: 4, w: 91.8, h: 58, pos: 'left' }],
        },
        steps: [
          {
            n: 1,
            text: 'AI가 회사 규칙을 확인하고 기획서 초안을 씁니다. 각 항목에 추정 · 요청에서 확인 · 미확인을 표시합니다.',
          },
          { text: '비슷한 앱이 이미 있으면 함께 알려 줍니다.' },
        ],
      },
      {
        title: '프로젝트 생성 승인',
        shot: {
          image: 'plan-and-approve-2.webp',
          alt: 'Codex: 기획과 주의사항 확인 질문',
          width: 1120,
          height: 545,
          marks: [
            { n: 1, x: 7.9, y: 58.7, w: 89.5, h: 8.4, pos: 'left' },
            { n: 2, x: 7.9, y: 67.9, w: 89.5, h: 18, pos: 'left' },
          ],
        },
        steps: [
          {
            n: 1,
            text: '기획과 데이터 · 보안 주의사항을 확인하고 「이대로 만들기」를 고르면 프로젝트와 저장소를 만듭니다.',
          },
          {
            n: 2,
            text: '고칠 점이 있으면 「고칠 부분이 있어요」, 프로젝트 없이 남기려면 「기획만 저장」을 고릅니다.',
          },
        ],
      },
    ],
    tip: '승인하기 전에는 프로젝트를 만들지 않습니다.',
  },
  {
    slug: 'continue-development',
    title: '개발 이어가기',
    chapter: '앱 기획하고 만들기',
    roles: ['maker'],
    menu: 'AI 도구 → 포털 › 저장소와 개발 시작',
    lead: '저장소 접근 권한을 받은 뒤 AI 도구에서 앱 저장소를 열어 개발을 이어 갑니다.',
    sections: [
      {
        title: 'GitLab 초대 수락',
        shot: {
          image: 'continue-development-1.webp',
          alt: 'Codex: 저장소 접근 확인과 개발 이어가기 안내',
          width: 1120,
          height: 545,
          marks: [
            { n: 1, x: 87.2, y: 0.4, w: 11.3, h: 11.7, pos: 'left' },
            { n: 2, x: 6.7, y: 43.9, w: 19.5, h: 6.2, pos: 'left' },
          ],
        },
        steps: [
          { n: 1, text: '회사 메일로 온 GitLab 초대를 수락하고 AI에게 「수락했어」라고 알립니다.' },
          { n: 2, text: 'AI가 안내하는 「개발 이어가기 화면 열기」를 엽니다.' },
        ],
      },
      {
        title: 'Codex에서 개발 이어가기',
        shot: {
          image: 'continue-development-2.webp',
          alt: '저장소와 개발 시작',
          width: 1667,
          height: 810,
          marks: [
            { n: 1, x: 3.2, y: 31.2, w: 55.7, h: 5.6, pos: 'left' },
            { n: 2, x: 3.2, y: 46.9, w: 16.9, h: 5.6, pos: 'left' },
          ],
        },
        steps: [
          { n: 1, text: '「사용할 AI 도구」를 확인합니다.' },
          {
            n: 2,
            text: '「Codex에서 개발 이어가기」를 누르면 Codex가 앱 저장소를 열고 문구를 준비합니다. 보내면 개발이 시작됩니다.',
          },
        ],
      },
    ],
    tip: '나중에 다시 개발할 때는 앱 상세의 「내 앱 관리」에서 같은 버튼을 누릅니다.',
  },
  {
    slug: 'design-and-build',
    title: '시안 확인과 구현',
    chapter: '앱 기획하고 만들기',
    roles: ['maker'],
    menu: 'AI 도구 (Codex · Claude Code)',
    lead: 'AI가 보여 주는 디자인 · 레이아웃 시안을 고르면 구현 · 오류 수정 · 검사를 AI가 진행합니다.',
    sections: [
      {
        shot: {
          image: 'design-and-build.webp',
          alt: 'Codex: 디자인 · 레이아웃 시안과 미리보기',
          width: 1928,
          height: 1121,
          marks: [
            { n: 1, x: 41.5, y: 12, w: 57.4, h: 86.2, pos: 'left' },
            { n: 2, x: 1.1, y: 58.9, w: 38.8, h: 26, pos: 'right' },
            { n: 3, x: 1.7, y: 22.1, w: 37.7, h: 26.4, pos: 'right' },
          ],
        },
        steps: [
          {
            n: 1,
            text: 'AI가 기획서와 회사 규칙을 읽고, 디자인 · 레이아웃 시안을 오른쪽 미리보기에 보여 줍니다.',
          },
          { n: 2, text: '시안을 보고 「이 시안으로 개발」 또는 「시안 수정」을 고릅니다.' },
          {
            n: 3,
            text: '승인하면 구현 · 오류 수정 · 검사를 AI가 진행하고, 바뀐 파일을 보여 줍니다.',
          },
          {
            text: 'AI가 확인한 것과 확인하지 못한 것을 알려 주면, 미리보기로 화면을 보고 고칠 점을 말합니다.',
          },
        ],
      },
    ],
  },
  {
    slug: 'dev-deploy',
    title: '확인용 배포하고 화면 검토하기',
    chapter: '확인용 배포와 공개 요청',
    roles: ['maker'],
    menu: 'AI 도구 (Codex · Claude Code) → 확인용 주소',
    lead: '구현을 마친 앱을 확인용 주소에 올리고, 공개 요청 전에 화면과 기능을 직접 확인합니다. 확인용 배포는 승인 없이 바로 할 수 있습니다.',
    before: [
      { text: 'AI와 함께 앱 구현을 마치고 미리보기로 확인했습니다.', slug: 'design-and-build' },
      { text: 'AI 도구가 GSCode에 연결되어 있습니다.', slug: 'ai-connection' },
    ],
    sections: [
      {
        title: 'AI에게 확인용 배포를 요청합니다',
        body: '구현이 끝나면 AI가 결과를 미리보기로 보여 주고 확인용 배포를 할지 묻습니다. 묻지 않았다면 직접 말해도 같은 순서로 진행합니다.',
        prompt: '확인용 주소에 배포해 줘',
        shot: {
          image: 'dev-deploy-1.webp',
          alt: 'Codex: 구현 결과와 확인용 배포 질문',
          width: 1928,
          height: 1121,
          marks: [
            { n: 1, x: 41.4, y: 12, w: 57.4, h: 86, pos: 'in' },
            { n: 2, x: 2.2, y: 65.1, w: 36.6, h: 3.7, pos: 'right' },
            { n: 3, x: 2.2, y: 69.5, w: 36.6, h: 3.7, pos: 'right' },
          ],
        },
        steps: [
          { n: 1, text: '미리보기에서 구현 결과를 먼저 확인합니다.' },
          {
            n: 2,
            text: '「올리고 배포하기」를 고르면 commit · push와 확인용 배포 요청까지 AI가 진행합니다.',
          },
          { n: 3, text: '「저장만 하기」는 저장소에 올리기만 하고 배포하지 않습니다.' },
        ],
      },
      {
        title: '배포가 끝날 때까지 기다립니다',
        body: '배포는 몇 분 정도 걸립니다. 그동안 AI가 아래 단계의 결과를 하나씩 확인합니다.',
        stages: [
          '규칙 검증',
          '빌드',
          'Lint 검사',
          '테스트',
          '이미지 저장',
          '보안 검사',
          '개발 배포',
        ],
        tip: '중간에 실패하면 AI가 실제 기록에서 원인을 확인해 알려 줍니다. 앱 코드의 오류는 AI가 고친 뒤 다시 배포합니다.',
        tipLink: { label: '배포가 실패했을 때', slug: 'deploy-failed' },
      },
      {
        title: '완료 안내에서 확인용 앱을 엽니다',
        body: '모든 단계를 통과하면 AI가 결과와 확인용 주소를 알려 줍니다.',
        shot: {
          image: 'dev-deploy-2.webp',
          alt: 'Codex: 확인용 배포 완료 안내와 수정 여부 질문',
          width: 1105,
          height: 665,
          marks: [
            { n: 1, x: 6.5, y: 28.8, w: 60.8, h: 13.7, pos: 'left' },
            { n: 2, x: 8, y: 73.6, w: 90.6, h: 15.2, pos: 'left' },
          ],
        },
        steps: [
          { n: 1, text: '「확인용 앱 열기」를 누르면 확인용 주소에서 앱이 열립니다.' },
          {
            n: 2,
            text: '화면을 확인한 뒤 수정할 부분이 있는지 고릅니다. 고르는 방법은 5단계에 있습니다.',
          },
        ],
      },
      {
        title: '확인용 화면을 검토합니다',
        body: '공개되기 전의 화면입니다. 실제로 쓰는 것처럼 눌러 보면서 확인합니다.',
        shot: {
          image: 'dev-deploy-3.webp',
          alt: '확인용 주소에서 연 앱 화면',
          width: 1440,
          height: 830,
          marks: [{ n: 1, x: 8.6, y: 0.6, w: 16.2, h: 4.6, pos: 'right' }],
        },
        steps: [
          {
            n: 1,
            text: '위쪽의 「Preview」는 확인용 화면이라는 표시입니다. 공개된 앱에는 붙지 않습니다.',
          },
        ],
        checklist: [
          '기획서에 적은 화면과 기능이 모두 있나요?',
          '조회 조건과 버튼을 눌렀을 때 예상대로 동작하나요?',
          '글자 · 숫자 · 단위가 맞게 보이나요?',
        ],
        tip: '확인용 주소는 앱 상세의 「내 앱 관리」에서도 다시 열 수 있습니다.',
        tipLink: { label: '내 앱 관리', slug: 'manage-app' },
      },
      {
        title: '다음 단계를 고릅니다',
        body: 'AI가 묻는 「확인용 화면에서 수정할 부분이 있나요?」에 답합니다.',
        choices: [
          {
            title: '수정할 부분 없음',
            body: 'AI가 공개 요청 내용을 정리해 보여 줍니다. 확인하고 동의하면 공개 요청을 제출합니다.',
            link: { label: '공개 요청 제출 가이드 보기', slug: 'publish-request' },
          },
          {
            title: '수정할 부분 있음',
            body: '바꿀 내용을 말하면 AI가 고친 뒤 다시 확인용 배포를 합니다. 이 가이드의 2단계부터 반복합니다.',
            link: { label: '2단계로 돌아가기', anchor: 'step-2' },
          },
        ],
      },
    ],
    trouble: [
      {
        q: '배포가 실패했어요',
        a: 'AI에게 「배포가 왜 실패했어?」라고 물어보세요. 실제 기록에서 원인을 확인합니다.',
        link: { label: '배포가 실패했을 때', slug: 'deploy-failed' },
      },
      {
        q: 'AI가 해결할 수 없는 문제예요',
        a: 'AI가 관리자 문의 초안을 만들고, 같은 문제로 올라온 문의가 있으면 알려 줍니다. 보내기 전에 한 번 더 확인받습니다.',
      },
    ],
  },
  {
    slug: 'deploy-failed',
    title: '배포가 실패했을 때',
    chapter: '확인용 배포와 공개 요청',
    roles: ['maker'],
    menu: 'AI 도구 (Codex · Claude Code)',
    lead: '배포가 실패하면 AI가 실제 기록에서 원인을 찾아 고치거나, 관리자 문의를 도와줍니다.',
    sections: [
      {
        shot: {
          image: 'deploy-failed.webp',
          alt: 'Codex: 배포 차단 원인과 관리자 문의 확인',
          width: 806,
          height: 578,
          marks: [
            { n: 1, x: 6.9, y: 28, w: 91.9, h: 8.3, pos: 'left' },
            { n: 2, x: 6.9, y: 37.5, w: 91.9, h: 9.3, pos: 'left' },
            { n: 3, x: 8.9, y: 65.7, w: 89.5, h: 25.6, pos: 'left' },
          ],
        },
        steps: [
          {
            n: 1,
            text: '배포가 실패하면 AI가 실제 기록에서 원인을 확인해 알려 줍니다. (예: 빌드 · 검사는 통과했지만 보안 검사에서 차단)',
          },
          { text: '앱 코드의 오류처럼 이미 승인한 범위의 문제는 AI가 고친 뒤 다시 배포합니다.' },
          {
            n: 2,
            text: 'AI가 해결할 수 없는 문제는 관리자 문의 초안을 만들고, 같은 문제로 올라온 기존 문의가 있으면 알려 줍니다.',
          },
          { n: 3, text: '문의는 바로 보내지 않고, 보낼지 따로 확인받습니다.' },
        ],
      },
    ],
    ai: {
      prompt: '배포가 왜 실패했어?',
      body: '배포 결과를 놓쳤을 때도 같은 방법으로 원인을 확인합니다.',
    },
  },
  {
    slug: 'publish-request',
    title: '공개 요청 제출',
    chapter: '확인용 배포와 공개 요청',
    roles: ['maker'],
    menu: '포털 › 앱 상세 › 전체 공개 요청하기',
    lead: '확인용 화면을 검토했다면 승인자에게 사내 공개를 요청합니다.',
    before: [{ text: '확인용 배포를 마치고 확인용 화면을 검토했습니다.', slug: 'dev-deploy' }],
    sections: [
      {
        shot: {
          image: 'publish-request.webp',
          alt: '공개 요청',
          width: 1440,
          height: 900,
          marks: [
            { n: 1, x: 19.2, y: 8.1, w: 3.8, h: 3.8, pos: 'left' },
            { n: 2, x: 19.2, y: 34.6, w: 4.5, h: 2.9, pos: 'left' },
            { n: 3, x: 19.2, y: 80.6, w: 3.8, h: 2.9, pos: 'left' },
            { n: 4, x: 61.3, y: 97.9, w: 8.9, h: 2.0999999999999943, pos: 'left' },
          ],
        },
        steps: [
          { text: '확인용 화면을 검토한 뒤 앱 상세의 「전체 공개 요청하기」를 누릅니다.' },
          { n: 1, text: '「변경 내역」에 승인자가 읽을 설명을 적습니다.' },
          { n: 2, text: '「사용 데이터」에서 앱이 쓰는 데이터 소스의 「사용」을 누릅니다.' },
          { n: 3, text: '「공개 범위」에서 사내 전체 · 부서 선택 · 사용자 선택 중에 고릅니다.' },
          { n: 4, text: '「요청 보내기」를 누릅니다.' },
        ],
      },
    ],
    ai: {
      prompt: '공개 요청해 줘',
      body: 'AI가 변경 내용과 사용 데이터를 정리해 보여 주고, 동의를 받은 뒤 제출합니다.',
    },
  },
  {
    slug: 'publish-status',
    title: '요청 현황과 보완 요청',
    chapter: '확인용 배포와 공개 요청',
    roles: ['maker'],
    menu: '포털 › 앱 만들기 › 공개 요청 현황',
    lead: '공개 요청의 심사 진행 상황을 보고, 보완 요청을 받으면 고쳐서 다시 요청합니다.',
    sections: [
      {
        shot: {
          image: 'publish-status.webp',
          alt: '공개 요청 현황',
          width: 1440,
          height: 900,
          marks: [
            { n: 1, x: 18.5, y: 14.8, w: 79.6, h: 12.2, pos: 'left' },
            { n: 2, x: 59.6, y: 71.6, w: 6.1, h: 3.8, pos: 'left' },
            { n: 3, x: 75.2, y: 7.2, w: 5.6, h: 3.8, pos: 'left' },
          ],
        },
        steps: [
          { n: 1, text: '진행 단계와 보안 검사 · 거버넌스 보안 검사 결과를 확인합니다.' },
          { n: 2, text: '보완 요청을 받으면 「승인자 의견」을 읽고 AI에게 고칠 내용을 전합니다.' },
          { text: '고친 뒤 확인용 배포와 공개 요청을 다시 진행합니다.' },
          { n: 3, text: '필요하면 「요청 취소」로 요청을 거둡니다.' },
        ],
      },
    ],
    tip: '심사가 진행되는 동안에는 확인용 배포를 할 수 없습니다.',
  },
  {
    slug: 'manage-app',
    title: '내 앱 관리',
    chapter: '내 앱 관리',
    roles: ['maker'],
    menu: '포털 › 앱 만들기 › 앱 상세',
    lead: '내 앱의 확인용 주소 · 저장소 · 서버 로그를 보고, 개발을 다시 열거나 운영을 멈춥니다.',
    sections: [
      {
        shot: {
          image: 'manage-app.webp',
          alt: '앱 상세',
          width: 1440,
          height: 900,
          marks: [
            { n: 1, x: 68.6, y: 63.2, w: 5.3, h: 3.8, pos: 'left' },
            { n: 2, x: 68.5, y: 75.4, w: 13.6, h: 8.2, pos: 'left' },
            { n: 3, x: 68.5, y: 87.4, w: 8.9, h: 4.2, pos: 'left' },
          ],
        },
        steps: [
          { text: '「앱 만들기」의 「내 앱」에서 앱을 고릅니다.' },
          {
            n: 1,
            text: '「내 앱 관리」에서 확인용 주소와 저장소를 확인합니다. 서버 로그는 그 아래에 있습니다.',
          },
          {
            n: 2,
            text: '「Codex에서 개발 이어가기」 또는 「Claude Code에서 개발 이어가기」로 개발을 다시 엽니다.',
          },
          { n: 3, text: '운영을 멈추려면 「운영 중지하기」를 누릅니다.' },
        ],
      },
    ],
    tip: '해결하기 어려운 문제는 「관리자에게 문의」를 누릅니다.',
  },
  {
    slug: 'transfer-and-delete',
    title: '이관과 삭제',
    chapter: '내 앱 관리',
    roles: ['maker'],
    menu: '포털 › 앱 상세 › 이관 · 삭제',
    lead: '다른 형태로 옮기거나 더 쓰지 않는 앱을 이관하거나 삭제합니다.',
    sections: [
      {
        shot: {
          image: 'transfer-and-delete.webp',
          alt: '앱 상세의 「이관 · 삭제」',
          width: 1440,
          height: 900,
          marks: [
            { n: 1, x: 68.6, y: 63.6, w: 5.7, h: 3.8, pos: 'left' },
            { n: 2, x: 86.3, y: 77.4, w: 4.6, h: 3.8, pos: 'below' },
            { n: 3, x: 91.2, y: 77.4, w: 5.2, h: 3.8, pos: 'below' },
          ],
        },
        steps: [
          {
            n: 1,
            text: '이관은 GitLab 저장소는 그대로 두고, 새 이름 · 서비스 주소 · 배포 방식의 프로젝트로 옮기는 기능입니다.',
          },
          { n: 2, text: '「이관」을 누르고 새 프로젝트 정보와 배포 방식을 정합니다.' },
          { n: 3, text: '「삭제」는 실행 중인 앱 · 화면 파일 · 저장소까지 지웁니다.' },
        ],
      },
    ],
    warning: '삭제는 되돌릴 수 없습니다. 이관과 삭제는 포털에서만 할 수 있습니다.',
  },
  {
    slug: 'approval-list',
    title: '승인 대기 목록',
    chapter: '배포 승인',
    roles: ['approver', 'admin'],
    menu: '운영 › 배포 승인',
    lead: '승인자와 관리자는 공개 요청을 배포 승인 화면에서 모아 봅니다.',
    sections: [
      {
        shot: {
          image: 'approval-list.webp',
          alt: '배포 승인',
          width: 1440,
          height: 900,
          marks: [
            { n: 1, x: 2.8, y: 30.3, w: 4, h: 2.9, pos: 'right' },
            { n: 2, x: 17.8, y: 11.2, w: 6.3, h: 4.4, pos: 'below' },
            { n: 3, x: 92.4, y: 27.7, w: 4.2, h: 3.6, pos: 'left' },
            { n: 4, x: 23.7, y: 11.2, w: 6.3, h: 4.4, pos: 'below' },
          ],
        },
        steps: [
          { n: 1, text: '좌측 메뉴 「운영」의 「배포 승인」을 누릅니다.' },
          { n: 2, text: '「대기」 탭에서 승인을 기다리는 요청을 봅니다.' },
          { n: 3, text: '요청의 「검토」를 눌러 승인 검토를 엽니다.' },
          { n: 4, text: '처리한 요청은 「처리 완료」 탭에서 다시 봅니다.' },
        ],
      },
    ],
  },
  {
    slug: 'approval-review',
    title: '승인 검토와 판정',
    chapter: '배포 승인',
    roles: ['approver', 'admin'],
    menu: '운영 › 배포 승인 › 승인 검토',
    lead: '요청 내용 · 사용 데이터 · 보안 검사 결과와 확인용 화면을 보고 승인하거나 보완을 요청합니다.',
    sections: [
      {
        shot: {
          image: 'approval-review.webp',
          alt: '승인 검토',
          width: 1440,
          height: 900,
          marks: [
            { n: 1, x: 19.2, y: 16.1, w: 5, h: 3.8, pos: 'left' },
            { n: 2, x: 19.2, y: 64, w: 9, h: 3.8, pos: 'left' },
            { n: 3, x: 70.3, y: 7, w: 7.4, h: 4, pos: 'left' },
            { n: 4, x: 91.5, y: 47.1, w: 4.9, h: 3.8, pos: 'below' },
            { n: 5, x: 85.6, y: 47.1, w: 5.6, h: 3.8, pos: 'below' },
          ],
        },
        steps: [
          { n: 1, text: '「요청 내용」과 「사용 데이터」를 읽습니다.' },
          { n: 2, text: '「보안 검사(Trivy)」와 「거버넌스 보안 검사」 결과를 확인합니다.' },
          { n: 3, text: '「확인용 주소 열기」로 앱을 직접 확인합니다.' },
          { n: 4, text: '「승인」하면 심사한 버전이 공개 주소로 올라갑니다.' },
          { n: 5, text: '「보완 요청」은 의견을 적어야 보낼 수 있고, 요청자에게 돌아갑니다.' },
        ],
      },
    ],
  },
  {
    slug: 'ops-overview',
    title: '운영 현황',
    chapter: '운영 관리',
    roles: ['admin'],
    menu: '운영 관리 › 운영 현황',
    lead: '관리자는 운영 관리의 운영 현황에서 모든 서비스의 상태를 한눈에 봅니다.',
    sections: [
      {
        shot: {
          image: 'ops-overview.webp',
          alt: '운영 현황',
          width: 1440,
          height: 900,
          marks: [
            { n: 1, x: 17.8, y: 10.8, w: 81, h: 15.3, pos: 'left' },
            { n: 2, x: 17.8, y: 25.9, w: 81, h: 10, pos: 'left' },
            { n: 3, x: 19.2, y: 55.2, w: 78.2, h: 5.1, pos: 'left' },
          ],
        },
        steps: [
          { text: '포털 헤더의 포털 전환 버튼으로 운영 관리로 갑니다.' },
          { n: 1, text: '위쪽 요약에서 전체 · 가동 · 장애 · 중단 서비스 수를 봅니다.' },
          { n: 2, text: '검색어와 상태 · 앱 타입 · 헬스 · 심사 조건으로 서비스를 찾습니다.' },
          { n: 3, text: '서비스를 누르면 서비스 상세가 열립니다.' },
        ],
      },
    ],
  },
  {
    slug: 'ops-service-detail',
    title: '서비스 상세',
    chapter: '운영 관리',
    roles: ['admin'],
    menu: '운영 관리 › 운영 현황 › 서비스 상세',
    lead: '서비스 하나의 운영 정보와 리소스 · 오류 · 활용도를 기간별로 봅니다.',
    sections: [
      {
        shot: {
          image: 'ops-service-detail.webp',
          alt: '서비스 상세',
          width: 1440,
          height: 900,
          marks: [
            { n: 1, x: 17.8, y: 14.8, w: 6.3, h: 4.4, pos: 'left' },
            { n: 2, x: 19.2, y: 71.4, w: 14.3, h: 4.4, pos: 'left' },
            { n: 3, x: 23.7, y: 14.8, w: 5.4, h: 4.4, pos: 'below' },
          ],
        },
        steps: [
          {
            n: 1,
            text: '「운영 상세」 탭에서 담당자 · 도메인 · 저장소와 환경별(PROD · DEV) 상태를 봅니다.',
          },
          {
            n: 2,
            text: '「리소스」 · 「오류」 · 「활용도」에서 TPS · 응답 시간 · CPU · 메모리, 오류 수, 일별 사용자 수를 기간별로 봅니다.',
          },
          { n: 3, text: '「앱 상세」 탭에서 포털의 앱 상세를 함께 봅니다.' },
        ],
      },
    ],
  },
  {
    slug: 'ops-service-actions',
    title: '서비스 처리',
    chapter: '운영 관리',
    roles: ['admin'],
    menu: '운영 관리 › 운영 현황 › 서비스 상세',
    lead: '서비스 상세 위쪽 버튼으로 서비스를 멈추거나 사용 기간 · 담당자를 바꿉니다.',
    sections: [
      {
        shot: {
          image: 'ops-service-actions.webp',
          alt: '서비스 상세 위쪽 처리 버튼',
          width: 620,
          height: 387.5,
          marks: [
            { n: 1, x: 89.4, y: 13.7, w: 5.5, h: 8.8, pos: 'below' },
            { n: 2, x: 84.2, y: 13.7, w: 5.5, h: 8.8, pos: 'below' },
            { n: 3, x: 79, y: 13.7, w: 5.5, h: 8.8, pos: 'below' },
            { n: 4, x: 73.9, y: 13.7, w: 5.5, h: 8.8, pos: 'below' },
          ],
        },
        steps: [
          {
            n: 1,
            text: '「서비스 중단」으로 서비스를 멈춥니다. 중단된 서비스는 「서비스 복구」로 다시 엽니다.',
          },
          { n: 2, text: '「사용 기간 연장」으로 사용 기한을 늘립니다.' },
          { n: 3, text: '「실패한 release 정리」로 실패한 배포를 정리합니다.' },
          { n: 4, text: '「담당 현업자 변경」에서 새 담당자를 검색해 고릅니다.' },
        ],
      },
    ],
    warning:
      '중단된 서비스는 「백업으로 복구」나 「서비스 영구 삭제」를 할 수 있습니다. 영구 삭제한 서비스는 복구할 수 없습니다.',
  },
  {
    slug: 'ops-users',
    title: '사용자와 역할',
    chapter: '운영 관리',
    roles: ['admin'],
    menu: '운영 관리 › 사용자 · 역할',
    lead: '사용자를 찾아 역할과 프로젝트 상한을 바꿉니다.',
    sections: [
      {
        shot: {
          image: 'ops-users.webp',
          alt: '사용자 · 역할',
          width: 1440,
          height: 900,
          marks: [
            { n: 1, x: 24, y: 25.2, w: 11.5, h: 3.8, pos: 'left' },
            { n: 2, x: 93.4, y: 47.2, w: 2.5, h: 4, pos: 'left' },
            { n: 3, x: 75, y: 43, w: 5.3, h: 2.9, pos: 'left' },
          ],
        },
        steps: [
          { n: 1, text: '이름 · 사번 · 부서 · 이메일로 사용자를 찾습니다.' },
          { n: 2, text: '연필 버튼으로 사용자의 역할(현업자 · 승인자 · 관리자)을 바꿉니다.' },
          {
            n: 3,
            text: '같은 창에서 프로젝트 상한(담당할 수 있는 앱 수)을 정하고 「저장」합니다.',
          },
        ],
      },
    ],
    tip: '프로젝트 상한의 기본값은 5개입니다.',
  },
  {
    slug: 'ops-datasources-templates',
    title: '데이터 소스와 템플릿',
    chapter: '운영 관리',
    roles: ['admin'],
    menu: '운영 관리 › 데이터 소스 · 템플릿 관리',
    lead: '현업자가 공개 요청에서 고르는 데이터 소스와 표준 템플릿을 관리합니다.',
    sections: [
      {
        title: '데이터 소스',
        shot: {
          image: 'ops-datasources-templates-1.webp',
          alt: '데이터 소스',
          width: 1440,
          height: 700,
          marks: [
            { n: 1, x: 88.1, y: 9.3, w: 10.7, h: 4.9, pos: 'left' },
            { n: 2, x: 92.3, y: 23.6, w: 4.2, h: 5.4, pos: 'below' },
          ],
        },
        steps: [
          { n: 1, text: '「데이터 소스 등록」에서 종류와 형식 등을 적고 「등록」합니다.' },
          {
            n: 2,
            text: '목록의 버튼으로 수정하거나 삭제합니다. 현업자는 공개 요청에서 여기 등록된 데이터 소스를 고릅니다.',
          },
        ],
      },
      {
        title: '템플릿 관리',
        shot: {
          image: 'ops-datasources-templates-2.webp',
          alt: '템플릿 관리',
          width: 1440,
          height: 700,
          marks: [
            { n: 1, x: 94.5, y: 31.4, w: 2.1, h: 4.3, pos: 'left' },
            { n: 2, x: 76.6, y: 26, w: 1.9, h: 3.7, pos: 'left' },
          ],
        },
        steps: [
          { n: 1, text: '연필 버튼(템플릿 수정)에서 이름 · 저장소 주소 · 상태를 바꿉니다.' },
          { n: 2, text: '더 쓰지 않는 템플릿은 수정 창에서 「지원 종료」합니다.' },
        ],
      },
    ],
  },
  {
    slug: 'ops-rules-notify',
    title: '개발 규칙과 알림 보내기',
    chapter: '운영 관리',
    roles: ['admin'],
    menu: '운영 관리 › 개발 규칙 · 알림 보내기',
    lead: '배포된 개발 규칙을 조회하고, 회원에게 알림을 보냅니다.',
    sections: [
      {
        title: '개발 규칙',
        shot: {
          image: 'ops-rules-notify-1.webp',
          alt: '개발 규칙',
          width: 1440,
          height: 700,
          marks: [
            { n: 1, x: 92.6, y: 40.4, w: 2.1, h: 4.3, pos: 'left' },
            { n: 2, x: 17.8, y: 13.9, w: 81, h: 8.9, pos: 'left' },
          ],
        },
        steps: [
          {
            n: 1,
            text: '「지금 배포된 규칙」 목록에서 규칙을 보고, 오른쪽 버튼으로 원문을 엽니다.',
          },
          { n: 2, text: '운영 관리에서는 조회만 합니다. 규칙 원본은 Git 저장소에서 관리합니다.' },
        ],
      },
      {
        title: '알림 보내기',
        shot: {
          image: 'ops-rules-notify-2.webp',
          alt: '알림 보내기',
          width: 1440,
          height: 700,
          marks: [
            { n: 1, x: 19.2, y: 31.7, w: 78.9, h: 10.9, pos: 'left' },
            { n: 2, x: 90.3, y: 84.9, w: 7.2, h: 4.9, pos: 'left' },
          ],
        },
        steps: [
          {
            n: 1,
            text: '받는 사람(전체 회원 또는 회원 선택)과 채널(플랫폼 알림 · Teams · Outlook)을 고릅니다.',
          },
          {
            n: 2,
            text: '제목 · 내용 · 연결 주소를 적고 「보내기」를 누르면 채널별 결과가 표시됩니다.',
          },
        ],
      },
    ],
  },
]

export interface GuideStage {
  title: string
  desc: string
  slugs: string[]
}

/** 가이드 홈 「처음 앱을 만든다면」: 현업자가 앱을 기획해 공개 요청까지 가는 다섯 단계 */
export const GUIDE_TRACK: GuideStage[] = [
  {
    title: '준비하기',
    desc: 'PC에 설치 프로그램을 깔고 AI 도구를 GSCode에 연결합니다. 처음 한 번만 합니다.',
    slugs: ['install', 'ai-connection'],
  },
  {
    title: '기획하기',
    desc: '만들고 싶은 앱을 한두 문장으로 적으면 AI가 기획서를 씁니다.',
    slugs: ['start-planning', 'plan-and-approve'],
  },
  {
    title: '개발하기',
    desc: '시안을 고르면 AI가 구현 · 오류 수정 · 검사를 진행합니다.',
    slugs: ['continue-development', 'design-and-build'],
  },
  {
    title: '확인용 배포',
    desc: '승인 없이 확인용 주소에 올려 화면과 기능을 직접 확인합니다.',
    slugs: ['dev-deploy', 'deploy-failed'],
  },
  {
    title: '공개 요청',
    desc: '승인자에게 사내 공개를 요청하고 심사 결과를 확인합니다.',
    slugs: ['publish-request', 'publish-status'],
  },
]

/** 가이드 홈 「막혔을 때」 */
export const GUIDE_HELP: GuideTrouble[] = [
  {
    q: '배포가 실패했어요',
    a: 'AI에게 「배포가 왜 실패했어?」라고 물으면 실제 기록에서 원인을 확인해 알려 줍니다.',
    link: { label: '배포가 실패했을 때', slug: 'deploy-failed' },
  },
  {
    q: 'AI 도구 연결이 끊겼어요',
    a: '7일 동안 쓰지 않은 연결은 자동으로 끊깁니다. 좌측 메뉴 「AI 도구 연결」에서 연결 상태를 확인합니다.',
    link: { label: 'AI 도구 연결', slug: 'ai-connection' },
  },
  {
    q: '보완 요청을 받았어요',
    a: '공개 요청 현황에서 승인자 의견을 읽고, 고칠 내용을 AI에게 전합니다.',
    link: { label: '요청 현황과 보완 요청', slug: 'publish-status' },
  },
]

export function findGuide(slug: string): Guide | undefined {
  return GUIDES.find((guide) => guide.slug === slug)
}

/** 가이드 순서(매뉴얼 순서)에서 앞뒤 가이드 */
export function guideNeighbors(slug: string): { prev?: Guide; next?: Guide } {
  const index = GUIDES.findIndex((guide) => guide.slug === slug)
  if (index < 0) return {}
  return { prev: GUIDES[index - 1], next: GUIDES[index + 1] }
}

/** 역할에 맞는 가이드를 장(chapter)별로 묶습니다. 장 순서는 가이드 순서를 따릅니다. */
export function guideChapters(role: GuideRole): { chapter: string; guides: Guide[] }[] {
  const groups: { chapter: string; guides: Guide[] }[] = []
  for (const guide of GUIDES) {
    if (!guide.roles.includes(role)) continue
    const last = groups[groups.length - 1]
    if (last?.chapter === guide.chapter) last.guides.push(guide)
    else groups.push({ chapter: guide.chapter, guides: [guide] })
  }
  return groups
}

/** 제목 · 장 이름 · 첫 안내 · 단계 설명에 검색어가 들어 있는 가이드. 띄어쓰기와 대소문자는 무시합니다. */
export function searchGuides(keyword: string): Guide[] {
  const normalize = (text: string) => text.replace(/\s+/g, '').toLowerCase()
  const needle = normalize(keyword)
  if (!needle) return []
  return GUIDES.filter((guide) => {
    const texts = [
      guide.title,
      guide.chapter,
      guide.lead,
      ...guide.sections.flatMap((section) => [
        section.title ?? '',
        section.body ?? '',
        ...(section.steps ?? []).map((step) => step.text),
      ]),
    ]
    return texts.some((text) => normalize(text).includes(needle))
  })
}

/** 로그인한 사람의 역할로 가이드 홈에서 먼저 보여 줄 역할을 고릅니다. */
export function defaultGuideRole(roles: readonly string[] | undefined): GuideRole {
  if (roles?.includes('ADMIN')) return 'admin'
  if (roles?.includes('REVIEWER')) return 'approver'
  return 'maker'
}
