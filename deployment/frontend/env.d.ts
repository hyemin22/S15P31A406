/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** 운영 관리 주소(https). 관리자가 내 정보 화면에서 고르는 선택지와 운영 관리로 옮긴 예전 주소(/admin/users)의 이동 대상입니다. 비우면 선택지를 숨기고 예전 주소는 404 화면입니다. */
  readonly VITE_OPS_URL?: string
}
