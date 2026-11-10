import { describe, expect, it } from 'vitest'
import {
  GUIDE_HELP,
  GUIDE_TRACK,
  GUIDES,
  defaultGuideRole,
  guideChapters,
  guideNeighbors,
  searchGuides,
  type GuideLink,
} from '@/lib/guide/guides'
import { guideImageNames, guideImageUrl } from '@/lib/guide/images'

// 가이드 데이터(S15P31A406-39)가 서로 맞는지 봅니다: 링크 대상, 이미지 파일, 화면 표시 번호와 단계 번호.
const slugs = new Set(GUIDES.map((guide) => guide.slug))

function linksOf(): GuideLink[] {
  return GUIDES.flatMap((guide) => [
    ...guide.sections.flatMap((section) => [
      ...(section.tipLink ? [section.tipLink] : []),
      ...(section.choices ?? []).map((choice) => choice.link),
    ]),
    ...(guide.trouble ?? []).flatMap((item) => (item.link ? [item.link] : [])),
  ])
}

describe('가이드 데이터', () => {
  it('주소(slug)가 겹치지 않고 주소에 쓸 수 있는 글자만 쓴다', () => {
    expect(slugs.size).toBe(GUIDES.length)
    for (const slug of slugs) expect(slug).toMatch(/^[a-z0-9-]+$/)
  })

  it('홈 · 시작하기 전에 · 링크가 가리키는 가이드가 모두 있다', () => {
    const targets = [
      ...GUIDE_TRACK.flatMap((stage) => stage.slugs),
      ...GUIDE_HELP.flatMap((item) => (item.link?.slug ? [item.link.slug] : [])),
      ...GUIDES.flatMap((guide) =>
        (guide.before ?? []).flatMap((item) => (item.slug ? [item.slug] : [])),
      ),
      ...linksOf().flatMap((link) => (link.slug ? [link.slug] : [])),
    ]
    expect(targets.filter((slug) => !slugs.has(slug))).toEqual([])
  })

  it('같은 가이드 안의 구역 링크는 있는 구역을 가리킨다', () => {
    const broken: string[] = []
    for (const guide of GUIDES) {
      const anchors = guide.sections
        .flatMap((section) => [section.tipLink, ...(section.choices ?? []).map((c) => c.link)])
        .filter((link): link is GuideLink => !!link?.anchor && !link.slug)
      for (const link of anchors) {
        const index = Number(link.anchor!.replace('step-', ''))
        if (!(index >= 1 && index <= guide.sections.length))
          broken.push(`${guide.slug} ${link.anchor}`)
      }
    }
    expect(broken).toEqual([])
  })

  it('모든 캡처 파일이 있고, 쓰지 않는 파일도 없다', () => {
    const used = GUIDES.flatMap((guide) =>
      guide.sections.flatMap((s) => (s.shot ? [s.shot.image] : [])),
    )
    expect(used.filter((image) => !guideImageUrl(image))).toEqual([])
    expect(new Set(used)).toEqual(new Set(guideImageNames()))
  })

  it('화면 표시 번호와 단계 번호가 1부터 빠짐없이 짝을 이룬다', () => {
    const mismatched: string[] = []
    for (const guide of GUIDES) {
      for (const section of guide.sections) {
        if (!section.shot) continue
        const marked = [...new Set(section.shot.marks.map((mark) => mark.n))].sort((a, b) => a - b)
        const stepNumbers = (section.steps ?? []).flatMap((step) => (step.n ? [step.n] : []))
        const sequential = marked.every((n, index) => n === index + 1)
        if (!sequential || stepNumbers.join() !== marked.join())
          mismatched.push(`${guide.slug} ${section.title ?? ''}`)
      }
    }
    expect(mismatched).toEqual([])
  })

  it('표시는 이미지 안에 있다', () => {
    for (const guide of GUIDES) {
      for (const mark of guide.sections.flatMap((s) => s.shot?.marks ?? [])) {
        expect(mark.x).toBeGreaterThanOrEqual(0)
        expect(mark.y).toBeGreaterThanOrEqual(0)
        expect(mark.x + mark.w).toBeLessThanOrEqual(100.1)
        expect(mark.y + mark.h).toBeLessThanOrEqual(100.1)
      }
    }
  })
})

describe('가이드 찾기', () => {
  it('역할마다 장을 가이드 순서대로 묶는다', () => {
    expect(guideChapters('all').map((group) => group.chapter)).toEqual([
      'GSCode 소개',
      '시작하기',
      '앱 사용하기',
      '문의하기',
    ])
    expect(guideChapters('approver').map((group) => group.chapter)).toEqual(['배포 승인'])
    expect(guideChapters('admin').map((group) => group.chapter)).toEqual(['배포 승인', '운영 관리'])
    const maker = guideChapters('maker')
    expect(
      maker.find((group) => group.chapter === '확인용 배포와 공개 요청')?.guides.map((g) => g.slug),
    ).toEqual(['dev-deploy', 'deploy-failed', 'publish-request', 'publish-status'])
  })

  it('검색은 제목 · 단계 설명에서 띄어쓰기를 무시하고 찾는다', () => {
    expect(searchGuides('공개요청').map((guide) => guide.slug)).toEqual(
      expect.arrayContaining(['publish-request', 'publish-status']),
    )
    expect(searchGuides('연결 해제').map((guide) => guide.slug)).toContain('ai-connection')
    expect(searchGuides('   ')).toEqual([])
    expect(searchGuides('없는낱말xyz')).toEqual([])
  })

  it('앞뒤 가이드는 가이드 순서를 따른다', () => {
    expect(guideNeighbors('gscode-overview').prev).toBeUndefined()
    expect(guideNeighbors('dev-deploy').prev?.slug).toBe('design-and-build')
    expect(guideNeighbors('dev-deploy').next?.slug).toBe('deploy-failed')
    expect(guideNeighbors('ops-rules-notify').next).toBeUndefined()
    expect(guideNeighbors('none')).toEqual({})
  })

  it('역할로 처음 보여 줄 역할 버튼을 고른다', () => {
    expect(defaultGuideRole(['ADMIN'])).toBe('admin')
    expect(defaultGuideRole(['REVIEWER'])).toBe('approver')
    expect(defaultGuideRole(['DEVELOPER'])).toBe('maker')
    expect(defaultGuideRole(undefined)).toBe('maker')
  })
})
