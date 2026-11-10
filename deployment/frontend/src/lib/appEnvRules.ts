// 앱 환경 변수 이름 규칙. 백엔드 AppEnvRules.kt와 같은 목록 · 문구입니다.
// 서버(ENV-02)가 다시 확인하므로 여기서는 저장 전에 빨리 알려 주는 용도입니다. 규칙을 바꾸면 두 곳을 함께 고칩니다.
// 플랫폼이 넣는 값이나 런타임 설정과 겹치는 이름은 쓸 수 없습니다.

/** 대문자로 시작하고 대문자 · 숫자 · 밑줄만, 64자까지 */
export const ENV_KEY_PATTERN = /^[A-Z][A-Z0-9_]{0,63}$/

export const RESERVED_ENV_KEY_PREFIXES = [
  'GSCODE_',
  'AWS_',
  'KUBERNETES_',
  'SPRING_',
  'JAVA_',
  'LOGGING_',
  'SERVER_',
  'MANAGEMENT_',
  'LD_',
] as const

/** SERVER_PORT 같은 이름은 접두사(SERVER_)로 막고, 런타임이 실행 옵션으로 읽는 이름(JDK_JAVA_OPTIONS 등)은 이름으로 막습니다. */
export const RESERVED_ENV_KEYS = [
  'PATH',
  'HOME',
  'HOSTNAME',
  'PORT',
  'DB_HOST',
  'DB_USER',
  'JDK_JAVA_OPTIONS',
  'CATALINA_OPTS',
  'NODE_OPTIONS',
] as const

/** 이름에 문제가 있으면 화면에 보여 줄 이유(서버와 같은 문구)를, 없으면 null을 돌려줍니다. */
export function envKeyProblem(key: string): string | null {
  if (!ENV_KEY_PATTERN.test(key)) {
    return '대문자로 시작하고 대문자·숫자·밑줄(_)만 써서 64자 이하로 입력해 주세요.'
  }
  if ((RESERVED_ENV_KEYS as readonly string[]).includes(key)) {
    return '플랫폼이 쓰는 이름이라 등록할 수 없습니다.'
  }
  const prefix = RESERVED_ENV_KEY_PREFIXES.find((reserved) => key.startsWith(reserved))
  if (prefix) return `${prefix}로 시작하는 이름은 플랫폼이 쓰므로 등록할 수 없습니다.`
  return null
}

/** 값의 UTF-8 바이트 수. 서버의 값 크기 제한(maxValueBytes)과 같은 기준입니다. */
export function utf8ByteLength(value: string): number {
  return new TextEncoder().encode(value).length
}
