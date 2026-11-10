<script setup lang="ts">
import { computed, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { getSession } from '@/auth/runtime'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import {
  GUIDE_HELP,
  GUIDE_ROLES,
  GUIDE_TRACK,
  defaultGuideRole,
  findGuide,
  guideChapters,
  searchGuides,
  type GuideRole,
} from '@/lib/guide/guides'
import { guideRoute } from '@/lib/guide/links'

// GUIDE-01 가이드 홈(S15P31A406-39). 현업자의 다섯 단계, 역할별 가이드, 막혔을 때 할 일을 보여 줍니다.
// 역할 버튼은 로그인한 사람의 역할을 먼저 고르고, 다른 역할의 가이드도 볼 수 있습니다.
const session = getSession()
const role = ref<GuideRole>(defaultGuideRole(session.info.value?.roles))
const keyword = ref('')

const searching = computed(() => keyword.value.trim().length > 0)
const results = computed(() => searchGuides(keyword.value))
const chapters = computed(() => guideChapters(role.value))

function titleOf(slug: string): string {
  return findGuide(slug)?.title ?? slug
}
</script>

<template>
  <PageHeader title="가이드">
    <template #actions>
      <x-search-field
        v-model="keyword"
        class="guide-home__search"
        placeholder="가이드 검색 (예: 배포, 문의)"
        aria-label="가이드 검색"
      />
    </template>
    <template #description>
      <p class="guide-home__desc">
        GSCode로 앱을 만들고 사내에 공개하기까지, 할 일을 순서대로 안내합니다. 처음이라면
        <RouterLink :to="guideRoute('gscode-overview')" class="guide-home__link"
          >GSCode 소개</RouterLink
        >부터 읽어 보세요.
      </p>
    </template>
  </PageHeader>

  <SectionCard v-if="searching" title="검색 결과">
    <ul v-if="results.length" class="guide-home__results" aria-label="검색 결과">
      <li v-for="guide in results" :key="guide.slug" class="guide-home__result">
        <RouterLink
          :to="guideRoute(guide.slug)"
          class="guide-home__link guide-home__result-title"
          >{{ guide.title }}</RouterLink
        >
        <span class="guide-home__result-chapter">{{ guide.chapter }}</span>
        <p class="guide-home__result-lead">{{ guide.lead }}</p>
      </li>
    </ul>
    <p v-else class="guide-home__empty">
      「{{ keyword.trim() }}」에 맞는 가이드가 없습니다. 다른 낱말로 찾거나 관리자에게 문의해
      주세요.
    </p>
  </SectionCard>

  <template v-else>
    <SectionCard title="처음 앱을 만든다면">
      <p class="guide-home__section-desc">
        현업자가 앱을 기획해 사내에 공개하기까지 다섯 단계입니다. 단계마다 AI에게 무엇을 말하고 어떤
        화면을 확인하는지 알려 줍니다.
      </p>
      <ol class="guide-home__track">
        <li v-for="(stage, index) in GUIDE_TRACK" :key="stage.title" class="guide-home__stage">
          <span class="guide-home__stage-no">{{ index + 1 }}단계</span>
          <h4 class="guide-home__stage-title">{{ stage.title }}</h4>
          <p class="guide-home__stage-desc">{{ stage.desc }}</p>
          <ul class="guide-home__stage-links">
            <li v-for="slug in stage.slugs" :key="slug">
              <RouterLink :to="guideRoute(slug)" class="guide-home__link">{{
                titleOf(slug)
              }}</RouterLink>
            </li>
          </ul>
        </li>
      </ol>
    </SectionCard>

    <SectionCard title="역할별 가이드">
      <p class="guide-home__section-desc">내 역할에 맞는 화면 사용법을 찾습니다.</p>
      <x-segment-button v-model="role" :items="GUIDE_ROLES" label="역할" />
      <div class="guide-home__chapters">
        <section v-for="group in chapters" :key="group.chapter" class="guide-home__chapter">
          <h4 class="guide-home__chapter-title">{{ group.chapter }}</h4>
          <ul class="guide-home__chapter-links">
            <li v-for="guide in group.guides" :key="guide.slug">
              <RouterLink :to="guideRoute(guide.slug)" class="guide-home__link">{{
                guide.title
              }}</RouterLink>
            </li>
          </ul>
        </section>
      </div>
    </SectionCard>

    <SectionCard title="막혔을 때">
      <p class="guide-home__section-desc">자주 겪는 상황과 먼저 해 볼 일입니다.</p>
      <div class="guide-home__help">
        <section v-for="item in GUIDE_HELP" :key="item.q" class="guide-home__help-item">
          <h4 class="guide-home__help-title">{{ item.q }}</h4>
          <p class="guide-home__help-body">{{ item.a }}</p>
          <RouterLink
            v-if="item.link?.slug"
            :to="guideRoute(item.link.slug)"
            class="guide-home__link"
            >{{ item.link.label }}</RouterLink
          >
        </section>
        <section class="guide-home__help-item guide-home__help-item--ask">
          <h4 class="guide-home__help-title">가이드로 해결되지 않나요?</h4>
          <p class="guide-home__help-body">관리자에게 문의하면 답을 받을 수 있습니다.</p>
          <div>
            <x-button color="primary" size="small" text="문의 쓰기" :to="{ name: 'inquiry-new' }" />
          </div>
        </section>
      </div>
    </SectionCard>
  </template>
</template>

<style scoped>
.guide-home__desc,
.guide-home__section-desc {
  margin: 0;
  color: var(--x-color-fg-secondary);
}
.guide-home__section-desc {
  margin-bottom: var(--x-spacing-md);
}
.guide-home__search {
  width: 280px;
  max-width: 100%;
}
.guide-home__link {
  color: var(--x-color-fg-link);
}
.guide-home__link:hover {
  text-decoration: underline;
}
.guide-home__track {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: var(--x-spacing-md);
  margin: 0;
  padding: 0;
  list-style: none;
}
.guide-home__stage {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  padding: var(--x-spacing-lg) var(--x-spacing-lg-xl);
  border: var(--x-border-width-control) solid var(--x-color-border-secondary);
  border-radius: var(--x-radius-lg);
}
.guide-home__stage-no {
  color: var(--x-color-fg-primary-bold);
  font-size: 12px;
  font-weight: 600;
  line-height: 18px;
}
.guide-home__stage-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  line-height: 22px;
}
.guide-home__stage-desc {
  margin: 0 0 var(--x-spacing-sm);
  color: var(--x-color-fg-secondary);
}
.guide-home__stage-links,
.guide-home__chapter-links {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  margin: 0;
  padding: 0;
  list-style: none;
}
.guide-home__stage-links {
  margin-top: auto;
  padding-top: var(--x-spacing-sm);
  border-top: var(--x-border-width-md) solid var(--x-color-border-base);
}
.guide-home__chapters {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--x-spacing-md);
  margin-top: var(--x-spacing-lg);
}
.guide-home__chapter {
  padding: var(--x-spacing-lg) var(--x-spacing-lg-xl);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
.guide-home__chapter-title,
.guide-home__help-title {
  margin: 0 0 var(--x-spacing-sm);
  font-size: 14px;
  font-weight: 600;
  line-height: 20px;
}
.guide-home__help {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: var(--x-spacing-md);
}
.guide-home__help-item {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  padding: var(--x-spacing-lg) var(--x-spacing-lg-xl);
  border: var(--x-border-width-control) solid var(--x-color-border-secondary);
  border-radius: var(--x-radius-lg);
}
.guide-home__help-item--ask {
  border-color: transparent;
  background: var(--x-color-bg-secondary);
}
.guide-home__help-title {
  margin: 0;
}
.guide-home__help-body {
  margin: 0 0 var(--x-spacing-xs);
  color: var(--x-color-fg-secondary);
}
.guide-home__results {
  display: flex;
  flex-direction: column;
  margin: 0;
  padding: 0;
  list-style: none;
}
.guide-home__result {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: var(--x-spacing-xs) var(--x-spacing-sm);
  padding: var(--x-spacing-md) 0;
}
.guide-home__result + .guide-home__result {
  border-top: var(--x-border-width-md) solid var(--x-color-border-base);
}
.guide-home__result-title {
  font-weight: 600;
}
.guide-home__result-chapter {
  color: var(--x-color-fg-tertiary);
  font-size: 12px;
}
.guide-home__result-lead {
  flex-basis: 100%;
  margin: 0;
  color: var(--x-color-fg-secondary);
}
.guide-home__empty {
  margin: 0;
  padding: var(--x-spacing-xl);
  border: var(--x-border-width-md) dashed var(--x-color-border-divider);
  border-radius: var(--x-radius-lg);
  color: var(--x-color-fg-secondary);
  text-align: center;
}
@media (max-width: 1279px) {
  .guide-home__track {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
  .guide-home__help {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (max-width: 1023px) {
  .guide-home__track,
  .guide-home__chapters,
  .guide-home__help {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
