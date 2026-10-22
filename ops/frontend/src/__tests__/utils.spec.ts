import { describe, it, expect } from 'vitest'

import { cn } from '@/lib/utils'

describe('cn', () => {
  it('글자 크기 토큰과 색 클래스를 함께 쓰면 둘 다 남긴다', () => {
    expect(cn('text-caption', 'text-danger')).toBe('text-caption text-danger')
  })

  it('글자 크기 토큰끼리는 나중에 온 것만 남긴다', () => {
    expect(cn('text-sm', 'text-body')).toBe('text-body')
    expect(cn('text-page-title', 'text-card-title')).toBe('text-card-title')
  })
})
