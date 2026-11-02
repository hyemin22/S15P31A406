import { describe, expect, it } from 'vitest'
import { memberLabel } from '@/lib/member'

describe('memberLabel', () => {
  it('사번은 이름 뒤 괄호에, 부서는 「 / 」 뒤에 붙이고 없는 정보는 뺀다', () => {
    expect(memberLabel({ name: '박민수', employeeNo: '9000012', department: 'A408' })).toBe(
      '박민수(9000012) / A408',
    )
    expect(memberLabel({ name: '박민수', employeeNo: null, department: 'A408' })).toBe(
      '박민수 / A408',
    )
    expect(memberLabel({ name: '박민수', employeeNo: '9000012', department: null })).toBe(
      '박민수(9000012)',
    )
    expect(memberLabel({ name: '박민수' })).toBe('박민수')
  })
})
