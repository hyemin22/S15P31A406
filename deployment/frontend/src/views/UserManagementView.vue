<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  ArrowRight,
  ChevronLeft,
  ChevronRight,
  LoaderCircle,
  LockKeyhole,
  RefreshCw,
  Search,
  ShieldCheck,
  UsersRound,
  X,
} from '@lucide/vue'
import {
  changeUserRole,
  getUsers,
  roleDescriptions,
  roleLabels,
  type ManagedUser,
  type UserRole,
} from '@/api/users'
import { ApiError } from '@/api/http'
import { getSession } from '@/auth/runtime'
import PageHeader from '@/components/common/PageHeader.vue'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Badge } from '@/components/ui/badge'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import { RadioGroup, RadioGroupItem } from '@/components/ui/radio-group'
import {
  AlertDialog,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
} from '@/components/ui/alert-dialog'

const session = getSession()
const roles: UserRole[] = ['DEVELOPER', 'REVIEWER', 'ADMIN']
const keyword = ref('')
const appliedKeyword = ref('')
const role = ref('')
const users = ref<ManagedUser[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 10
const pages = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))
const loading = ref(false)
const error = ref('')
const message = ref('')
const target = ref<ManagedUser | null>(null)
const selectedRole = ref<UserRole>('DEVELOPER')
const saving = ref(false)
const changeError = ref('')
let requestId = 0
let controller: AbortController | undefined
const isSelf = (user: ManagedUser) => String(user.userId) === session.info.value?.memberId
const date = (value: string) =>
  new Intl.DateTimeFormat('ko-KR', { dateStyle: 'medium' }).format(new Date(value))

async function load() {
  const id = ++requestId
  controller?.abort()
  controller = new AbortController()
  loading.value = true
  error.value = ''
  try {
    const result = await getUsers(
      appliedKeyword.value,
      role.value,
      page.value,
      pageSize,
      controller.signal,
    )
    if (id !== requestId) return
    total.value = result.totalCount
    if (page.value > pages.value) {
      page.value = pages.value
      await load()
      return
    }
    users.value = result.data
  } catch (cause) {
    if (id !== requestId) return
    users.value = []
    error.value =
      cause instanceof ApiError
        ? cause.message
        : '사용자 목록을 불러오지 못했습니다. 연결을 확인하고 다시 시도해 주세요.'
  } finally {
    if (id === requestId) loading.value = false
  }
}
function search() {
  appliedKeyword.value = keyword.value.trim()
  page.value = 1
  void load()
}
function filter(value: string) {
  role.value = value
  page.value = 1
  void load()
}
function reset() {
  keyword.value = ''
  appliedKeyword.value = ''
  role.value = ''
  page.value = 1
  void load()
}
function openChange(user: ManagedUser) {
  if (isSelf(user)) return
  target.value = user
  selectedRole.value = user.role
  changeError.value = ''
  message.value = ''
}
function close(open: boolean) {
  if (!open && !saving.value) target.value = null
}
async function save() {
  if (!target.value || saving.value || selectedRole.value === target.value.role) return
  saving.value = true
  changeError.value = ''
  const user = target.value
  try {
    await changeUserRole(user.userId, selectedRole.value)
    message.value = `${user.name}님의 역할을 ‘${roleLabels[selectedRole.value]}’로 변경했습니다. 해당 사용자는 다시 로그인해야 합니다.`
    target.value = null
    await load()
  } catch (cause) {
    changeError.value =
      cause instanceof ApiError
        ? cause.message
        : '변경 결과를 확인하지 못했습니다. 창을 닫고 목록을 새로고침해 현재 역할을 확인해 주세요.'
  } finally {
    saving.value = false
  }
}
function movePage(next: number) {
  page.value = next
  void load()
}
onMounted(load)
onBeforeUnmount(() => {
  requestId++
  controller?.abort()
})
</script>

<template>
  <PageHeader title="사용자 · 역할">
    <template #description
      ><p class="mt-1 text-caption text-muted-foreground">
        플랫폼 구성원을 확인하고 업무에 맞는 역할을 부여합니다.
      </p></template
    >
    <template #actions
      ><Button variant="outline" :disabled="loading || saving" @click="load"
        ><RefreshCw :class="{ 'animate-spin': loading }" aria-hidden="true" />새로고침</Button
      ></template
    >
  </PageHeader>

  <div class="grid gap-3 lg:grid-cols-3" aria-label="역할 안내">
    <div v-for="item in roles" :key="item" class="flex gap-3 rounded-xl border bg-card p-4">
      <div
        class="flex size-9 shrink-0 items-center justify-center rounded-lg bg-brand-soft text-brand"
      >
        <ShieldCheck v-if="item === 'ADMIN'" class="size-4" aria-hidden="true" />
        <UsersRound v-else class="size-4" aria-hidden="true" />
      </div>
      <div>
        <p class="text-sm font-bold">{{ roleLabels[item] }}</p>
        <p class="mt-1 text-caption leading-5 text-muted-foreground">
          {{ roleDescriptions[item] }}
        </p>
      </div>
    </div>
  </div>

  <div
    v-if="message"
    role="status"
    class="flex items-start gap-3 rounded-lg border border-success/20 bg-success-soft p-4 text-sm text-success-soft-foreground"
  >
    <ShieldCheck class="mt-0.5 size-4 shrink-0" aria-hidden="true" />
    <p class="flex-1">{{ message }}</p>
    <Button variant="ghost" size="icon-sm" aria-label="완료 알림 닫기" @click="message = ''"
      ><X
    /></Button>
  </div>

  <section
    class="overflow-hidden rounded-xl border bg-card"
    aria-label="사용자 목록"
    :aria-busy="loading"
  >
    <div class="flex flex-wrap items-center justify-between gap-4 border-b p-5">
      <div class="flex flex-wrap gap-1" aria-label="역할 필터">
        <Button
          size="sm"
          :variant="role === '' ? 'secondary' : 'ghost'"
          :aria-pressed="role === ''"
          :disabled="saving"
          @click="filter('')"
          >전체</Button
        >
        <Button
          v-for="item in roles"
          :key="item"
          size="sm"
          :variant="role === item ? 'secondary' : 'ghost'"
          :aria-pressed="role === item"
          :disabled="saving"
          @click="filter(item)"
          >{{ roleLabels[item] }}</Button
        >
      </div>
      <form class="flex w-full gap-2 sm:w-auto" @submit.prevent="search">
        <div class="relative min-w-0 flex-1">
          <Search
            class="pointer-events-none absolute left-3 top-3 size-4 text-muted-foreground"
            aria-hidden="true"
          />
          <Input
            v-model="keyword"
            aria-label="이름 또는 사번 검색"
            placeholder="이름 또는 사번 검색"
            :maxlength="100"
            class="h-10 bg-background pl-9 sm:w-64"
          />
        </div>
        <Button type="submit" variant="outline" :disabled="saving">검색</Button>
      </form>
    </div>

    <div
      class="flex items-center justify-between gap-3 px-5 py-3 text-caption text-muted-foreground"
      aria-live="polite"
    >
      <span v-if="loading" class="flex items-center gap-2"
        ><LoaderCircle class="size-3.5 animate-spin" aria-hidden="true" />사용자를 불러오는
        중입니다</span
      >
      <span v-else-if="!error"
        >{{ appliedKeyword || role ? '검색 결과' : '등록 사용자' }}
        <strong class="font-semibold text-foreground">{{ total.toLocaleString() }}명</strong></span
      >
      <span v-else>조회 실패</span>
      <Button v-if="appliedKeyword || role" variant="ghost" size="sm" @click="reset"
        >필터 초기화<X class="size-3"
      /></Button>
    </div>

    <div
      v-if="error"
      role="alert"
      class="flex flex-col items-center gap-4 border-t px-6 py-14 text-center"
    >
      <p class="max-w-lg text-sm text-destructive">{{ error }}</p>
      <Button variant="outline" @click="load">다시 불러오기</Button>
    </div>
    <div v-else-if="!loading && users.length === 0" class="border-t px-6 py-16 text-center">
      <UsersRound class="mx-auto mb-4 size-9 text-muted-foreground" aria-hidden="true" />
      <h3 class="font-semibold">
        {{ appliedKeyword || role ? '검색 결과가 없습니다' : '아직 등록된 사용자가 없습니다' }}
      </h3>
      <p class="mt-2 text-sm text-muted-foreground">
        {{
          appliedKeyword || role
            ? '검색어나 역할 필터를 바꿔 보세요.'
            : '사용자가 회사 계정으로 처음 로그인하면 자동으로 등록됩니다.'
        }}
      </p>
      <Button v-if="appliedKeyword || role" variant="outline" class="mt-5" @click="reset"
        >전체 사용자 보기</Button
      >
    </div>
    <Table v-else>
      <TableHeader
        ><TableRow class="bg-table-head hover:bg-table-head">
          <TableHead class="pl-5">사용자</TableHead><TableHead>사번</TableHead
          ><TableHead>역할</TableHead><TableHead>상태</TableHead><TableHead>가입일</TableHead
          ><TableHead class="pr-5 text-right">관리</TableHead>
        </TableRow></TableHeader
      >
      <TableBody :class="{ 'opacity-50': loading }">
        <TableRow v-for="user in users" :key="user.userId">
          <TableCell class="min-w-56 py-4 pl-5">
            <div class="flex items-center gap-3">
              <span
                class="flex size-9 shrink-0 items-center justify-center rounded-full bg-muted font-semibold text-muted-foreground"
                aria-hidden="true"
                >{{ user.name.slice(0, 1) }}</span
              >
              <div>
                <p class="flex items-center gap-2 font-semibold">
                  {{ user.name
                  }}<Badge v-if="isSelf(user)" variant="secondary" class="text-[10px]">나</Badge>
                </p>
                <p class="mt-1 text-xs text-muted-foreground">{{ user.email }}</p>
              </div>
            </div>
          </TableCell>
          <TableCell class="max-w-44"
            ><span class="block truncate text-caption" :title="user.employeeNo">{{
              user.employeeNo
            }}</span></TableCell
          >
          <TableCell
            ><Badge
              variant="secondary"
              :class="
                user.role === 'ADMIN'
                  ? 'bg-brand-soft text-brand'
                  : user.role === 'REVIEWER'
                    ? 'bg-info-soft text-info-soft-foreground'
                    : ''
              "
              >{{ roleLabels[user.role] }}</Badge
            ></TableCell
          >
          <TableCell
            ><span
              class="inline-flex items-center gap-1.5 text-caption"
              :class="
                user.status === 'ACTIVE' ? 'text-success-soft-foreground' : 'text-muted-foreground'
              "
              ><span class="size-1.5 rounded-full bg-current" />{{
                user.status === 'ACTIVE' ? '활성' : '비활성'
              }}</span
            ></TableCell
          >
          <TableCell class="whitespace-nowrap text-caption text-muted-foreground">{{
            date(user.createdAt)
          }}</TableCell>
          <TableCell class="pr-5 text-right"
            ><Button
              variant="outline"
              size="sm"
              :disabled="isSelf(user) || loading || saving"
              :aria-label="`${user.name} 역할 변경`"
              :title="isSelf(user) ? '자신의 역할은 변경할 수 없습니다.' : undefined"
              @click="openChange(user)"
              ><LockKeyhole v-if="isSelf(user)" class="size-3" />{{
                isSelf(user) ? '본인 계정' : '역할 변경'
              }}</Button
            ></TableCell
          >
        </TableRow>
      </TableBody>
    </Table>
    <footer class="flex flex-wrap items-center justify-between gap-3 border-t px-5 py-4">
      <p class="text-xs text-muted-foreground">
        최초 로그인 시 현업자로 등록됩니다. 자신의 역할은 변경할 수 없습니다.
      </p>
      <nav class="flex items-center gap-3" aria-label="사용자 목록 페이지">
        <Button
          variant="outline"
          size="icon-sm"
          :disabled="page <= 1 || loading || saving || !!error"
          aria-label="이전 페이지"
          @click="movePage(page - 1)"
          ><ChevronLeft
        /></Button>
        <span class="text-caption tabular-nums">{{ page }} / {{ pages }}</span>
        <Button
          variant="outline"
          size="icon-sm"
          :disabled="page >= pages || loading || saving || !!error"
          aria-label="다음 페이지"
          @click="movePage(page + 1)"
          ><ChevronRight
        /></Button>
      </nav>
    </footer>
  </section>

  <AlertDialog :open="!!target" @update:open="close">
    <AlertDialogContent class="max-h-[90dvh] overflow-y-auto data-[size=default]:sm:max-w-lg">
      <AlertDialogHeader>
        <AlertDialogTitle>사용자 역할 변경</AlertDialogTitle>
        <AlertDialogDescription
          ><strong class="font-semibold text-foreground">{{ target?.name }}</strong
          >님에게 부여할 역할을 선택하세요. 변경 내용은 서버에 기록됩니다.</AlertDialogDescription
        >
      </AlertDialogHeader>
      <div class="rounded-lg bg-muted px-4 py-3 text-sm">
        <p class="break-all text-muted-foreground">{{ target?.email }}</p>
        <p v-if="target" class="mt-2 flex items-center gap-2">
          {{ roleLabels[target.role]
          }}<ArrowRight class="size-3.5" aria-label="변경 후" /><strong>{{
            roleLabels[selectedRole]
          }}</strong>
        </p>
      </div>
      <RadioGroup
        :model-value="selectedRole"
        :disabled="saving"
        aria-label="새 역할"
        @update:model-value="selectedRole = $event as UserRole"
      >
        <label
          v-for="item in roles"
          :key="item"
          :for="`role-${item}`"
          class="flex cursor-pointer items-center gap-3 rounded-lg border p-4 transition-colors"
          :class="selectedRole === item ? 'border-primary bg-primary/5' : 'hover:bg-muted'"
        >
          <RadioGroupItem :id="`role-${item}`" :value="item" />
          <span
            ><span class="block text-sm font-semibold">{{ roleLabels[item] }}</span
            ><span class="mt-1 block text-xs leading-5 text-muted-foreground">{{
              roleDescriptions[item]
            }}</span></span
          >
        </label>
      </RadioGroup>
      <p class="rounded-lg bg-warning-soft p-3 text-caption text-warning-soft-foreground">
        변경하면 대상 사용자의 기존 로그인이 종료됩니다. 새 역할을 사용하려면 다시 로그인해야
        합니다.
      </p>
      <p v-if="changeError" role="alert" class="text-sm text-destructive">{{ changeError }}</p>
      <AlertDialogFooter>
        <Button variant="outline" :disabled="saving" @click="close(false)">취소</Button>
        <Button :disabled="saving || selectedRole === target?.role" @click="save"
          ><LoaderCircle v-if="saving" class="size-4 animate-spin" />{{
            saving ? '변경 중…' : '역할 변경 적용'
          }}</Button
        >
      </AlertDialogFooter>
    </AlertDialogContent>
  </AlertDialog>
</template>
