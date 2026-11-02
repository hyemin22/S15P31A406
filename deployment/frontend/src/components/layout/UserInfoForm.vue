<script setup lang="ts">
// 로그인한 사용자의 정보(읽기 전용 폼). 상단 바의 사용자 정보 창과 내 정보(/account) 화면이 같이 씁니다(S15P31A406-417).
import { computed } from 'vue'
import { getSession } from '@/auth/runtime'
import type { IdentityProvider } from '@/auth/session'
import { roleLabels, type UserRole } from '@/api/roles'

const { info } = getSession()

const accountLabels: Record<IdentityProvider, string> = {
  CORP: 'Microsoft 회사 계정',
  DEV: 'Microsoft 개발용 계정',
}

const rows = computed(() => {
  const member = info.value
  if (!member) return []
  return [
    { label: '이름', value: member.name },
    { label: '이메일', value: member.email },
    {
      label: '역할',
      value: member.roles.map((role) => roleLabels[role as UserRole] ?? role).join(', '),
    },
    { label: '사번 / 학번', value: member.employeeNo || '미등록', testId: 'employee-number' },
    { label: '부서', value: member.department || '미등록', testId: 'department' },
    {
      label: '로그인 방식',
      value: member.identityProvider ? accountLabels[member.identityProvider] : 'Microsoft 계정',
      testId: 'account-type',
    },
    { label: '로그인 상태', value: '로그인 유지 중' },
    {
      label: '인증 갱신 기한',
      value: new Date(member.expiresAt).toLocaleTimeString('ko-KR'),
    },
  ]
})
</script>

<template>
  <div v-if="info" class="user-info">
    <x-form readonly label-width="short">
      <x-form-item v-for="row in rows" :key="row.label" :label="row.label">
        <x-text-field :model-value="row.value" :data-testid="row.testId" />
      </x-form-item>
    </x-form>
    <p class="x-helper-text">
      사용 중에는 인증이 자동으로 갱신됩니다. 최초 로그인 후 최대 8시간까지 유지됩니다.
    </p>
  </div>
</template>

<style scoped>
.user-info {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
}
</style>
