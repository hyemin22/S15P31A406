import { createSSRApp } from 'vue'
import { renderToString } from 'vue/server-renderer'
import ErrorPage from './ErrorPage.vue'
import { errorPages, gatewayNotFoundPage, type ErrorStatus } from './error-pages'

export async function renderErrorPages() {
  return Promise.all(
    Object.keys(errorPages).map(async (key) => {
      const status = Number(key) as ErrorStatus
      const body = await renderToString(
        createSSRApp(ErrorPage, { status, homeUrl: '__GSCODE_HOME_URL__' }),
      )
      return { status, title: errorPages[status].title, body }
    }),
  )
}

export async function renderGatewayNotFoundPage() {
  const body = await renderToString(
    createSSRApp(ErrorPage, { gateway: true, homeUrl: '__GSCODE_HOME_URL__' }),
  )
  return { status: 404, title: gatewayNotFoundPage.title, body }
}
