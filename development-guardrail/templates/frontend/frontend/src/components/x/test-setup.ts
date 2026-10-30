// vitest setupFiles: 화면 테스트에서도 <x-button>처럼 전역 등록한 컴포넌트를 그립니다.
import { config } from '@vue/test-utils'
import { afterEach } from 'vitest'
import { XComponents } from './index'
import { resetGlobalLayer } from './global'

config.global.plugins = [...(config.global.plugins ?? []), XComponents]

afterEach(() => {
  // node 환경 테스트(빌드 결과 검사 등)에는 document가 없습니다.
  if (typeof document !== 'undefined') resetGlobalLayer()
})
