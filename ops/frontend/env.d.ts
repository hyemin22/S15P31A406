/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** 인증 서버 주소(https). 비우면 로그인을 확인하지 않습니다(로컬 npm run dev). */
  readonly VITE_AUTH_BASE_URL?: string
  /** 로그인 화면이 있는 배포 포털 주소(https). */
  readonly VITE_PORTAL_URL?: string
}
