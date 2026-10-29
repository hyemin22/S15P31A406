import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'

import DataSourceSummary from '../components/dataSource/DataSourceSummary.vue'

describe('DataSourceSummary', () => {
  it('테이블명 없는 앱 전용 DB은 종류와 세부 권한만 보여 준다', () => {
    const wrapper = mount(DataSourceSummary, {
      props: {
        dataSource: {
          displayName: '앱 전용 DB',
          target: 'SHARED_RDBMS',
          key: null,
          permissions: ['PRIVATE_APP_TABLE'],
        },
      },
    })

    expect(wrapper.text()).toContain('앱 전용 DB')
    expect(wrapper.find('.data-source-summary__detail').text()).toBe('공용 PostgreSQL · 앱 전용 DB')
    expect(wrapper.text()).not.toContain('null')
  })
})
