import type { RouteLocationNormalized, RouteMeta } from 'vue-router'
import type { createSession } from './session'

export function hasRequiredRole(roles: string[], meta: RouteMeta) {
  return (
    (!meta.adminOnly || roles.includes('ADMIN')) &&
    (!meta.reviewOnly || roles.some((role) => role === 'REVIEWER' || role === 'ADMIN'))
  )
}

export async function checkAccess(
  session: ReturnType<typeof createSession>,
  to: Pick<RouteLocationNormalized, 'name' | 'meta'>,
) {
  if (to.meta.publicError) return true
  await session.ensure()
  if (to.meta.requiresAuth && !session.info.value) return { name: 'auth', replace: true }
  if (!hasRequiredRole(session.info.value?.roles ?? [], to.meta)) {
    return { name: 'forbidden', replace: true }
  }
  if ((to.name === 'auth' || to.name === 'auth-callback') && session.info.value) {
    return {
      name: session.info.value.roles.includes('ADMIN') ? 'user-management' : 'dashboard',
      replace: true,
    }
  }
  return true
}
