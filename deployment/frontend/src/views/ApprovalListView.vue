<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import type { ApprovalSummary } from '@/api/approval'
import { getDecidedApprovals, getPendingApprovals } from '@/api/approval'
import { daysSince, formatDateTime } from '@/lib/format'
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import {
  Table,
  TableBody,
  TableCell,
  TableEmpty,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import ApprovalStatusBadge from '@/components/approval/ApprovalStatusBadge.vue'

type ApprovalTab = 'pending' | 'decided'

// 이 날 수 이상 기다린 요청은 대기 일수를 실패 색으로 강조합니다.
const OVERDUE_DAYS = 3

const route = useRoute()
const router = useRouter()

const pending = ref<ApprovalSummary[]>([])
const decided = ref<ApprovalSummary[]>([])

// 검토 화면에서 돌아와도 보던 탭이 남도록 탭을 주소(?tab=decided)에 둡니다.
const tab = computed<ApprovalTab>({
  get: () => (route.query.tab === 'decided' ? 'decided' : 'pending'),
  set: (value) => {
    router.replace({ query: value === 'decided' ? { tab: 'decided' } : {} })
  },
})

/** 변경 열의 배지: 최초 배포, 새 데이터 소스 수, 둘 다 아니면 업데이트 */
function changeLabel(approval: ApprovalSummary): string {
  if (approval.firstRelease) {
    return '최초 배포'
  }
  return approval.newDataSourceCount > 0 ? `데이터 +${approval.newDataSourceCount}` : '업데이트'
}

function reviewLink(approval: ApprovalSummary) {
  return { name: 'approval-review', params: { publishRequestId: approval.publishRequestId } }
}

onMounted(async () => {
  ;[pending.value, decided.value] = await Promise.all([
    getPendingApprovals(),
    getDecidedApprovals(),
  ])
})
</script>

<template>
  <PageHeader title="배포 승인" />

  <Tabs v-model="tab">
    <TabsList variant="line">
      <TabsTrigger value="pending">
        대기
        <span class="rounded-full bg-muted px-1.5 text-caption tabular-nums">
          {{ pending.length }}
        </span>
      </TabsTrigger>
      <TabsTrigger value="decided">처리 완료</TabsTrigger>
    </TabsList>

    <TabsContent value="pending" class="mt-4">
      <SectionCard body-class="p-0">
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>앱</TableHead>
              <TableHead>요청자</TableHead>
              <TableHead>변경</TableHead>
              <TableHead>자동 점검</TableHead>
              <TableHead>대기</TableHead>
              <TableHead><span class="sr-only">작업</span></TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="approval in pending" :key="approval.publishRequestId">
              <TableCell>
                <b class="font-bold">{{ approval.appName }}</b>
                <div class="text-caption text-muted-foreground">{{ approval.version }}</div>
              </TableCell>
              <TableCell>{{ approval.requester.name }}</TableCell>
              <TableCell>
                <StatusBadge tone="info">{{ changeLabel(approval) }}</StatusBadge>
              </TableCell>
              <TableCell>
                <StatusBadge v-if="approval.checkWarningCount === 0" tone="success"
                  >통과</StatusBadge
                >
                <StatusBadge v-else tone="warning"
                  >참고 {{ approval.checkWarningCount }}</StatusBadge
                >
              </TableCell>
              <TableCell
                :class="
                  cn(
                    'tabular-nums',
                    daysSince(approval.requestedAt) >= OVERDUE_DAYS && 'font-bold text-danger',
                  )
                "
              >
                {{ daysSince(approval.requestedAt) }}일
              </TableCell>
              <TableCell class="text-right">
                <Button as-child size="sm">
                  <RouterLink :to="reviewLink(approval)">검토</RouterLink>
                </Button>
              </TableCell>
            </TableRow>
            <TableEmpty v-if="pending.length === 0" :colspan="6">
              승인 대기 중인 요청이 없습니다.
            </TableEmpty>
          </TableBody>
        </Table>
      </SectionCard>
    </TabsContent>

    <TabsContent value="decided" class="mt-4">
      <SectionCard body-class="p-0">
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>앱</TableHead>
              <TableHead>요청자</TableHead>
              <TableHead>판정</TableHead>
              <TableHead>의견</TableHead>
              <TableHead>처리</TableHead>
              <TableHead><span class="sr-only">작업</span></TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="approval in decided" :key="approval.publishRequestId">
              <TableCell>
                <b class="font-bold">{{ approval.appName }}</b>
                <div class="text-caption text-muted-foreground">{{ approval.version }}</div>
              </TableCell>
              <TableCell>{{ approval.requester.name }}</TableCell>
              <TableCell>
                <ApprovalStatusBadge :status="approval.status" />
              </TableCell>
              <TableCell class="max-w-[360px] truncate" :title="approval.reviewerComment ?? ''">
                {{ approval.reviewerComment ?? '-' }}
              </TableCell>
              <TableCell>
                {{ approval.reviewer?.name }}
                <div v-if="approval.closedAt" class="text-caption text-muted-foreground">
                  {{ formatDateTime(approval.closedAt) }}
                </div>
              </TableCell>
              <TableCell class="text-right">
                <Button as-child variant="secondary" size="sm">
                  <RouterLink :to="reviewLink(approval)">보기</RouterLink>
                </Button>
              </TableCell>
            </TableRow>
            <TableEmpty v-if="decided.length === 0" :colspan="6">
              처리한 요청이 없습니다.
            </TableEmpty>
          </TableBody>
        </Table>
      </SectionCard>
    </TabsContent>
  </Tabs>
</template>
