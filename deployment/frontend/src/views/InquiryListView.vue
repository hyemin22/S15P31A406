<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  INQUIRY_CATEGORIES,
  INQUIRY_STATUS,
  INQUIRY_STATUSES,
  INQUIRY_TYPES,
  inquiryCategoryLabel,
  inquiryMemberLabel,
  inquiryTypeLabel,
  listInquiries,
  type InquiryCategory,
  type InquiryStatus,
  type InquirySummary,
  type InquiryType,
} from '@/api/inquiry'
import { ApiError } from '@/api/http'
import { formatDate } from '@/lib/format'
import type { XTableColumn } from '@/components/x'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'

// INQ-01 문의 목록(S15P31A406-434). 로그인한 사용자는 모두 문의를 보고, 남이 쓴 보안 사고 문의는 서버가 빼고 줍니다.
// 탭(전체 · 내 문의) · 조건 · 페이지는 새로고침해도 남도록 주소 쿼리에 둡니다.
const PAGE_SIZE = 10
const ALL = 'ALL'

const COLUMNS: XTableColumn[] = [
  { key: 'inquiryId', label: '번호', width: '72px', align: 'center', nowrap: true },
  { key: 'category', label: '카테고리', align: 'center', nowrap: true },
  { key: 'inquiryType', label: '문의 유형', align: 'center', nowrap: true },
  { key: 'title', label: '제목' },
  { key: 'project', label: '관련 앱', nowrap: true },
  { key: 'author', label: '작성자', align: 'center', nowrap: true },
  { key: 'status', label: '상태', align: 'center', nowrap: true },
  {
    key: 'source',
    label: '접수 경로',
    align: 'center',
    nowrap: true,
    info: 'AI 도구는 Codex · Claude Code에서 GSCode MCP로 접수한 문의입니다.',
  },
  { key: 'createdAt', label: '접수일', align: 'center', nowrap: true },
]

const route = useRoute()
const router = useRouter()

const mine = computed(() => route.query.mine === 'true')
const page = computed(() => {
  const value = Number(route.query.page)
  return Number.isInteger(value) && value > 0 ? value : 1
})

function queryValue<T extends string>(key: string, allowed: readonly T[]): T | null {
  const value = route.query[key]
  return typeof value === 'string' && (allowed as readonly string[]).includes(value)
    ? (value as T)
    : null
}

const applied = computed(() => ({
  status: queryValue<InquiryStatus>('status', INQUIRY_STATUSES),
  category: queryValue<InquiryCategory>(
    'category',
    INQUIRY_CATEGORIES.map((item) => item.value),
  ),
  inquiryType: queryValue<InquiryType>(
    'inquiryType',
    INQUIRY_TYPES.map((item) => item.value),
  ),
  keyword: typeof route.query.keyword === 'string' ? route.query.keyword : '',
}))

/** 조회 영역에 고르고 있는 값. 「검색」을 눌러야 주소에 반영합니다. */
const draft = reactive({
  status: ALL as string,
  category: ALL as string,
  inquiryType: ALL as string,
  keyword: '',
})

const STATUS_ITEMS = [
  { value: ALL, text: '전체 상태' },
  ...INQUIRY_STATUSES.map((status) => ({ value: status, text: INQUIRY_STATUS[status].label })),
]
const CATEGORY_ITEMS = [{ value: ALL, text: '전체 카테고리' }, ...INQUIRY_CATEGORIES]
/** 카테고리를 고르면 그 카테고리의 문의 유형만 고릅니다. */
const typeItems = computed(() => [
  { value: ALL, text: '전체 유형' },
  ...INQUIRY_TYPES.filter((item) => draft.category === ALL || item.category === draft.category).map(
    ({ value, text }) => ({ value, text }),
  ),
])

watch(
  () => draft.category,
  () => {
    if (!typeItems.value.some((item) => item.value === draft.inquiryType)) draft.inquiryType = ALL
  },
)

const items = ref<InquirySummary[]>([])
const totalCount = ref(0)
const loading = ref(false)
/** 처음 한 번 읽기 전에는 스켈레톤을, 그 뒤로는 다시 읽는 동안 지난 목록을 흐리게 보여 줍니다. */
const loaded = ref(false)
const error = ref('')

const totalPages = computed(() => Math.max(1, Math.ceil(totalCount.value / PAGE_SIZE)))
const filtered = computed(() => {
  const { status, category, inquiryType, keyword } = applied.value
  return Boolean(status || category || inquiryType || keyword)
})

async function load() {
  const { status, category, inquiryType, keyword } = applied.value
  Object.assign(draft, {
    status: status ?? ALL,
    category: category ?? ALL,
    inquiryType: inquiryType ?? ALL,
    keyword,
  })
  loading.value = true
  error.value = ''
  try {
    const result = await listInquiries({
      mine: mine.value,
      status,
      category,
      inquiryType,
      keyword,
      page: page.value,
      size: PAGE_SIZE,
    })
    items.value = result.data
    totalCount.value = result.totalCount
  } catch (e) {
    items.value = []
    totalCount.value = 0
    error.value =
      e instanceof ApiError ? e.message : '문의를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.'
  } finally {
    loading.value = false
    loaded.value = true
  }
}

watch(() => route.query, load, { immediate: true })

function pickValue(value: string): string | undefined {
  return value === ALL ? undefined : value
}

function search() {
  void router.push({
    query: {
      mine: mine.value ? 'true' : undefined,
      status: pickValue(draft.status),
      category: pickValue(draft.category),
      inquiryType: pickValue(draft.inquiryType),
      keyword: draft.keyword.trim() || undefined,
    },
  })
}

function resetFilter() {
  void router.push({ query: { mine: mine.value ? 'true' : undefined } })
}

const SCOPES = [
  { value: false, text: '전체 문의' },
  { value: true, text: '내 문의' },
]

function selectScope(value: boolean) {
  void router.push({ query: { ...route.query, mine: value ? 'true' : undefined, page: undefined } })
}

const emptyText = computed(() => {
  if (loading.value) return ''
  if (filtered.value) return '조건에 맞는 문의가 없습니다. 검색어나 조건을 바꿔 보세요.'
  return mine.value ? '아직 올린 문의가 없습니다.' : '아직 문의가 없습니다.'
})

function movePage(next: number) {
  void router.push({ query: { ...route.query, page: String(next) } })
}

function detailLink(row: Pick<InquirySummary, 'inquiryId'>) {
  return { name: 'inquiry-detail', params: { inquiryId: row.inquiryId } }
}

// 행 어디를 눌러도 상세로 갑니다. 제목 링크는 키보드·새 탭 열기용으로 그대로 둡니다.
function openDetail(row: Pick<InquirySummary, 'inquiryId'>) {
  void router.push(detailLink(row))
}
</script>

<template>
  <PageHeader title="문의" data-onboarding="inquiries">
    <template #description>
      <p class="inquiries__caption">
        AI로 해결하기 어려운 오류 · 정책 질문을 관리자에게 전달합니다. 비슷한 문의와 답이 있는지
        먼저 찾아보세요.
      </p>
    </template>
  </PageHeader>

  <x-filter-box
    class="inquiries__filters"
    data-onboarding="inquiry-filters"
    :cols="4"
    search-text="검색"
    hide-reset
    @search="search"
  >
    <template #actions>
      <x-icon-button shape="border" icon="refresh-cw-01" label="초기화" @click="resetFilter" />
    </template>
    <x-filter-item label="검색어">
      <x-search-field
        v-model="draft.keyword"
        icon="search-md"
        class="hp-width--fil"
        aria-label="제목 · 작성자 검색"
        search-label="검색어로 검색"
        placeholder="제목, 작성자"
        @search="search"
      />
    </x-filter-item>
    <x-filter-item label="카테고리">
      <x-dropdown v-model="draft.category" :items="CATEGORY_ITEMS" aria-label="카테고리" />
    </x-filter-item>
    <x-filter-item label="문의 유형">
      <x-dropdown v-model="draft.inquiryType" :items="typeItems" aria-label="문의 유형" />
    </x-filter-item>
    <x-filter-item label="상태">
      <x-dropdown v-model="draft.status" :items="STATUS_ITEMS" aria-label="상태" />
    </x-filter-item>
  </x-filter-box>

  <SectionCard title="문의 목록">
    <template #actions>
      <x-segment-button
        :model-value="mine"
        :items="SCOPES"
        label="문의 범위"
        @change="selectScope($event === true)"
      />
    </template>

    <p v-if="error" role="alert" class="inquiries__error">{{ error }}</p>

    <x-action-bar :total="loaded ? totalCount : undefined">
      <x-button
        data-onboarding="inquiry-create"
        color="primary"
        icon="edit-05"
        text="문의 쓰기"
        :to="{ name: 'inquiry-new' }"
      />
    </x-action-bar>
    <span v-if="!loaded" role="status" class="sr-only">문의를 불러오는 중</span>
    <x-table
      :columns="COLUMNS"
      :rows="items"
      row-key="inquiryId"
      :loading="!loaded"
      grid
      clickable-rows
      :row-focusable="false"
      caption="문의 목록"
      :class="{ 'inquiries__table--reloading': loading && loaded }"
      @row-click="openDetail"
    >
      <template #empty>{{ emptyText }}</template>
      <template #cell-inquiryId="{ row }">
        <span class="hp-num">#{{ row.inquiryId }}</span>
      </template>
      <template #cell-category="{ row }">{{ inquiryCategoryLabel(row.category) }}</template>
      <template #cell-inquiryType="{ row }">{{ inquiryTypeLabel(row.inquiryType) }}</template>
      <template #cell-title="{ row }">
        <x-button
          shape="hyperlink"
          class="inquiries__link"
          :text="row.title"
          :to="detailLink(row)"
        />
      </template>
      <template #cell-project="{ row }">
        <x-button
          v-if="row.project"
          shape="hyperlink"
          class="inquiries__link"
          :text="row.project.name"
          :to="{ name: 'app-detail', params: { projectId: row.project.projectId } }"
        />
        <span v-else class="x-fc--secondary">—</span>
      </template>
      <template #cell-author="{ row }">{{ inquiryMemberLabel(row.author) }}</template>
      <template #cell-status="{ row }">
        <x-status-badge
          size="small"
          :color="INQUIRY_STATUS[row.status as InquiryStatus].color"
          :text="INQUIRY_STATUS[row.status as InquiryStatus].label"
        />
      </template>
      <template #cell-source="{ row }">
        <span class="x-fc--secondary">{{ row.source === 'MCP' ? 'AI 도구' : '포털' }}</span>
      </template>
      <template #cell-createdAt="{ row }">
        <span class="hp-num">{{ formatDate(row.createdAt) }}</span>
      </template>
    </x-table>

    <x-pagination
      v-if="totalPages > 1"
      class="inquiries__pagination"
      :pagination="{ totalCount, totalPages, pageIndex: page, pageSize: PAGE_SIZE }"
      @move="movePage"
    />
  </SectionCard>
</template>

<style scoped>
.inquiries__caption {
  color: var(--x-color-fg-secondary);
}
.inquiries__error {
  color: var(--x-color-fg-error);
}
.inquiries__table--reloading {
  opacity: 0.6;
  transition: opacity 0.15s;
}
/* 표 안 링크(파란 밑줄)는 긴 제목도 칸 안에서 줄을 바꿉니다. */
.inquiries__link {
  justify-content: flex-start;
  font-size: 13px;
  text-align: left;
  white-space: normal;
}
.inquiries__pagination {
  align-self: center;
}
</style>
