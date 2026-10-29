// 확인용 주소의 첫 화면을 찍어 WebP를 표준 출력으로 내보냅니다(S15P31A406-261·361, ADR 0029). 로그는 표준 오류로 씁니다.
// Playwright는 WebP로 찍지 못하므로 PNG로 찍고 같은 Chromium의 canvas로 바꿉니다. 바꾸지 못하면 예전처럼 JPEG를 냅니다.
// 환경 변수
// - TARGET_URL: 확인용 주소(https://<도메인>.dev.<기본 도메인>/)
// - CAPTURE_TOKEN: 그 호스트에서만 10분 쓸 수 있는 촬영 토큰. 같은 출처 요청에만 Authorization으로 붙이고 다른 출처 요청은 막습니다.
// - THUMBNAIL_HOST_RESOLVER_RULES: (로컬 전용) Chromium 호스트 매핑. 예: MAP *.gscode.localhost host.docker.internal
//
// 앱 주소는 문서 이동에 플랫폼 머리말(ADR 0024)을 주고 앱은 그 안의 iframe으로 그립니다. 머리말을 빼고 iframe(앱) 영역만 찍습니다.
// 머리말이 없으면(Fetch Metadata를 보지 않는 환경) 화면 전체를 찍습니다.
import { chromium } from 'playwright-core'

const WIDTH = 1280
const HEIGHT = 800
/** 머리말 높이(넓은 화면 59px). 창을 그만큼 키워 iframe이 1280x800이 되게 합니다. */
const SHELL_HEADER = 59
/** WebP·JPEG 품질(0~1). */
const QUALITY = 0.8

const log = (message) => process.stderr.write(`[thumbnail] ${message}\n`)

const target = new URL(process.env.TARGET_URL ?? '')
const token = process.env.CAPTURE_TOKEN ?? ''
if (!token) throw new Error('CAPTURE_TOKEN이 필요합니다.')
const rules = process.env.THUMBNAIL_HOST_RESOLVER_RULES?.trim()

const browser = await chromium.launch({ args: rules ? [`--host-resolver-rules=${rules}`] : [] })
try {
  const context = await browser.newContext({
    viewport: { width: WIDTH, height: HEIGHT + SHELL_HEADER },
    deviceScaleFactor: 1,
    locale: 'ko-KR',
    timezoneId: 'Asia/Seoul',
    serviceWorkers: 'block',
    // 로컬 E2E(*.gscode.localhost)는 mkcert 인증서라 컨테이너가 믿지 못합니다. 운영 주소는 늘 인증서를 확인합니다.
    ignoreHTTPSErrors: target.hostname.endsWith('.localhost'),
  })
  // 토큰은 확인용 주소와 같은 출처에만 보냅니다. 앱이 외부 주소를 부르면 토큰이 새지 않게 막습니다(사내 표준상 외부 CDN을 쓰지 않음).
  await context.route('**/*', async (route) => {
    const url = new URL(route.request().url())
    if (url.origin !== target.origin) {
      await route.abort('blockedbyclient')
      return
    }
    await route.continue({ headers: { ...route.request().headers(), authorization: `Bearer ${token}` } })
  })
  const page = await context.newPage()
  const response = await page.goto(target.href, { waitUntil: 'load', timeout: 60_000 })
  if (!response?.ok()) throw new Error(`첫 화면을 열지 못했습니다(HTTP ${response?.status() ?? '응답 없음'}).`)

  const frame = await page.waitForSelector('iframe', { timeout: 5_000 }).catch(() => null)
  const app = (await frame?.contentFrame()) ?? page.mainFrame()
  await app.waitForLoadState('load', { timeout: 30_000 })
  // 화면이 데이터를 받아 그릴 시간을 줍니다. 요청이 계속 이어지는 앱도 있어 기다리다 실패해도 찍습니다.
  await app.waitForLoadState('networkidle', { timeout: 20_000 }).catch(() => log('네트워크가 조용해지지 않아 그대로 찍습니다.'))
  await page.waitForTimeout(1_500)

  const area = frame ? '앱 영역' : '화면 전체'
  const capture = (options) =>
    frame ? frame.screenshot(options) : page.screenshot({ ...options, clip: { x: 0, y: 0, width: WIDTH, height: HEIGHT } })
  const png = await capture({ type: 'png' })
  let shot = await toWebp(png).catch((error) => {
    log(`WebP로 바꾸지 못해 JPEG로 찍습니다(${error.message}).`)
    return null
  })
  shot ??= await capture({ type: 'jpeg', quality: Math.round(QUALITY * 100) })
  log(`찍었습니다(${area}, ${isWebp(shot) ? 'WebP' : 'JPEG'}, ${shot.length}바이트).`)
  process.stdout.write(shot)
} finally {
  await browser.close()
}

/**
 * PNG를 WebP로 바꿉니다. 앱 페이지의 CSP·iframe·요청 가로채기에 영향받지 않게 새 컨텍스트의 빈 페이지(about:blank)에서
 * 네트워크 없이(Blob → createImageBitmap → canvas) 바꿉니다.
 */
async function toWebp(png) {
  const context = await browser.newContext()
  try {
    const page = await context.newPage()
    const dataUrl = await page.evaluate(
      async ({ base64, quality }) => {
        const bytes = Uint8Array.from(atob(base64), (c) => c.charCodeAt(0))
        const bitmap = await createImageBitmap(new Blob([bytes], { type: 'image/png' }))
        const canvas = document.createElement('canvas')
        canvas.width = bitmap.width
        canvas.height = bitmap.height
        canvas.getContext('2d').drawImage(bitmap, 0, 0)
        return canvas.toDataURL('image/webp', quality)
      },
      { base64: png.toString('base64'), quality: QUALITY },
    )
    // WebP를 만들지 못하는 브라우저는 PNG data URL을 돌려줍니다.
    const prefix = 'data:image/webp;base64,'
    if (!dataUrl.startsWith(prefix)) throw new Error(`브라우저가 ${dataUrl.slice(5, dataUrl.indexOf(';'))}로 만들었습니다`)
    const webp = Buffer.from(dataUrl.slice(prefix.length), 'base64')
    if (!isWebp(webp)) throw new Error('결과가 WebP가 아닙니다')
    return webp
  } finally {
    await context.close()
  }
}

function isWebp(bytes) {
  return bytes.length >= 12 && bytes.toString('latin1', 0, 4) === 'RIFF' && bytes.toString('latin1', 8, 12) === 'WEBP'
}
