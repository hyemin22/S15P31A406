<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { LayoutDashboardIcon } from '@lucide/vue'
import { getDashboard, listProjects } from '@/api/project'
import { appViewRoute, type AppEnvironment } from '@/lib/appFrame'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'

interface AppLink {
  projectId: number
  name: string
  environment: AppEnvironment
}
const route = useRoute()
const apps = ref<AppLink[]>([])
const loading = ref(false)
const failed = ref(false)
let generation = 0
let loadedAt = 0
const activeId = computed(() =>
  route.name === 'app-viewer' ? Number(route.params.projectId) : null,
)

async function load(force = false) {
  if (!force && (loading.value || Date.now() - loadedAt < 15_000)) return
  const version = ++generation
  loading.value = true
  failed.value = false
  const links = new Map<number, AppLink>()
  const [published, owned] = await Promise.allSettled([
    (async () => {
      const result: AppLink[] = []
      for (let page = 1; ; page++) {
        const batch = await listProjects({ status: ['OPERATING'], sort: 'NAME', page, size: 100 })
        result.push(
          ...batch.data
            .filter((app) => app.status === 'OPERATING')
            .map((app) => ({
              projectId: app.projectId,
              name: app.name,
              environment: 'live' as const,
            })),
        )
        if (page * 100 >= batch.totalCount || batch.data.length === 0) return result
      }
    })(),
    getDashboard(),
  ])
  if (version !== generation) return
  if (owned.status === 'fulfilled') {
    for (const app of owned.value.projects) {
      if (app.devDeployed && ['DEVELOPING', 'OPERATING'].includes(app.status))
        links.set(app.projectId, {
          projectId: app.projectId,
          name: app.name,
          environment: 'preview',
        })
    }
  }
  if (published.status === 'fulfilled')
    for (const app of published.value) links.set(app.projectId, app)
  apps.value = [...links.values()].sort((a, b) => a.name.localeCompare(b.name, 'ko'))
  failed.value = published.status === 'rejected' || owned.status === 'rejected'
  loading.value = false
  loadedAt = Date.now()
}

onMounted(() => void load())
onBeforeUnmount(() => generation++)
watch(
  () => route.fullPath,
  (_to, from) => void load(from.includes('/dev-deploy')),
)
</script>

<template>
  <!-- md 미만에서는 주 메뉴가 가로 한 줄이므로 제목을 숨기고 앱을 메뉴 항목처럼 가로로 늘어놓습니다. -->
  <section
    aria-label="배포된 앱"
    class="flex min-w-0 shrink-0 items-center gap-0.5 border-x px-1 md:mt-3 md:block md:border-x-0 md:border-t md:px-0 md:pt-2"
  >
    <h2
      class="hidden px-3 pt-2 pb-1 text-xs leading-[18px] font-medium text-muted-foreground md:block"
    >
      배포된 앱
    </h2>
    <p
      v-if="loading && !apps.length"
      class="px-3 py-2 text-caption whitespace-nowrap text-muted-foreground md:whitespace-normal"
    >
      앱을 불러오는 중…
    </p>
    <div class="flex gap-0.5 md:max-h-80 md:flex-col md:overflow-y-auto">
      <RouterLink
        v-for="app in apps"
        :key="app.projectId"
        :to="appViewRoute(app.projectId, app.environment)"
        :aria-current="activeId === app.projectId ? 'page' : undefined"
        :class="
          cn(
            'flex h-11 min-h-10 min-w-0 shrink-0 items-center gap-2 rounded-lg px-3 py-2 text-caption whitespace-nowrap hover:bg-sidebar-accent md:h-auto md:shrink md:whitespace-normal',
            activeId === app.projectId
              ? 'bg-sidebar-accent font-semibold text-sidebar-accent-foreground'
              : 'text-sidebar-foreground',
          )
        "
      >
        <LayoutDashboardIcon class="size-4 shrink-0" aria-hidden="true" />
        <span class="max-w-40 min-w-0 flex-1 truncate md:max-w-none" :title="app.name">{{
          app.name
        }}</span>
        <span
          v-if="app.environment === 'preview'"
          class="shrink-0 rounded bg-warning-soft px-1.5 py-0.5 text-[11px] text-warning-soft-foreground"
          >확인용</span
        >
      </RouterLink>
    </div>
    <p
      v-if="!loading && !failed && !apps.length"
      class="px-3 py-2 text-caption whitespace-nowrap text-muted-foreground md:whitespace-normal"
    >
      배포된 앱이 없습니다.
    </p>
    <div
      v-if="failed"
      class="flex items-center gap-2 px-3 py-2 text-caption whitespace-nowrap text-muted-foreground md:block md:whitespace-normal"
    >
      <p>일부 앱 목록을 불러오지 못했어요.</p>
      <Button variant="link" size="sm" class="h-auto px-0" @click="load(true)"
        >다시 불러오기</Button
      >
    </div>
  </section>
</template>
