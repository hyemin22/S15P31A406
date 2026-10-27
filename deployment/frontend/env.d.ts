/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** 운영 관리 주소(https). 운영 관리로 옮긴 예전 주소(/admin/users)를 그리로 보냅니다. 비우면 404 화면입니다. */
  readonly VITE_OPS_URL?: string
}
