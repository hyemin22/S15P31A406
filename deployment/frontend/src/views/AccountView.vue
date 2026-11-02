<script setup lang="ts">
// 내 정보(/account). 상단 바의 사용자 정보 창과 같은 내용을 화면으로 보여 줍니다(S15P31A406-417).
import { useRouter } from 'vue-router'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import UserInfoForm from '@/components/layout/UserInfoForm.vue'
import { getSession } from '@/auth/runtime'

const session = getSession()
const { info, loggingOut } = session
const router = useRouter()

async function logout() {
  await session.logout()
  if (!info.value) await router.replace('/login')
}
</script>

<template>
  <PageHeader title="내 정보" />
  <SectionCard title="사용자 정보">
    <UserInfoForm />
    <x-footer>
      <x-button
        :icon="loggingOut ? 'loading-01' : 'log-out-01'"
        text="로그아웃"
        :disabled="loggingOut"
        @click="logout"
      />
    </x-footer>
  </SectionCard>
</template>
