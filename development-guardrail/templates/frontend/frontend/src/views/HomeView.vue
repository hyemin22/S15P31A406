<template>
  <main class="home">
    <x-header text="GSCode 앱" size="h3" as="h1" />
    <x-page-contents>
      <x-box title="첫 화면" subtext="PLAN.md의 기획대로 이 화면부터 만들어 갑니다.">
        <p class="x-fc--secondary">
          화면은 src/views, 공통 컴포넌트는 src/components에 둡니다. 화면 디자인은
          src/components/x/DESIGN.md를 따릅니다.
        </p>
      </x-box>
    </x-page-contents>
  </main>
</template>

<style scoped>
.home {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
  min-height: 100svh;
  padding: var(--x-spacing-lg-xl);
}
</style>
