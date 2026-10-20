import type { RouteLocationNormalized } from 'vue-router'
import type { createSession } from './session'

export async function checkAccess(
  session: ReturnType<typeof createSession>,
  to: Pick<RouteLocationNormalized, 'name' | 'meta'>,
) {
  await session.ensure()
  if (to.meta.requiresAuth && !session.info.value) return { name: 'auth', replace: true }
  if (to.meta.adminOnly && !session.info.value?.roles.includes('ADMIN')) {
    return { name: 'forbidden', replace: true }
  }
  if ((to.name === 'auth' || to.name === 'auth-callback') && session.info.value) {
    return {
      name: session.info.value.roles.includes('ADMIN') ? 'user-management' : 'account',
      replace: true,
    }
  }
  return true
}
