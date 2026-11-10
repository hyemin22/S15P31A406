<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import GuideShot from '@/components/guide/GuideShot.vue'
import GuideSteps from '@/components/guide/GuideSteps.vue'
import { GUIDE_ROLE_LABELS, findGuide, guideNeighbors } from '@/lib/guide/guides'
import { guideLinkRoute, guideRoute } from '@/lib/guide/links'
import { pageTitle } from '@/router/title'

// GUIDE-01 가이드 문서(S15P31A406-39). 사용 매뉴얼의 한 장을 할 일 순서대로 보여 줍니다.
// 구역이 둘 이상이면 오른쪽에 단계 목록을 두고, 지금 읽는 단계를 표시합니다.
const props = defineProps<{ slug: string }>()
const route = useRoute()

const guide = computed(() => findGuide(props.slug))
const neighbors = computed(() => guideNeighbors(props.slug))
const numbered = computed(() => (guide.value?.sections.length ?? 0) > 1)
const toc = computed(() => {
  const current = guide.value
  if (!current) return []
  const items = current.sections.map((section, index) => ({
    id: `step-${index + 1}`,
    label: section.title ?? `${index + 1}단계`,
    no: String(index + 1),
  }))
  if (current.trouble?.length) items.push({ id: 'trouble', label: '막히면', no: '' })
  return items
})
const activeId = ref('')
const copied = ref('')
const copyError = ref('')
/** 「검토할 것」 체크 상태. 읽는 사람이 화면에서만 쓰고 저장하지 않습니다. */
const reviewed = ref<string[]>([])

// 탭 제목은 라우터가 「가이드」로 정한 뒤, 가이드 제목으로 바꿉니다.
watch(
  guide,
  (current) => {
    if (current) document.title = pageTitle(current.title)
    copied.value = ''
    copyError.value = ''
    reviewed.value = []
  },
  { immediate: true },
)

async function copyPrompt(text: string) {
  copied.value = ''
  copyError.value = ''
  try {
    await navigator.clipboard.writeText(text)
    copied.value = text
  } catch {
    copyError.value = '복사하지 못했어요. 문구를 마우스로 선택한 뒤 Ctrl+C로 복사해 주세요.'
  }
}

// 주소의 #step-N으로 들어오면 그 구역으로 내립니다. 라우터에 스크롤 설정이 없어 화면이 직접 합니다.
function scrollToHash() {
  const id = route.hash.slice(1)
  if (!id) return
  void nextTick(() => document.getElementById(id)?.scrollIntoView({ block: 'start' }))
}
watch(() => route.hash, scrollToHash)

let observer: IntersectionObserver | null = null
function observeSections() {
  observer?.disconnect()
  if (typeof IntersectionObserver === 'undefined') return
  observer = new IntersectionObserver(
    (entries) => {
      for (const entry of entries) if (entry.isIntersecting) activeId.value = entry.target.id
    },
    { rootMargin: '-80px 0px -60% 0px' },
  )
  for (const item of toc.value) {
    const element = document.getElementById(item.id)
    if (element) observer.observe(element)
  }
}
watch(
  () => props.slug,
  () => {
    activeId.value = ''
    void nextTick(observeSections)
  },
)
onMounted(() => {
  observeSections()
  scrollToHash()
})
onBeforeUnmount(() => observer?.disconnect())
</script>

<template>
  <template v-if="guide">
    <PageHeader :title="guide.title" :breadcrumbs="[{ label: '가이드', to: { name: 'guide' } }]">
      <template #description>
        <p class="guide-article__lead">{{ guide.lead }}</p>
        <div class="guide-article__meta">
          <x-badge v-for="role in guide.roles" :key="role" color="primary" size="small">{{
            GUIDE_ROLE_LABELS[role]
          }}</x-badge>
          <span class="guide-article__menu"
            ><span class="guide-article__menu-label">화면 위치</span>{{ guide.menu }}</span
          >
        </div>
      </template>
    </PageHeader>

    <div class="guide-article" :class="{ 'guide-article--with-toc': toc.length > 1 }">
      <article class="guide-article__body">
        <section
          v-if="guide.before?.length"
          class="guide-article__before"
          aria-label="시작하기 전에"
        >
          <h2 class="guide-article__before-title">시작하기 전에</h2>
          <ul class="guide-article__checks">
            <li v-for="item in guide.before" :key="item.text">
              <x-icon icon="check" size="sm" class="guide-article__check-icon" />
              <span
                >{{ item.text }}
                <RouterLink
                  v-if="item.slug"
                  :to="guideRoute(item.slug)"
                  class="guide-article__link"
                  >{{ findGuide(item.slug)?.title }}</RouterLink
                ></span
              >
            </li>
          </ul>
        </section>

        <section
          v-for="(section, index) in guide.sections"
          :id="`step-${index + 1}`"
          :key="index"
          class="guide-article__section"
        >
          <h2 v-if="section.title" class="guide-article__section-title">
            <span v-if="numbered" class="guide-article__section-no">{{ index + 1 }}</span>
            {{ section.title }}
          </h2>
          <p v-if="section.body" class="guide-article__text">{{ section.body }}</p>
          <div v-if="section.prompt" class="guide-article__prompt">
            <span class="guide-article__prompt-label">AI에게 이렇게 말하세요</span>
            <q class="guide-article__prompt-text">{{ section.prompt }}</q>
            <x-button
              size="small"
              :icon="copied === section.prompt ? 'check' : 'copy-01'"
              :text="copied === section.prompt ? '복사했어요' : '복사'"
              @click="copyPrompt(section.prompt)"
            />
          </div>
          <GuideShot v-if="section.shot" :shot="section.shot" />
          <GuideSteps v-if="section.steps?.length" :steps="section.steps" />
          <ol v-if="section.stages?.length" class="guide-article__stages" aria-label="진행 단계">
            <li v-for="(stage, stageIndex) in section.stages" :key="stage">
              <span v-if="stageIndex" class="guide-article__stage-arrow" aria-hidden="true">›</span>
              <span class="guide-article__stage">{{ stage }}</span>
            </li>
          </ol>
          <dl v-if="section.terms?.length" class="guide-article__terms">
            <div v-for="term in section.terms" :key="term.term" class="guide-article__term">
              <dt>{{ term.term }}</dt>
              <dd>{{ term.desc }}</dd>
            </div>
          </dl>
          <div v-if="section.checklist?.length" class="guide-article__review">
            <h3 class="guide-article__review-title">검토할 것</h3>
            <x-checkbox-field
              v-model="reviewed"
              :items="section.checklist.map((item) => ({ text: item, value: item }))"
              vertical
              aria-label="검토할 것"
            />
          </div>
          <div v-if="section.choices?.length" class="guide-article__choices">
            <div
              v-for="choice in section.choices"
              :key="choice.title"
              class="guide-article__choice"
            >
              <h3 class="guide-article__choice-title">{{ choice.title }}</h3>
              <p class="guide-article__choice-body">{{ choice.body }}</p>
              <RouterLink
                :to="guideLinkRoute(choice.link, guide.slug)"
                class="guide-article__link"
                >{{ choice.link.label }}</RouterLink
              >
            </div>
          </div>
          <p v-if="section.tip" class="guide-article__notice">
            <x-icon icon="info-circle" size="sm" class="guide-article__notice-icon" />
            <span
              >{{ section.tip }}
              <RouterLink
                v-if="section.tipLink"
                :to="guideLinkRoute(section.tipLink, guide.slug)"
                class="guide-article__link"
                >{{ section.tipLink.label }}</RouterLink
              ></span
            >
          </p>
        </section>

        <p v-if="copyError" role="alert" class="guide-article__error">{{ copyError }}</p>

        <section v-if="guide.ai" class="guide-article__section" aria-label="AI 도구로 하기">
          <div class="guide-article__prompt">
            <span class="guide-article__prompt-label">AI에게 이렇게 말해도 됩니다</span>
            <q class="guide-article__prompt-text">{{ guide.ai.prompt }}</q>
            <x-button
              size="small"
              :icon="copied === guide.ai.prompt ? 'check' : 'copy-01'"
              :text="copied === guide.ai.prompt ? '복사했어요' : '복사'"
              @click="copyPrompt(guide.ai.prompt)"
            />
          </div>
          <p class="guide-article__text guide-article__text--sub">{{ guide.ai.body }}</p>
        </section>

        <p v-if="guide.tip" class="guide-article__notice guide-article__notice--tip">
          <x-icon icon="info-circle" size="sm" class="guide-article__notice-icon" />
          <span>{{ guide.tip }}</span>
        </p>
        <p v-if="guide.warning" class="guide-article__notice guide-article__notice--warning">
          <x-icon icon="alert-triangle" size="sm" class="guide-article__notice-icon" />
          <span>{{ guide.warning }}</span>
        </p>

        <section v-if="guide.trouble?.length" id="trouble" class="guide-article__trouble">
          <h2 class="guide-article__trouble-title">막히면</h2>
          <dl class="guide-article__trouble-list">
            <div v-for="item in guide.trouble" :key="item.q">
              <dt>{{ item.q }}</dt>
              <dd>
                {{ item.a }}
                <RouterLink
                  v-if="item.link"
                  :to="guideLinkRoute(item.link, guide.slug)"
                  class="guide-article__link"
                  >{{ item.link.label }}</RouterLink
                >
              </dd>
            </div>
          </dl>
        </section>

        <div class="guide-article__ask">
          <span>가이드로 해결되지 않나요? 관리자에게 문의하면 답을 받을 수 있습니다.</span>
          <x-button color="primary" size="small" text="문의 쓰기" :to="{ name: 'inquiry-new' }" />
        </div>

        <nav class="guide-article__pager" aria-label="이전 · 다음 가이드">
          <RouterLink
            v-if="neighbors.prev"
            :to="guideRoute(neighbors.prev.slug)"
            class="guide-article__pager-link"
          >
            <small>이전</small><strong>{{ neighbors.prev.title }}</strong>
          </RouterLink>
          <span v-else />
          <RouterLink
            v-if="neighbors.next"
            :to="guideRoute(neighbors.next.slug)"
            class="guide-article__pager-link guide-article__pager-link--next"
          >
            <small>다음</small><strong>{{ neighbors.next.title }}</strong>
          </RouterLink>
        </nav>
      </article>

      <aside v-if="toc.length > 1" class="guide-article__toc" aria-label="이 가이드의 단계">
        <h2 class="guide-article__toc-title">이 가이드의 단계</h2>
        <a
          v-for="item in toc"
          :key="item.id"
          :href="`#${item.id}`"
          class="guide-article__toc-link"
          :class="{ 'guide-article__toc-link--active': activeId === item.id }"
          :aria-current="activeId === item.id ? 'location' : undefined"
          ><span class="guide-article__toc-no">{{ item.no || '·' }}</span
          >{{ item.label }}</a
        >
      </aside>
    </div>
  </template>

  <template v-else>
    <PageHeader title="가이드" />
    <SectionCard>
      <div class="guide-article__missing">
        <p>찾는 가이드가 없습니다. 주소가 바뀌었거나 없어진 가이드입니다.</p>
        <x-button size="small" text="가이드 홈으로" :to="{ name: 'guide' }" />
      </div>
    </SectionCard>
  </template>
</template>

<style scoped>
.guide-article__lead {
  margin: 0;
  font-size: 14px;
  line-height: 22px;
}
.guide-article__meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
  margin-top: var(--x-spacing-sm);
}
.guide-article__menu {
  color: var(--x-color-fg-secondary);
}
.guide-article__menu-label {
  margin-right: var(--x-spacing-xs);
  color: var(--x-color-fg-tertiary);
  font-weight: 500;
}
.guide-article {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--x-spacing-lg);
  align-items: start;
}
.guide-article--with-toc {
  grid-template-columns: minmax(0, 1fr) 240px;
}
.guide-article__body {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xl);
  min-width: 0;
  padding: var(--x-spacing-xl) var(--x-spacing-4xl) var(--x-spacing-3xl);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-base);
}
.guide-article__link {
  color: var(--x-color-fg-link);
}
.guide-article__link:hover {
  text-decoration: underline;
}
.guide-article__before {
  padding: var(--x-spacing-md) var(--x-spacing-lg-xl);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
.guide-article__before-title {
  margin: 0 0 var(--x-spacing-xs);
  font-size: 14px;
  font-weight: 600;
}
.guide-article__checks {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  margin: 0;
  padding: 0;
  list-style: none;
}
.guide-article__checks li {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-sm);
}
.guide-article__check-icon {
  flex: none;
  margin-top: 2px;
  color: var(--x-color-fg-primary);
}
.guide-article__section {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-md);
  scroll-margin-top: var(--x-spacing-6xl);
}
.guide-article__section + .guide-article__section {
  padding-top: var(--x-spacing-xl);
  border-top: var(--x-border-width-md) solid var(--x-color-border-base);
}
.guide-article__section-title {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  line-height: 28px;
}
.guide-article__section-no {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 24px;
  height: 24px;
  padding: 0 var(--x-spacing-sm);
  border-radius: var(--x-radius-sm);
  background: var(--x-color-bg-primary-tint);
  color: var(--x-color-fg-primary-bold);
  font-size: 12px;
  font-weight: 700;
}
.guide-article__text {
  margin: 0;
  font-size: 14px;
  line-height: 22px;
}
.guide-article__text--sub {
  color: var(--x-color-fg-secondary);
}
.guide-article__prompt {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-md) var(--x-spacing-md) var(--x-spacing-md) var(--x-spacing-lg);
  border: var(--x-border-width-control) solid var(--x-color-border-secondary);
  border-radius: var(--x-radius-lg);
}
.guide-article__prompt-label {
  color: var(--x-color-fg-tertiary);
  font-size: 12px;
  font-weight: 600;
}
.guide-article__prompt-text {
  flex: 1 1 auto;
  font-size: 15px;
  font-weight: 600;
  quotes: none;
}
.guide-article__stages {
  display: flex;
  flex-wrap: wrap;
  gap: var(--x-spacing-sm);
  margin: 0;
  padding: 0;
  list-style: none;
}
.guide-article__stages li {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.guide-article__stage {
  display: inline-flex;
  align-items: center;
  height: 28px;
  padding: 0 var(--x-spacing-md);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-sm);
  font-weight: 500;
}
.guide-article__stage-arrow {
  color: var(--x-color-fg-hint);
}
.guide-article__terms {
  display: flex;
  flex-direction: column;
  margin: 0;
  border-top: var(--x-border-width-md) solid var(--x-color-border-base);
}
.guide-article__term {
  display: grid;
  grid-template-columns: 160px minmax(0, 1fr);
  gap: var(--x-spacing-lg);
  padding: var(--x-spacing-md) 0;
  border-bottom: var(--x-border-width-md) solid var(--x-color-border-base);
  font-size: 14px;
  line-height: 22px;
}
.guide-article__term dt {
  font-weight: 600;
}
.guide-article__term dd {
  margin: 0;
}
.guide-article__review {
  padding: var(--x-spacing-md) var(--x-spacing-lg-xl);
  border: var(--x-border-width-control) solid var(--x-color-border-secondary);
  border-radius: var(--x-radius-lg);
}
.guide-article__review-title,
.guide-article__choice-title {
  margin: 0 0 var(--x-spacing-xs);
  font-size: 14px;
  font-weight: 600;
}
.guide-article__choices {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--x-spacing-md);
}
.guide-article__choice {
  padding: var(--x-spacing-lg) var(--x-spacing-lg-xl);
  border: var(--x-border-width-control) solid var(--x-color-border-secondary);
  border-radius: var(--x-radius-lg);
}
.guide-article__choice-body {
  margin: 0 0 var(--x-spacing-sm);
  color: var(--x-color-fg-secondary);
  font-size: 14px;
  line-height: 22px;
}
.guide-article__notice {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-sm);
  margin: 0;
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-badge-info-bg);
  font-size: 14px;
  line-height: 22px;
}
.guide-article__notice-icon {
  flex: none;
  margin-top: 3px;
  color: var(--x-color-badge-info-fg);
}
.guide-article__notice--tip {
  background: var(--x-color-bg-secondary);
}
.guide-article__notice--tip .guide-article__notice-icon {
  color: var(--x-color-fg-tertiary);
}
.guide-article__notice--warning {
  background: var(--x-color-badge-warning-bg);
}
.guide-article__notice--warning .guide-article__notice-icon {
  color: var(--x-color-badge-warning-fg);
}
.guide-article__error {
  margin: 0;
  color: var(--x-color-fg-error);
}
.guide-article__trouble {
  padding: var(--x-spacing-lg) var(--x-spacing-lg-xl);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
  scroll-margin-top: var(--x-spacing-6xl);
}
.guide-article__trouble-title {
  margin: 0 0 var(--x-spacing-sm);
  font-size: 16px;
  font-weight: 700;
}
.guide-article__trouble-list {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  margin: 0;
  font-size: 14px;
  line-height: 22px;
}
.guide-article__trouble-list dt {
  font-weight: 600;
}
.guide-article__trouble-list dd {
  margin: 0;
  color: var(--x-color-fg-secondary);
}
.guide-article__ask {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
  padding-top: var(--x-spacing-lg);
  border-top: var(--x-border-width-md) solid var(--x-color-border-base);
  color: var(--x-color-fg-secondary);
}
.guide-article__pager {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--x-spacing-md);
}
.guide-article__pager-link {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border: var(--x-border-width-control) solid var(--x-color-border-secondary);
  border-radius: var(--x-radius-lg);
}
.guide-article__pager-link:hover {
  border-color: var(--x-color-border-hover);
}
.guide-article__pager-link small {
  color: var(--x-color-fg-secondary);
  font-size: 12px;
}
.guide-article__pager-link strong {
  font-size: 14px;
  font-weight: 600;
}
.guide-article__pager-link--next {
  text-align: right;
}
.guide-article__toc {
  position: sticky;
  top: var(--x-spacing-lg);
  display: flex;
  flex-direction: column;
  padding: var(--x-spacing-lg) 0;
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-base);
}
.guide-article__toc-title {
  margin: 0 0 var(--x-spacing-xs);
  padding: 0 var(--x-spacing-lg);
  color: var(--x-color-fg-secondary);
  font-size: 13px;
  font-weight: 600;
}
.guide-article__toc-link {
  display: flex;
  gap: var(--x-spacing-sm);
  padding: 7px var(--x-spacing-lg);
  border-left: var(--x-border-width-lg) solid transparent;
  font-size: 13px;
  line-height: 18px;
}
.guide-article__toc-link:hover {
  background: var(--x-color-bg-hover);
}
.guide-article__toc-link--active {
  border-left-color: var(--x-color-bg-primary);
  color: var(--x-color-fg-primary-bold);
  font-weight: 600;
}
.guide-article__toc-no {
  flex: none;
  width: 12px;
  color: var(--x-color-fg-hint);
  font-weight: 600;
}
.guide-article__toc-link--active .guide-article__toc-no {
  color: var(--x-color-fg-primary-bold);
}
.guide-article__missing {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--x-spacing-md);
}
.guide-article__missing p {
  margin: 0;
}
@media (max-width: 1279px) {
  .guide-article--with-toc {
    grid-template-columns: minmax(0, 1fr);
  }
  .guide-article__toc {
    display: none;
  }
  .guide-article__body {
    padding: var(--x-spacing-lg) var(--x-spacing-xl) var(--x-spacing-xl);
  }
}
@media (max-width: 767px) {
  .guide-article__choices {
    grid-template-columns: minmax(0, 1fr);
  }
  .guide-article__term {
    grid-template-columns: minmax(0, 1fr);
    gap: var(--x-spacing-xs);
  }
}
</style>
