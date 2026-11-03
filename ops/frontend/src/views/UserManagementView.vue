<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError, NETWORK_ERROR_STATUS, errorMessage } from '@/api/client'
import {
  PROJECT_LIMIT_MAX,
  PROJECT_LIMIT_MIN,
  USER_ROLES,
  changeUserProjectLimit,
  changeUserRole,
  getMyMemberId,
  getUsers,
  isUserApiAvailable,
  type IdentityProvider,
  type ManagedUser,
  type UserRole,
} from '@/api/user'
import { formatDate, formatNumber } from '@/lib/format'
import type { XBadgeColor, XTableColumn } from '@/components/x'
import ListPagination from '@/components/common/ListPagination.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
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
const ROLE_BADGE_COLOR: Record<UserRole, XBadgeColor> = {
  DEVELOPER: 'neutral',
  REVIEWER: 'info',
  ADMIN: 'primary',
}
// 같은 사람이라도 회사·개발용 계정은 서로 다른 회원이라, 어느 테넌트로 로그인했는지 보여 줍니다(S15P31A406-366).
// 옛 형식이거나 지금 켜지지 않은 테넌트면 서버가 null을 줍니다.
const PROVIDER_BADGE: Record<IdentityProvider | 'UNKNOWN', { label: string; color: XBadgeColor }> =
  {
    CORP: { label: '회사', color: 'primary' },
    DEV: { label: '개발용', color: 'warning' },
    UNKNOWN: { label: '알 수 없음', color: 'disabled' },
  }

function providerBadge(user: ManagedUser) {
  return PROVIDER_BADGE[user.identityProvider ?? 'UNKNOWN']
}

// 샘플 그리드처럼 사용자(이름·이메일)만 칸 왼쪽에, 나머지 짧은 값은 가운데 맞춥니다.
const COLUMNS: XTableColumn[] = [
  { key: 'name', label: '사용자' },
  { key: 'employeeNo', label: '사번', align: 'center', nowrap: true },
  { key: 'department', label: '부서', align: 'center', nowrap: true },
  { key: 'identityProvider', label: '로그인', align: 'center', nowrap: true },
  { key: 'role', label: '역할', align: 'center', nowrap: true },
  { key: 'status', label: '상태', align: 'center', nowrap: true },
  { key: 'projectLimit', label: '프로젝트 상한', align: 'center', nowrap: true },
  { key: 'createdAt', label: '가입일', align: 'center', nowrap: true },
  { key: 'actions', label: '관리', align: 'center', nowrap: true },
]
const roleItems = USER_ROLES.map((role) => ({
  value: role,
  text: ROLE_LABEL[role],
  description: ROLE_DESCRIPTION[role],
}))
const ALL = 'ALL'
const ROLE_FILTER_ITEMS = [
  { value: ALL, text: '전체 역할' },
  ...USER_ROLES.map((role) => ({ value: role, text: ROLE_LABEL[role] })),
]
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
  return router.replace({ query: next })
}

function goToPage(page: number) {
  router.replace({ query: { ...route.query, page: String(page) } })
}

// 조회 영역의 조건은 고르는 동안 화면에만 두고 검색 버튼(Enter)을 누르면 한꺼번에 겁니다.
// 주소가 바뀌면 지금 걸린 조건으로 되돌립니다.
const draft = reactive({ keyword: '', role: ALL as string })
function syncDraft(query: typeof listQuery.value) {
  Object.assign(draft, { keyword: query.keyword, role: query.role ?? ALL })
}
watch(listQuery, syncDraft, { immediate: true })

async function search() {
  const before = route.fullPath
  await updateQuery({
    keyword: draft.keyword.trim() || undefined,
    role: draft.role === ALL ? undefined : draft.role,
  })
  // 조건이 그대로면 주소가 바뀌지 않아 다시 부르지 않으므로, 검색을 누르면 직접 다시 불러옵니다.
  if (route.fullPath === before) await loadList()
}

/** 초기화 버튼: 조건을 모두 풀고 바로 다시 불러옵니다. */
async function resetFilter() {
  await router.replace({ query: {} })
  // 이미 조건이 없어 주소가 그대로여도, 조회 칸이 처음 값으로 돌아간 것을 걸린 조건에 맞춥니다.
  syncDraft(listQuery.value)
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
      return '변경 결과를 확인하지 못했습니다. 창을 닫고 검색을 눌러 현재 역할을 확인해 주세요.'
    }
  }
  return errorMessage(error, '사용자를 찾을 수 없습니다. 검색을 눌러 목록을 다시 불러와 주세요.')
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

// 프로젝트 상한(USER-06)은 역할과 달리 로그인을 끝내지 않으므로 본인 계정도 바꿀 수 있습니다.
const limitTarget = ref<ManagedUser | null>(null)
const limitDraft = ref<number | string>('')
const limitError = ref<string | null>(null)

const limitValue = computed(() =>
  typeof limitDraft.value === 'number' ? limitDraft.value : Number.NaN,
)
const limitValid = computed(
  () =>
    Number.isInteger(limitValue.value) &&
    limitValue.value >= PROJECT_LIMIT_MIN &&
    limitValue.value <= PROJECT_LIMIT_MAX,
)

function openLimitChange(user: ManagedUser) {
  limitTarget.value = user
  limitDraft.value = user.projectLimit
  limitError.value = null
  notice.value = null
  conflict.value = null
}

function onLimitDialogOpen(open: boolean) {
  if (!open && !saving.value) limitTarget.value = null
}

async function saveLimit() {
  const user = limitTarget.value
  if (!user || saving.value || !limitValid.value || limitValue.value === user.projectLimit) return
  saving.value = true
  limitError.value = null
  try {
    await changeUserProjectLimit(user.userId, limitValue.value)
    notice.value = `${user.name}님의 프로젝트 상한을 ${limitValue.value}개로 변경했습니다. 다음 프로젝트 등록부터 적용됩니다.`
    limitTarget.value = null
    await loadList()
  } catch (error) {
    limitError.value =
      error instanceof ApiError && error.status === NETWORK_ERROR_STATUS
        ? '변경 결과를 확인하지 못했습니다. 창을 닫고 검색을 눌러 현재 상한을 확인해 주세요.'
        : errorMessage(error, '사용자를 찾을 수 없습니다. 검색을 눌러 목록을 다시 불러와 주세요.')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <PageHeader title="사용자 · 역할" />

  <p v-if="!available" class="user-notice user-notice--warning" role="alert">
    인증 서버 주소(VITE_AUTH_BASE_URL)가 없어 사용자 목록을 불러올 수 없습니다. 로그인 확인을 켠
    환경에서 열어 주세요.
  </p>

  <div class="role-guide" role="list" aria-label="역할 안내">
    <x-card v-for="role in USER_ROLES" :key="role" role="listitem" class="role-guide__item">
      <span class="role-guide__icon" aria-hidden="true">
        <x-icon :icon="role === 'ADMIN' ? 'shield-tick' : 'users-01'" size="sm" />
      </span>
      <div>
        <p class="hp-fw--bold">{{ ROLE_LABEL[role] }}</p>
        <p class="role-guide__description x-fc--secondary">{{ ROLE_DESCRIPTION[role] }}</p>
      </div>
    </x-card>
  </div>

  <p v-if="notice" class="user-notice user-notice--success" role="status">
    <x-icon icon="shield-tick" size="sm" class="user-notice__icon" />
    <span class="hp-grow">{{ notice }}</span>
    <x-icon-button
      icon="x-close"
      shape="borderless"
      size="xsmall"
      label="완료 알림 닫기"
      @click="notice = null"
    />
  </p>
  <p v-if="conflict" class="user-notice user-notice--error" role="alert">
    {{ conflict }}
  </p>

  <!-- 조건은 고르기만 하고 검색 버튼(Enter)을 누르면 한꺼번에 겁니다. -->
  <x-filter-box
    class="ops-filters"
    search-text="검색"
    :disabled="saving"
    hide-reset
    @search="search"
  >
    <template #actions>
      <x-icon-button
        class="ops-filters__reset"
        shape="border"
        icon="refresh-cw-01"
        label="초기화"
        :disabled="saving"
        @click="resetFilter"
      />
    </template>
    <x-filter-item label="검색어">
      <x-text-field
        v-model="draft.keyword"
        aria-label="이름·사번·부서·이메일 검색"
        placeholder="이름·사번·부서·이메일"
        :maxlength="100"
      />
    </x-filter-item>
    <x-filter-item label="역할">
      <x-dropdown v-model="draft.role" :items="ROLE_FILTER_ITEMS" aria-label="역할" />
    </x-filter-item>
  </x-filter-box>

  <SectionCard title="사용자">
    <x-box contents-gap="small">
      <x-action-bar>
        <template #left>
          <span aria-live="polite" class="x-fc--secondary">
            <span v-if="loading">사용자를 불러오는 중입니다</span>
            <span v-else-if="!listError && available">
              {{ filtered ? '검색 결과' : '등록 사용자' }}
              <b class="hp-fw--bold x-fc--primary">{{ formatNumber(totalCount) }}명</b>
            </span>
          </span>
        </template>
      </x-action-bar>

      <p v-if="listError" class="x-fc--error" role="alert">{{ listError }}</p>

      <!-- 「사용자를 불러오는 중입니다」를 위에서 이미 알리므로 로딩 행은 모양만 보여 줍니다. -->
      <x-table
        v-else-if="available"
        :columns="COLUMNS"
        :rows="users"
        row-key="userId"
        :loading="loading && users.length === 0"
        :aria-busy="loading"
        :class="{ 'user-table--stale': loading && users.length > 0 }"
        grid
        caption="사용자 목록"
      >
        <template #cell-name="{ row }">
          <div class="user-table__name">
            {{ row.name }}
            <x-badge v-if="isSelf(row)" size="small" text="나" />
          </div>
          <div class="x-fc--secondary">{{ row.email }}</div>
        </template>
        <template #cell-employeeNo="{ row }">
          <span :class="{ 'x-fc--secondary': !row.employeeNo }">{{ row.employeeNo || '—' }}</span>
        </template>
        <template #cell-department="{ row }">
          <span :class="{ 'x-fc--secondary': !row.department }">{{ row.department || '—' }}</span>
        </template>
        <template #cell-identityProvider="{ row }">
          <x-badge
            size="small"
            :color="providerBadge(row).color"
            :text="providerBadge(row).label"
          />
        </template>
        <template #cell-role="{ row }">
          <x-badge
            size="small"
            :color="ROLE_BADGE_COLOR[row.role as UserRole]"
            :text="ROLE_LABEL[row.role as UserRole]"
          />
        </template>
        <template #cell-status="{ row }">
          <StatusBadge :tone="row.status === 'ACTIVE' ? 'success' : 'disabled'">
            {{ row.status === 'ACTIVE' ? '활성' : '비활성' }}
          </StatusBadge>
        </template>
        <template #cell-projectLimit="{ row }">{{ row.projectLimit }}개</template>
        <template #cell-createdAt="{ row }">
          <span class="x-fc--secondary">{{ formatDate(row.createdAt) }}</span>
        </template>
        <template #cell-actions="{ row }">
          <div class="user-table__actions">
            <x-button
              size="small"
              :icon="isSelf(row) ? 'lock-keyhole-circle' : undefined"
              :text="isSelf(row) ? '본인 계정' : '역할 변경'"
              :disabled="isSelf(row) || loading || saving"
              :aria-label="`${row.name} 역할 변경`"
              :title="isSelf(row) ? '자신의 역할은 변경할 수 없습니다.' : undefined"
              @click="openChange(row)"
            />
            <x-button
              size="small"
              text="상한 변경"
              :disabled="loading || saving"
              :aria-label="`${row.name} 프로젝트 상한 변경`"
              @click="openLimitChange(row)"
            />
          </div>
        </template>
        <template #empty>
          {{
            filtered
              ? '검색 결과가 없습니다. 검색어나 역할 필터를 바꿔 보세요.'
              : '아직 등록된 사용자가 없습니다. 회사 계정으로 처음 로그인하면 자동으로 등록됩니다.'
          }}
        </template>
      </x-table>
    </x-box>

    <x-box auto-layout="row" justify="center">
      <ListPagination
        :page="listQuery.page"
        :page-count="pageCount"
        :disabled="loading || saving"
        @change="goToPage"
      />
    </x-box>
  </SectionCard>

  <x-modal
    :open="target !== null"
    alert
    title="사용자 역할 변경"
    size="medium"
    :closable="false"
    @update:open="onDialogOpen"
  >
    <x-box contents-gap="medium">
      <p class="x-fc--secondary">
        <b class="x-fc--base">{{ target?.name }}</b
        >님에게 부여할 역할을 선택하세요.
      </p>
      <div v-if="target" class="role-change">
        <p class="role-change__account x-fc--secondary">
          <span class="hp-break">{{ target.email }}</span>
          <x-badge
            size="small"
            :color="providerBadge(target).color"
            :text="providerBadge(target).label"
          />
        </p>
        <p class="role-change__roles">
          {{ ROLE_LABEL[target.role] }}
          <x-icon icon="arrow-right" size="xs" label="변경 후" />
          <b>{{ ROLE_LABEL[selectedRole] }}</b>
        </p>
      </div>
      <x-radio-field
        :model-value="selectedRole"
        :items="roleItems"
        vertical
        :disabled="saving"
        aria-label="새 역할"
        @update:model-value="selectRole"
      />
      <p class="user-notice user-notice--warning">
        변경하면 대상 사용자의 기존 로그인이 종료됩니다. 새 역할을 사용하려면 다시 로그인해야
        합니다.
      </p>
      <p v-if="changeError" class="x-fc--error" role="alert">{{ changeError }}</p>
    </x-box>
    <template #action>
      <x-button text="취소" :disabled="saving" @click="onDialogOpen(false)" />
      <x-button
        shape="solid"
        color="primary"
        :text="saving ? '변경 중…' : '역할 변경 적용'"
        :disabled="saving || selectedRole === target?.role"
        @click="save"
      />
    </template>
  </x-modal>

  <x-modal
    :open="limitTarget !== null"
    alert
    title="프로젝트 상한 변경"
    size="medium"
    :closable="false"
    @update:open="onLimitDialogOpen"
  >
    <x-box contents-gap="medium">
      <p class="x-fc--secondary">
        <b class="x-fc--base">{{ limitTarget?.name }}</b
        >님이 담당할 수 있는 프로젝트(폐기되지 않은 앱) 개수를 정하세요. 기본은 5개입니다.
      </p>
      <x-form-item label="프로젝트 상한">
        <x-text-field
          v-model="limitDraft"
          type="number"
          regex="numeric"
          :maxlength="3"
          aria-label="프로젝트 상한"
          :disabled="saving"
          :helper-text="`${PROJECT_LIMIT_MIN}~${PROJECT_LIMIT_MAX}개`"
          @enter="saveLimit"
        />
      </x-form-item>
      <p class="user-notice user-notice--warning">
        이미 담당한 프로젝트는 그대로 두고, 다음 프로젝트 등록부터 적용됩니다. 상한보다 많이
        담당하고 있으면 상한 아래로 정리해야 새로 만들 수 있습니다.
      </p>
      <p v-if="limitDraft !== '' && !limitValid" class="x-fc--error" role="alert">
        {{ PROJECT_LIMIT_MIN }}~{{ PROJECT_LIMIT_MAX }} 사이의 숫자를 입력하세요.
      </p>
      <p v-if="limitError" class="x-fc--error" role="alert">{{ limitError }}</p>
    </x-box>
    <template #action>
      <x-button text="취소" :disabled="saving" @click="onLimitDialogOpen(false)" />
      <x-button
        shape="solid"
        color="primary"
        :text="saving ? '변경 중…' : '상한 변경 적용'"
        :disabled="saving || !limitValid || limitValue === limitTarget?.projectLimit"
        @click="saveLimit"
      />
    </template>
  </x-modal>
</template>

<style scoped>
.role-guide {
  display: grid;
  gap: var(--x-spacing-md);
}
.role-guide__item {
  flex-direction: row;
  gap: var(--x-spacing-md);
}
.role-guide__icon {
  display: grid;
  flex: none;
  place-items: center;
  width: var(--x-size-base-md);
  height: var(--x-size-base-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-primary-tint);
  color: var(--x-color-fg-primary-bold);
}
.role-guide__description {
  margin-top: var(--x-spacing-xs);
}
.user-notice {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
}
.user-notice__icon {
  margin-top: var(--x-spacing-2xs);
}
.user-notice--warning {
  background: var(--x-color-bg-warning-tint);
  color: var(--x-color-badge-warning-fg);
}
.user-notice--success {
  background: var(--x-color-badge-success-bg);
  color: var(--x-color-badge-success-fg);
}
.user-notice--error {
  background: var(--x-color-bg-error-tint);
  color: var(--x-color-fg-error);
}
.user-table--stale {
  opacity: var(--x-opacity-disabled);
}
.user-table__name {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  font-weight: 600;
}
.user-table__actions {
  display: flex;
  justify-content: center;
  gap: var(--x-spacing-sm);
}
.role-change {
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
.role-change__account,
.role-change__roles {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.role-change__roles {
  margin-top: var(--x-spacing-xs);
}

@media (min-width: 1024px) {
  .role-guide {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
</style>
