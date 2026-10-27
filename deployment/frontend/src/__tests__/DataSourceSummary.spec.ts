import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'

import DataSourceSummary from '../components/dataSource/DataSourceSummary.vue'

describe('DataSourceSummary', () => {
  it('테이블명 없는 앱 전용 테이블은 종류와 세부 권한만 보여 준다', () => {
    const wrapper = mount(DataSourceSummary, {
      props: {
        dataSource: {
          displayName: '앱 전용 테이블',
          target: 'SHARED_RDBMS',
          key: null,
          permissions: ['PRIVATE_APP_TABLE'],
        },
      },
    })

    expect(wrapper.text()).toContain('앱 전용 테이블')
    expect(wrapper.find('.truncate').text()).toBe('공용 PostgreSQL · 앱 전용 테이블')
    expect(wrapper.text()).not.toContain('null')
  })
})
