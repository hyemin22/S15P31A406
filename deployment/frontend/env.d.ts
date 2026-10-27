/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** 관리자가 내 정보 화면에서 고르는 운영 관리 주소(https). 비우면 그 선택지를 숨깁니다. */
  readonly VITE_OPS_URL?: string
}
