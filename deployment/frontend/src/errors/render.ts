import { createSSRApp } from 'vue'
import { renderToString } from 'vue/server-renderer'
import { XComponents } from '@/components/x'
import ErrorPage from './ErrorPage.vue'
import { errorPages, gatewayNotFoundPage, type ErrorStatus } from './error-pages'

// 화면은 포털과 같이 x- 컴포넌트(x-button, x-icon)를 전역 등록해 그립니다. 스타일은 server-styles.ts로 따로 빌드합니다.
function render(props: Record<string, unknown>) {
  return renderToString(createSSRApp(ErrorPage, props).use(XComponents))
}

export async function renderErrorPages() {
  return Promise.all(
    Object.keys(errorPages).map(async (key) => {
      const status = Number(key) as ErrorStatus
      const body = await render({ status, homeUrl: '__GSCODE_HOME_URL__' })
      return { status, title: errorPages[status].title, body }
    }),
  )
}

export async function renderGatewayNotFoundPage() {
  const body = await render({ gateway: true, homeUrl: '__GSCODE_HOME_URL__' })
  return { status: 404, title: gatewayNotFoundPage.title, body }
}
