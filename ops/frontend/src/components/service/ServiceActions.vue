<script setup lang="ts">
import { ref } from 'vue'
import {
  AlertDialog,
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
  AlertDialogTrigger,
} from '@/components/ui/alert-dialog'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  DialogTrigger,
} from '@/components/ui/dialog'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from '@/components/ui/select'

// 담당 현업자 변경, 리소스 한도(OPS-08), 서비스 중지(OPS-06).
// 백엔드 API가 아직 없어서 확인 버튼은 대화상자만 닫습니다.
defineProps<{
  serviceName: string
}>()

const OWNER_CANDIDATES = ['김철수 · 리테일영업팀', '이영희 · 물류팀', '최지연 · 인사팀']
const CPU_LIMITS = ['0.5 core (기본)', '1 core', '2 core']
const MEMORY_LIMITS = ['512MiB (기본)', '1GiB', '2GiB']
const REPLICAS = ['1 (기본)', '2']

const owner = ref(OWNER_CANDIDATES[0])
const cpuLimit = ref(CPU_LIMITS[0])
const memoryLimit = ref(MEMORY_LIMITS[0])
const replicas = ref(REPLICAS[0])
</script>

<template>
  <div class="flex flex-wrap items-center gap-2">
    <Dialog>
      <DialogTrigger as-child>
        <Button variant="secondary" size="lg">담당 현업자 변경</Button>
      </DialogTrigger>
      <DialogContent class="gap-5 sm:max-w-[500px]">
        <DialogHeader>
          <DialogTitle class="text-lg font-bold">담당 현업자 변경</DialogTitle>
        </DialogHeader>
        <div class="flex flex-col gap-1.5">
          <label for="owner" class="font-medium">새 담당 현업자</label>
          <Select v-model="owner">
            <SelectTrigger id="owner" class="h-11 w-full">
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              <SelectItem v-for="candidate in OWNER_CANDIDATES" :key="candidate" :value="candidate">
                {{ candidate }}
              </SelectItem>
            </SelectContent>
          </Select>
        </div>
        <DialogFooter>
          <DialogClose as-child><Button variant="secondary">취소</Button></DialogClose>
          <DialogClose as-child><Button>변경</Button></DialogClose>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <Dialog>
      <DialogTrigger as-child>
        <Button variant="secondary" size="lg">리소스 한도</Button>
      </DialogTrigger>
      <DialogContent class="gap-5 sm:max-w-[500px]">
        <DialogHeader>
          <DialogTitle class="text-lg font-bold">리소스 한도</DialogTitle>
        </DialogHeader>
        <div class="flex flex-col gap-1.5">
          <label for="cpu-limit" class="font-medium">CPU 상한</label>
          <Select v-model="cpuLimit">
            <SelectTrigger id="cpu-limit" class="h-11 w-full"><SelectValue /></SelectTrigger>
            <SelectContent>
              <SelectItem v-for="option in CPU_LIMITS" :key="option" :value="option">
                {{ option }}
              </SelectItem>
            </SelectContent>
          </Select>
        </div>
        <div class="flex flex-col gap-1.5">
          <label for="memory-limit" class="font-medium">메모리 상한</label>
          <Select v-model="memoryLimit">
            <SelectTrigger id="memory-limit" class="h-11 w-full"><SelectValue /></SelectTrigger>
            <SelectContent>
              <SelectItem v-for="option in MEMORY_LIMITS" :key="option" :value="option">
                {{ option }}
              </SelectItem>
            </SelectContent>
          </Select>
        </div>
        <div class="flex flex-col gap-1.5">
          <label for="replicas" class="font-medium">복제 수</label>
          <Select v-model="replicas">
            <SelectTrigger id="replicas" class="h-11 w-full"><SelectValue /></SelectTrigger>
            <SelectContent>
              <SelectItem v-for="option in REPLICAS" :key="option" :value="option">
                {{ option }}
              </SelectItem>
            </SelectContent>
          </Select>
        </div>
        <DialogFooter>
          <DialogClose as-child><Button variant="secondary">취소</Button></DialogClose>
          <DialogClose as-child><Button>저장</Button></DialogClose>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <AlertDialog>
      <AlertDialogTrigger as-child>
        <Button variant="destructive" size="lg">서비스 중지</Button>
      </AlertDialogTrigger>
      <AlertDialogContent class="sm:max-w-[500px]">
        <AlertDialogHeader>
          <AlertDialogTitle class="text-lg font-bold">서비스 중지</AlertDialogTitle>
          <AlertDialogDescription>
            {{ serviceName }}을(를) 중지합니다. 중지 전에 앱 DB를 S3에 백업하고, 현업자에게
            알립니다.
          </AlertDialogDescription>
        </AlertDialogHeader>
        <AlertDialogFooter>
          <AlertDialogCancel variant="secondary">취소</AlertDialogCancel>
          <AlertDialogAction class="bg-destructive text-white hover:bg-destructive/90">
            백업 후 중지
          </AlertDialogAction>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  </div>
</template>
