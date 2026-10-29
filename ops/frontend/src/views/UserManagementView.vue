<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowRightIcon,
  LockKeyholeIcon,
  RefreshCwIcon,
  ShieldCheckIcon,
  UsersRoundIcon,
  XIcon,
} from '@lucide/vue'
import { ApiError, NETWORK_ERROR_STATUS, errorMessage } from '@/api/client'
import {
  USER_ROLES,
  changeUserRole,
  getMyMemberId,
  getUsers,
  isUserApiAvailable,
  type IdentityProvider,
  type ManagedUser,
  type UserRole,
} from '@/api/user'
import { formatDate, formatNumber } from '@/lib/format'
import { cn } from '@/lib/utils'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { RadioGroup, RadioGroupItem } from '@/components/ui/radio-group'
import {
  Table,
  TableBody,
  TableCell,
  TableEmpty,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import {
  AlertDialog,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
} from '@/components/ui/alert-dialog'
import ListPagination from '@/components/common/ListPagination.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import SkeletonTableRows from '@/components/common/skeleton/SkeletonTableRows.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'

const ROLE_LABEL: Record<UserRole, string> = {
  DEVELOPER: '현업자',
  REVIEWER: '승인자',
  ADMIN: '관리자',
}
const ROLE_DESCRIPTION: Record<UserRole, string> = {
  DEVELOPER: '프로젝트를 만들고 개발·공개 배포를 요청합니다.',
  REVIEWER: '공개 배포 요청을 검토하고 승인하거나 보완을 요청합니다.',
  ADMIN: '플랫폼을 운영하고 사용자와 역할을 관리합니다.',
}
const ROLE_BADGE_CLASS: Record<UserRole, string> = {
  DEVELOPER: '',
  REVIEWER: 'bg-info-soft text-info-soft-foreground',
  ADMIN: 'bg-brand-soft text-brand',
}
// 같은 사람이라도 회사·개발용 계정은 서로 다른 회원이라, 어느 테넌트로 로그인했는지 보여 줍니다(S15P31A406-366).
// 옛 형식이거나 지금 켜지지 않은 테넌트면 서버가 null을 줍니다.
const PROVIDER_BADGE: Record<IdentityProvider | 'UNKNOWN', { label: string; class: string }> = {
  CORP: { label: '회사', class: 'bg-brand-soft text-brand' },
  DEV: { label: '개발용', class: 'bg-warning-soft text-warning-soft-foreground' },
  UNKNOWN: { label: '알 수 없음', class: 'text-muted-foreground' },
}
const PAGE_SIZE = 10

const route = useRoute()
const router = useRouter()

function queryText(key: string): string {
  const value = route.query[key]
  return typeof value === 'string' ? value : ''
}

// 검색어·역할·페이지는 새로고침·공유 후에도 남도록 라우트 쿼리에 둡니다(code.md §3).
const listQuery = computed(() => ({
  keyword: queryText('keyword'),
  role: USER_ROLES.find((role) => role === queryText('role')) ?? null,
  page: Math.max(1, Math.floor(Number(queryText('page'))) || 1),
  size: PAGE_SIZE,
}))
const filtered = computed(() => listQuery.value.keyword !== '' || listQuery.value.role !== null)

/** 쿼리를 바꾸고 첫 페이지로 갑니다. 값이 비면 그 쿼리를 지웁니다. */
function updateQuery(changes: Record<string, string | undefined>) {
  const next: Record<string, string> = {}
  for (const [key, value] of Object.entries({ ...route.query, ...changes, page: undefined })) {
    if (typeof value === 'string' && value !== '') next[key] = value
  }
  router.replace({ query: next })
}

function goToPage(page: number) {
  router.replace({ query: { ...route.query, page: String(page) } })
}

const keyword = ref(listQuery.value.keyword)
watch(
  () => listQuery.value.keyword,
  (value) => (keyword.value = value),
)

function search() {
  updateQuery({ keyword: keyword.value.trim() || undefined })
}

function filterRole(role: UserRole | null) {
  updateQuery({ role: role ?? undefined })
}

function resetFilter() {
  router.replace({ query: {} })
}

const available = isUserApiAvailable()
const users = ref<ManagedUser[]>([])
const totalCount = ref(0)
const loading = ref(false)
const listError = ref<string | null>(null)
const notice = ref<string | null>(null)
const conflict = ref<string | null>(null)
const pageCount = computed(() => Math.max(1, Math.ceil(totalCount.value / PAGE_SIZE)))
const myMemberId = ref<number | null>(null)

// 본인 계정은 버튼을 막아 둡니다. 내 정보를 못 받아도 서버가 자기 역할 변경을 거절합니다(ERR-USER-04).
function isSelf(user: ManagedUser): boolean {
  return user.userId === myMemberId.value
}

// 조건을 빠르게 바꿀 때 늦게 온 이전 응답이 목록을 덮지 않게 마지막 요청만 반영합니다.
let listSeq = 0

async function loadList() {
  if (!available) return
  const seq = ++listSeq
  loading.value = true
  try {
    const result = await getUsers(listQuery.value)
    if (seq !== listSeq) return
    totalCount.value = result.totalCount
    listError.value = null
    // 마지막 페이지의 사용자가 줄어 빈 페이지가 되면 마지막 페이지로 옮깁니다.
    if (result.items.length === 0 && listQuery.value.page > pageCount.value) {
      goToPage(pageCount.value)
      return
    }
    users.value = result.items
  } catch (error) {
    if (seq !== listSeq) return
    users.value = []
    totalCount.value = 0
    listError.value = errorMessage(error)
  } finally {
    if (seq === listSeq) loading.value = false
  }
}

watch(listQuery, loadList, { immediate: true })
if (available) {
  getMyMemberId()
    .then((memberId) => (myMemberId.value = memberId))
    .catch(() => undefined)
}

const target = ref<ManagedUser | null>(null)
const selectedRole = ref<UserRole>('DEVELOPER')
const saving = ref(false)
const changeError = ref<string | null>(null)

function openChange(user: ManagedUser) {
  if (isSelf(user)) return
  target.value = user
  selectedRole.value = user.role
  changeError.value = null
  notice.value = null
  conflict.value = null
}

function onDialogOpen(open: boolean) {
  if (!open && !saving.value) target.value = null
}

function selectRole(value: unknown) {
  const role = USER_ROLES.find((item) => item === value)
  if (role) selectedRole.value = role
}

function changeErrorText(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.code === 'ERR-USER-04') return '자신의 역할은 변경할 수 없습니다.'
    if (error.status === NETWORK_ERROR_STATUS) {
      return '변경 결과를 확인하지 못했습니다. 창을 닫고 목록을 새로고침해 현재 역할을 확인해 주세요.'
    }
  }
  return errorMessage(error, '사용자를 찾을 수 없습니다. 목록을 새로고침해 주세요.')
}

async function save() {
  const user = target.value
  if (!user || saving.value || selectedRole.value === user.role) return
  saving.value = true
  changeError.value = null
  try {
    await changeUserRole(user.userId, selectedRole.value)
    notice.value = `${user.name}님의 역할을 ‘${ROLE_LABEL[selectedRole.value]}’로 변경했습니다. 해당 사용자는 다시 로그인해야 합니다.`
    target.value = null
    await loadList()
  } catch (error) {
    // 409(마지막 관리자 등)는 대화상자를 닫고 위쪽에 알린 뒤 다시 불러옵니다(api.md §4).
    if (error instanceof ApiError && error.status === 409) {
      target.value = null
      conflict.value =
        error.code === 'ERR-USER-05'
          ? '마지막 관리자의 역할은 변경할 수 없습니다. 다른 사용자를 먼저 관리자로 지정해 주세요.'
          : error.message
      await loadList()
      return
    }
    changeError.value = changeErrorText(error)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <PageHeader title="사용자 · 역할">
    <template #description>
      <p class="text-caption text-muted-foreground">
        플랫폼 구성원을 확인하고 업무에 맞는 역할을 부여합니다.
      </p>
    </template>
    <template #actions>
      <Button variant="secondary" :disabled="!available || loading || saving" @click="loadList">
        <RefreshCwIcon :class="cn(loading && 'animate-spin')" aria-hidden="true" />
        새로고침
      </Button>
    </template>
  </PageHeader>

  <p
    v-if="!available"
    class="rounded-lg bg-warning-soft px-4 py-3 text-warning-soft-foreground"
    role="alert"
  >
    인증 서버 주소(VITE_AUTH_BASE_URL)가 없어 사용자 목록을 불러올 수 없습니다. 로그인 확인을 켠
    환경에서 열어 주세요.
  </p>

  <div class="grid gap-3 lg:grid-cols-3" role="list" aria-label="역할 안내">
    <div
      v-for="role in USER_ROLES"
      :key="role"
      role="listitem"
      class="flex gap-3 rounded-xl bg-card p-4 ring-1 ring-border ring-inset"
    >
      <span
        class="grid size-9 shrink-0 place-items-center rounded-lg bg-brand-soft text-brand"
        aria-hidden="true"
      >
        <ShieldCheckIcon v-if="role === 'ADMIN'" class="size-4" />
        <UsersRoundIcon v-else class="size-4" />
      </span>
      <div>
        <p class="font-bold">{{ ROLE_LABEL[role] }}</p>
        <p class="mt-1 text-caption text-muted-foreground">{{ ROLE_DESCRIPTION[role] }}</p>
      </div>
    </div>
  </div>

  <p
    v-if="notice"
    class="flex items-start gap-3 rounded-lg bg-success-soft px-4 py-3 text-success-soft-foreground"
    role="status"
  >
    <ShieldCheckIcon class="mt-0.5 size-4 shrink-0" aria-hidden="true" />
    <span class="flex-1">{{ notice }}</span>
    <Button variant="ghost" size="icon-xs" aria-label="완료 알림 닫기" @click="notice = null">
      <XIcon aria-hidden="true" />
    </Button>
  </p>
  <p
    v-if="conflict"
    class="rounded-lg bg-danger-soft px-4 py-3 text-danger-soft-foreground"
    role="alert"
  >
    {{ conflict }}
  </p>

  <SectionCard title="사용자" body-class="p-0">
    <template #actions>
      <div class="flex flex-wrap items-center gap-2">
        <div class="flex flex-wrap gap-1" role="group" aria-label="역할 필터">
          <Button
            size="sm"
            :variant="listQuery.role === null ? 'secondary' : 'ghost'"
            :aria-pressed="listQuery.role === null"
            :disabled="saving"
            @click="filterRole(null)"
          >
            전체
          </Button>
          <Button
            v-for="role in USER_ROLES"
            :key="role"
            size="sm"
            :variant="listQuery.role === role ? 'secondary' : 'ghost'"
            :aria-pressed="listQuery.role === role"
            :disabled="saving"
            @click="filterRole(role)"
          >
            {{ ROLE_LABEL[role] }}
          </Button>
        </div>
        <form class="flex items-center gap-2" role="search" @submit.prevent="search">
          <Input
            v-model="keyword"
            class="h-9 w-48 bg-card"
            aria-label="이름 또는 사번 검색"
            placeholder="이름 또는 사번"
            :maxlength="100"
          />
          <Button type="submit" variant="secondary" size="sm" :disabled="saving">검색</Button>
        </form>
      </div>
    </template>

    <div
      class="flex items-center justify-between gap-3 px-6 py-3 text-caption text-muted-foreground"
      aria-live="polite"
    >
      <span v-if="loading">사용자를 불러오는 중입니다</span>
      <span v-else-if="!listError && available">
        {{ filtered ? '검색 결과' : '등록 사용자' }}
        <b class="font-semibold text-foreground">{{ formatNumber(totalCount) }}명</b>
      </span>
      <span v-else />
      <Button v-if="filtered" variant="ghost" size="sm" @click="resetFilter">
        필터 초기화
        <XIcon aria-hidden="true" />
      </Button>
    </div>

    <p v-if="listError" class="px-6 pb-4 text-danger" role="alert">{{ listError }}</p>

    <Table :aria-busy="loading">
      <TableHeader>
        <TableRow>
          <TableHead>사용자</TableHead>
          <TableHead>사번</TableHead>
          <TableHead>로그인</TableHead>
          <TableHead>역할</TableHead>
          <TableHead>상태</TableHead>
          <TableHead>가입일</TableHead>
          <TableHead class="text-right">관리</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody :class="cn(loading && users.length > 0 && 'opacity-50')">
        <TableRow v-for="user in users" :key="user.userId">
          <TableCell>
            <div class="flex items-center gap-2 font-bold">
              {{ user.name }}
              <Badge v-if="isSelf(user)" variant="secondary">나</Badge>
            </div>
            <div class="text-caption text-muted-foreground">{{ user.email }}</div>
          </TableCell>
          <TableCell>{{ user.employeeNo }}</TableCell>
          <TableCell>
            <Badge
              variant="secondary"
              :class="PROVIDER_BADGE[user.identityProvider ?? 'UNKNOWN'].class"
            >
              {{ PROVIDER_BADGE[user.identityProvider ?? 'UNKNOWN'].label }}
            </Badge>
          </TableCell>
          <TableCell>
            <Badge variant="secondary" :class="ROLE_BADGE_CLASS[user.role]">
              {{ ROLE_LABEL[user.role] }}
            </Badge>
          </TableCell>
          <TableCell>
            <StatusBadge :tone="user.status === 'ACTIVE' ? 'success' : 'neutral'">
              {{ user.status === 'ACTIVE' ? '활성' : '비활성' }}
            </StatusBadge>
          </TableCell>
          <TableCell class="text-muted-foreground">{{ formatDate(user.createdAt) }}</TableCell>
          <TableCell class="text-right">
            <Button
              variant="secondary"
              size="sm"
              :disabled="isSelf(user) || loading || saving"
              :aria-label="`${user.name} 역할 변경`"
              :title="isSelf(user) ? '자신의 역할은 변경할 수 없습니다.' : undefined"
              @click="openChange(user)"
            >
              <LockKeyholeIcon v-if="isSelf(user)" aria-hidden="true" />
              {{ isSelf(user) ? '본인 계정' : '역할 변경' }}
            </Button>
          </TableCell>
        </TableRow>
        <!-- 「사용자를 불러오는 중입니다」를 위에서 이미 알리므로 스켈레톤은 모양만 보여 줍니다. -->
        <SkeletonTableRows
          v-if="loading && !listError && users.length === 0"
          :columns="7"
          label=""
        />
        <TableEmpty
          v-else-if="available && !loading && !listError && users.length === 0"
          :colspan="7"
        >
          {{
            filtered
              ? '검색 결과가 없습니다. 검색어나 역할 필터를 바꿔 보세요.'
              : '아직 등록된 사용자가 없습니다. 회사 계정으로 처음 로그인하면 자동으로 등록됩니다.'
          }}
        </TableEmpty>
      </TableBody>
    </Table>
    <div class="flex flex-wrap items-center justify-between gap-3 border-t px-6 py-3 text-caption">
      <span class="text-muted-foreground">
        최초 로그인 시 현업자로 등록됩니다. 자신의 역할은 변경할 수 없습니다.
      </span>
      <ListPagination
        :page="listQuery.page"
        :page-count="pageCount"
        :disabled="loading || saving"
        @change="goToPage"
      />
    </div>
  </SectionCard>

  <AlertDialog :open="target !== null" @update:open="onDialogOpen">
    <AlertDialogContent class="sm:max-w-[500px]">
      <AlertDialogHeader>
        <AlertDialogTitle class="text-lg font-bold">사용자 역할 변경</AlertDialogTitle>
        <AlertDialogDescription>
          <b class="text-foreground">{{ target?.name }}</b
          >님에게 부여할 역할을 선택하세요.
        </AlertDialogDescription>
      </AlertDialogHeader>
      <div v-if="target" class="rounded-lg bg-muted px-4 py-3">
        <p class="flex items-center gap-2 text-caption text-muted-foreground">
          <span class="break-all">{{ target.email }}</span>
          <Badge
            variant="secondary"
            :class="PROVIDER_BADGE[target.identityProvider ?? 'UNKNOWN'].class"
          >
            {{ PROVIDER_BADGE[target.identityProvider ?? 'UNKNOWN'].label }}
          </Badge>
        </p>
        <p class="mt-1 flex items-center gap-2">
          {{ ROLE_LABEL[target.role] }}
          <ArrowRightIcon class="size-3.5" aria-label="변경 후" />
          <b>{{ ROLE_LABEL[selectedRole] }}</b>
        </p>
      </div>
      <RadioGroup
        :model-value="selectedRole"
        :disabled="saving"
        aria-label="새 역할"
        @update:model-value="selectRole"
      >
        <label
          v-for="role in USER_ROLES"
          :key="role"
          :for="`role-${role}`"
          :class="
            cn(
              'flex cursor-pointer items-center gap-3 rounded-lg p-4 ring-1 ring-border ring-inset hover:bg-muted',
              selectedRole === role && 'bg-primary/5 ring-2 ring-primary hover:bg-primary/5',
            )
          "
        >
          <RadioGroupItem :id="`role-${role}`" :value="role" />
          <span>
            <span class="block font-bold">{{ ROLE_LABEL[role] }}</span>
            <span class="mt-1 block text-caption text-muted-foreground">
              {{ ROLE_DESCRIPTION[role] }}
            </span>
          </span>
        </label>
      </RadioGroup>
      <p class="rounded-lg bg-warning-soft px-4 py-3 text-caption text-warning-soft-foreground">
        변경하면 대상 사용자의 기존 로그인이 종료됩니다. 새 역할을 사용하려면 다시 로그인해야
        합니다.
      </p>
      <p v-if="changeError" class="text-danger" role="alert">{{ changeError }}</p>
      <AlertDialogFooter>
        <AlertDialogCancel variant="secondary" :disabled="saving">취소</AlertDialogCancel>
        <Button :disabled="saving || selectedRole === target?.role" @click="save">
          {{ saving ? '변경 중…' : '역할 변경 적용' }}
        </Button>
      </AlertDialogFooter>
    </AlertDialogContent>
  </AlertDialog>
</template>
