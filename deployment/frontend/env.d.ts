/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** 운영 관리 주소(https). 관리자가 내 정보 화면에서 고르는 선택지와 운영 관리로 옮긴 예전 주소(/admin/users, /admin/apps, /admin/data-sources)와 관리자 로그인 후 첫 화면(운영 관리 앱 관리)의 이동 대상입니다. 비우면 선택지를 숨기고 예전 주소는 404 화면, 관리자 첫 화면은 대시보드입니다. */
  readonly VITE_OPS_URL?: string
}
