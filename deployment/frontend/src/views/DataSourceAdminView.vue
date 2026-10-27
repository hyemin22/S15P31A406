<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { PencilIcon, PlusIcon, Trash2Icon } from '@lucide/vue'
import type { DataSource } from '@/api/dataSource'
import {
  DATA_SOURCE_PERMISSION_LABELS,
  DATA_SOURCE_TARGET_LABELS,
  deleteDataSource,
  isDataSourceKeyRequired,
  listDataSources,
} from '@/api/dataSource'
import { ApiError } from '@/api/http'
import { Button } from '@/components/ui/button'
import {
  AlertDialog,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
} from '@/components/ui/alert-dialog'
import {
  Table,
  TableBody,
  TableCell,
  TableEmpty,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import DataSourceFormDialog from '@/components/dataSource/DataSourceFormDialog.vue'

const dataSources = ref<DataSource[]>([])
const loaded = ref(false)
const loadError = ref('')

const formOpen = ref(false)
const editing = ref<DataSource | null>(null)

const deleteOpen = ref(false)
const deleting = ref<DataSource | null>(null)
const deleteSubmitting = ref(false)
const deleteError = ref('')

async function load() {
  try {
    dataSources.value = await listDataSources()
    loadError.value = ''
  } catch (error) {
    loadError.value =
      error instanceof ApiError
        ? error.message
        : '데이터 소스를 불러오지 못했습니다. 다시 시도해 주세요.'
  } finally {
    loaded.value = true
  }
}

function openCreate() {
  editing.value = null
  formOpen.value = true
}

function openEdit(dataSource: DataSource) {
  editing.value = dataSource
  formOpen.value = true
}

function openDelete(dataSource: DataSource) {
  deleting.value = dataSource
  deleteError.value = ''
  deleteOpen.value = true
}

async function confirmDelete() {
  const target = deleting.value
  if (!target || deleteSubmitting.value) {
    return
  }
  deleteSubmitting.value = true
  deleteError.value = ''
  try {
    await deleteDataSource(target.dataSourceId)
    deleteOpen.value = false
    await load()
  } catch (error) {
    // 쓰고 있는 데이터 소스(ERR-DS-03)는 창에 이유를 보여 주고 그대로 둡니다.
    deleteError.value =
      error instanceof ApiError ? error.message : '삭제하지 못했습니다. 다시 시도해 주세요.'
  } finally {
    deleteSubmitting.value = false
  }
}

onMounted(load)
</script>

<template>
  <PageHeader title="데이터 소스">
    <template #description>
      <p class="text-caption text-muted-foreground">
        현업자가 프로젝트 등록과 공개 요청에서 고를 수 있는 데이터 소스를 관리합니다.
      </p>
    </template>
    <template #actions>
      <Button @click="openCreate">
        <PlusIcon aria-hidden="true" />
        데이터 소스 등록
      </Button>
    </template>
  </PageHeader>

  <p v-if="loadError" role="alert" class="text-danger">{{ loadError }}</p>

  <SectionCard v-else-if="loaded" body-class="p-0">
    <Table>
      <TableHeader>
        <TableRow>
          <TableHead>표시명</TableHead>
          <TableHead>종류</TableHead>
          <TableHead>테이블명 · 버킷</TableHead>
          <TableHead>세부 권한</TableHead>
          <TableHead><span class="sr-only">작업</span></TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        <TableRow v-for="source in dataSources" :key="source.dataSourceId">
          <TableCell class="max-w-[320px]">
            <b class="font-bold">{{ source.displayName }}</b>
            <div
              v-if="source.description"
              class="truncate text-caption text-muted-foreground"
              :title="source.description"
            >
              {{ source.description }}
            </div>
          </TableCell>
          <TableCell>{{ DATA_SOURCE_TARGET_LABELS[source.target] }}</TableCell>
          <TableCell class="text-caption">
            <!-- 테이블명 없는 앱 전용 테이블은 앱마다 테이블을 만듭니다. -->
            {{
              source.key ??
              (isDataSourceKeyRequired(source.target, source.permissions) ? '-' : '앱 전용')
            }}
          </TableCell>
          <TableCell>
            <div class="flex flex-wrap gap-1">
              <StatusBadge
                v-for="permission in source.permissions"
                :key="permission"
                tone="neutral"
              >
                {{ DATA_SOURCE_PERMISSION_LABELS[permission] }}
              </StatusBadge>
            </div>
          </TableCell>
          <TableCell class="text-right whitespace-nowrap">
            <Button
              variant="ghost"
              size="icon-sm"
              :aria-label="`${source.displayName} 수정`"
              @click="openEdit(source)"
            >
              <PencilIcon aria-hidden="true" />
            </Button>
            <Button
              variant="ghost"
              size="icon-sm"
              :aria-label="`${source.displayName} 삭제`"
              @click="openDelete(source)"
            >
              <Trash2Icon aria-hidden="true" />
            </Button>
          </TableCell>
        </TableRow>
        <TableEmpty v-if="dataSources.length === 0" :colspan="5">
          등록한 데이터 소스가 없습니다.
        </TableEmpty>
      </TableBody>
    </Table>
  </SectionCard>

  <DataSourceFormDialog v-model:open="formOpen" :data-source="editing" @saved="load" />

  <AlertDialog v-model:open="deleteOpen">
    <AlertDialogContent class="text-body">
      <AlertDialogHeader>
        <AlertDialogTitle class="text-card-title font-bold">
          {{ deleting?.displayName }}을(를) 삭제할까요?
        </AlertDialogTitle>
        <AlertDialogDescription class="text-caption">
          삭제하면 프로젝트 등록과 공개 요청에서 더 이상 고를 수 없습니다. 앱이나 공개 요청에서 쓰고
          있는 데이터 소스는 삭제할 수 없습니다.
        </AlertDialogDescription>
      </AlertDialogHeader>
      <p v-if="deleteError" role="alert" class="text-caption text-danger">{{ deleteError }}</p>
      <AlertDialogFooter>
        <AlertDialogCancel>취소</AlertDialogCancel>
        <!-- 실패하면 창을 닫지 않고 이유를 보여 주려고 AlertDialogAction 대신 일반 버튼을 씁니다. -->
        <Button variant="destructive" :disabled="deleteSubmitting" @click="confirmDelete">
          삭제
        </Button>
      </AlertDialogFooter>
    </AlertDialogContent>
  </AlertDialog>
</template>
