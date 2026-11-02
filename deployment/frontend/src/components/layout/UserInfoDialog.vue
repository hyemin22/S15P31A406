<script setup lang="ts">
// 상단 바의 내 정보를 누르면 여는 사용자 정보 창(GSC X 사용자 정보 샘플, S15P31A406-417).
// 언어 설정 기능이 없어 샘플의 「표시언어」와 「저장」은 두지 않고, 로그아웃과 닫기만 둡니다.
import UserInfoForm from './UserInfoForm.vue'

defineProps<{
  /** 로그아웃하는 동안 버튼을 잠근다. */
  loggingOut?: boolean
}>()

const open = defineModel<boolean>('open', { default: false })
const emit = defineEmits<{ logout: [] }>()
</script>

<template>
  <x-modal v-model:open="open" title="사용자 정보">
    <UserInfoForm />
    <template #action>
      <x-button
        :icon="loggingOut ? 'loading-01' : 'log-out-01'"
        text="로그아웃"
        :disabled="loggingOut"
        @click="emit('logout')"
      />
      <x-button shape="solid" color="primary" text="닫기" @click="open = false" />
    </template>
  </x-modal>
</template>
