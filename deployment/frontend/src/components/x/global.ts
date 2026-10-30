// 전역 함수 $alert · $confirm · $loading · $toast와 modal()을 둡니다.
// 화면 코드는 useGlobal()로 꺼내 쓰고, 템플릿에서는 $alert처럼 전역 속성으로도 부를 수 있습니다.
import {
  createApp,
  defineComponent,
  h,
  inject,
  markRaw,
  provide,
  reactive,
  shallowRef,
  type App,
  type AppContext,
  type Component,
  type InjectionKey,
} from 'vue'
import type { XButtonColor, XToastColor } from './shared'

export interface XDialogState {
  id: number
  kind: 'alert' | 'confirm'
  title: string
  message: string
  okText: string
  cancelText: string
  okColor: XButtonColor
  resolve: (ok: boolean) => void
}

export interface XToastState {
  id: number
  text: string
  color: XToastColor
  icon?: string
}

export interface XModalState {
  id: number
  component: Component
  props: Record<string, unknown>
  title?: string
  size: 'small' | 'medium' | 'large' | 'xlarge'
  persistent: boolean
  resolve: (value: XModalResult) => void
}

export interface XModalResult<T = unknown> {
  /** 확인으로 닫았으면 true */
  result: boolean
  payload?: T
  /** 닫힌 이유: ok · cancel · dismiss(바깥 클릭·Esc·닫기 버튼) */
  reason: 'ok' | 'cancel' | 'dismiss'
}

export const xGlobalState = reactive({
  dialogs: [] as XDialogState[],
  toasts: [] as XToastState[],
  modals: [] as XModalState[],
  loadingCount: 0,
})

let nextId = 0
let layerMounted = false
let appContext: AppContext | null = null
const layerComponent = shallowRef<Component | null>(null)

/** 전역 함수를 그릴 층은 처음 부를 때 body에 따로 띄웁니다. */
function ensureLayer() {
  if (layerMounted || typeof document === 'undefined' || !layerComponent.value) return
  layerMounted = true
  const host = document.createElement('div')
  host.className = 'x-global-layer'
  document.body.appendChild(host)
  const layer = createApp(layerComponent.value)
  if (appContext) {
    // 화면 앱의 라우터·전역 컴포넌트를 모달 안에서도 쓰게 합니다.
    Object.assign(layer._context.components, appContext.components)
    Object.assign(layer._context.provides, appContext.provides)
    Object.assign(layer.config.globalProperties, appContext.config.globalProperties)
  }
  layer.mount(host)
}

export function registerGlobalLayer(component: Component, app?: App) {
  layerComponent.value = markRaw(component)
  if (app) appContext = app._context
}

/** 테스트에서 층을 다시 띄울 수 있게 상태를 비웁니다. */
export function resetGlobalLayer() {
  xGlobalState.dialogs.splice(0)
  xGlobalState.toasts.splice(0)
  xGlobalState.modals.splice(0)
  xGlobalState.loadingCount = 0
  document.querySelectorAll('.x-global-layer').forEach((node) => node.remove())
  layerMounted = false
}

interface DialogOptions {
  title?: string
  okText?: string
  cancelText?: string
  /** 되돌릴 수 없는 확인은 error */
  okColor?: XButtonColor
}

function openDialog(kind: 'alert' | 'confirm', message: string, options: DialogOptions = {}) {
  ensureLayer()
  return new Promise<boolean>((resolve) => {
    const id = ++nextId
    xGlobalState.dialogs.push({
      id,
      kind,
      message,
      title: options.title ?? (kind === 'alert' ? '알림' : '확인'),
      okText: options.okText ?? '확인',
      cancelText: options.cancelText ?? '취소',
      okColor: options.okColor ?? 'primary',
      resolve: (ok) => {
        const index = xGlobalState.dialogs.findIndex((dialog) => dialog.id === id)
        if (index >= 0) xGlobalState.dialogs.splice(index, 1)
        resolve(ok)
      },
    })
  })
}

/** 확인 버튼 하나짜리 알림. 정보 전달에는 모달을 씁니다. */
export async function alert(message: string, options?: DialogOptions): Promise<void> {
  await openDialog('alert', message, options)
}

/** 취소/확인 분기 */
export function confirm(message: string, options?: DialogOptions): Promise<boolean> {
  return openDialog('confirm', message, options)
}

const TOAST_DURATION_MS = 3000

/** 잠깐 뜨는 피드백. 색은 blue · warning · success · error */
export function notify(
  input: string | { text: string; color?: XToastColor; icon?: string; duration?: number },
) {
  ensureLayer()
  const options = typeof input === 'string' ? { text: input } : input
  const id = ++nextId
  xGlobalState.toasts.push({ id, text: options.text, color: options.color ?? 'blue', icon: options.icon })
  setTimeout(() => {
    const index = xGlobalState.toasts.findIndex((toast) => toast.id === id)
    if (index >= 0) xGlobalState.toasts.splice(index, 1)
  }, options.duration ?? TOAST_DURATION_MS)
}

/** 감싼 비동기 함수가 끝날 때까지 전역 로딩을 보입니다. 감싼 함수를 호출해야 실행됩니다. */
export function loading<A extends unknown[], R>(fn: (...args: A) => Promise<R>) {
  return async (...args: A): Promise<R> => {
    ensureLayer()
    xGlobalState.loadingCount += 1
    try {
      return await fn(...args)
    } finally {
      xGlobalState.loadingCount -= 1
    }
  }
}

interface ModalOptions {
  props?: Record<string, unknown> & {
    size?: XModalState['size']
    title?: string
    persistent?: boolean
  }
}

/** 컴포넌트를 모달로 엽니다. 안쪽 컴포넌트는 useModal().close(true, payload)로 닫습니다. */
export function modal<T = unknown>(component: Component, options: ModalOptions = {}): Promise<XModalResult<T>> {
  ensureLayer()
  const { size = 'medium', title, persistent = false, ...props } = options.props ?? {}
  return new Promise((resolve) => {
    const id = ++nextId
    xGlobalState.modals.push({
      id,
      component: markRaw(component),
      props,
      title,
      size,
      persistent,
      resolve: (value) => {
        const index = xGlobalState.modals.findIndex((item) => item.id === id)
        if (index >= 0) xGlobalState.modals.splice(index, 1)
        resolve(value as XModalResult<T>)
      },
    })
  })
}

export interface XModalContext {
  close: (result: boolean, payload?: unknown) => void
}

export const X_MODAL_KEY: InjectionKey<XModalContext> = Symbol('x-modal')

/** modal()로 연 컴포넌트 안에서 창을 닫습니다. */
export function useModal(): XModalContext {
  const context = inject(X_MODAL_KEY, null)
  if (!context) throw new Error('useModal()은 modal()로 연 컴포넌트 안에서만 씁니다.')
  return context
}

export function useGlobal() {
  return { alert, confirm, loading, notify }
}

/** modal()로 연 컴포넌트에 닫기 통로를 주고 그립니다. */
export const XModalHost = defineComponent({
  name: 'XModalHost',
  props: {
    state: { type: Object as () => XModalState, required: true },
  },
  setup(props) {
    provide(X_MODAL_KEY, {
      close: (result: boolean, payload?: unknown) =>
        props.state.resolve({ result, payload, reason: result ? 'ok' : 'cancel' }),
    })
    return () => h(props.state.component, props.state.props)
  },
})
