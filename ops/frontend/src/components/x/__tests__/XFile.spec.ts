// x-file-uploader · x-file-downloader(첨부파일 표, S15P31A406-491)와 formatFileSize를 확인합니다.
import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import XFileDownloader from '../XFileDownloader.vue'
import XFileUploader from '../XFileUploader.vue'
import { formatFileSize, type XFileItem } from '../shared'

function file(name: string, size: number): File {
  return new File([new Uint8Array(size)], name)
}

/** 마지막으로 보낸 v-model 값 */
function lastModel(wrapper: { emitted: (name: string) => unknown[][] | undefined }): XFileItem[] {
  const events = wrapper.emitted('update:modelValue')!
  return events[events.length - 1]![0] as XFileItem[]
}

describe('formatFileSize', () => {
  it('1024 단위로 소수 한 자리까지 쓴다', () => {
    expect(formatFileSize(0)).toBe('0 B')
    expect(formatFileSize(1023)).toBe('1023 B')
    expect(formatFileSize(1536)).toBe('1.5 KB')
    expect(formatFileSize(100 * 1024 * 1024)).toBe('100 MB')
  })
})

describe('XFileUploader', () => {
  it('빈 목록이면 놓으라는 안내와 「총 0 (0 B / 상한)」을 보인다', () => {
    const wrapper = mount(XFileUploader, { props: { maxTotalBytes: 100 * 1024 * 1024 } })
    expect(wrapper.get('.x-file-uploader__count').text().replace(/\s+/g, ' ')).toBe(
      '총 0 (0 B / 100 MB)',
    )
    expect(wrapper.text()).toContain('첨부할 파일을 여기에 놓으세요.')
    expect(wrapper.findAll('button').map((button) => button.text())).toEqual(['파일찾기'])
  })

  it('고른 파일을 더하고, 형식이 다르거나 합계 상한을 넘게 되는 파일은 빼고 알린다', async () => {
    const wrapper = mount(XFileUploader, {
      props: { modelValue: [], maxTotalBytes: 100, extensions: ['png', 'txt'] },
    })
    const input = wrapper.get('input[type="file"]')
    Object.defineProperty(input.element, 'files', {
      value: [file('a.png', 40), file('b.exe', 10), file('c.txt', 50), file('d.png', 20)],
    })
    await input.trigger('change')

    const added = lastModel(wrapper)
    expect(added.map((item) => [item.name, item.size])).toEqual([
      ['a.png', 40],
      ['c.txt', 50],
    ])
    expect(added.every((item) => item.file instanceof File)).toBe(true)
    expect(
      wrapper.emitted('reject')!.map(([rejected, reason]) => [(rejected as File).name, reason]),
    ).toEqual([
      ['b.exe', 'type'],
      ['d.png', 'size'],
    ])
  })

  it('끌어다 놓은 파일과 add()로 넘긴 파일도 더하고, 체크한 파일은 「빼기」로 뺀다', async () => {
    const saved: XFileItem = { key: 'saved-1', name: '이전.png', size: 10, id: 1 }
    const wrapper = mount(XFileUploader, {
      props: { modelValue: [saved], maxTotalBytes: 100, extensions: ['png'] },
    })
    await wrapper.trigger('drop', { dataTransfer: { files: [file('drop.png', 5)] } })
    let files = lastModel(wrapper)
    expect(files.map((item) => item.name)).toEqual(['이전.png', 'drop.png'])

    await wrapper.setProps({ modelValue: files })
    ;(wrapper.vm as unknown as { add: (list: File[]) => void }).add([file('paste.png', 5)])
    files = lastModel(wrapper)
    await wrapper.setProps({ modelValue: files })
    expect(wrapper.get('.x-file-uploader__count').text().replace(/\s+/g, ' ')).toBe(
      '총 3 (20 B / 100 B)',
    )

    await wrapper.findAll('tbody input[type="checkbox"]')[0]!.setValue(true)
    const remove = wrapper.findAll('button').find((button) => button.text() === '빼기')!
    await remove.trigger('click')
    files = lastModel(wrapper)
    expect(files.map((item) => item.name)).toEqual(['drop.png', 'paste.png'])
  })

  it('막혀 있으면 더하지 않는다', async () => {
    const wrapper = mount(XFileUploader, {
      props: { modelValue: [], maxTotalBytes: 100, disabled: true },
    })
    await wrapper.trigger('drop', { dataTransfer: { files: [file('a.png', 5)] } })
    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
  })
})

describe('XFileDownloader', () => {
  it('파일명 · 크기를 표로 보이고, 이름을 누르면 download를 보낸다', async () => {
    const item: XFileItem = { key: 'saved-7', name: '화면.png', size: 2048, id: 7 }
    const wrapper = mount(XFileDownloader, { props: { files: [item] } })

    expect(wrapper.text()).toContain('2 KB')
    await wrapper.get('tbody button').trigger('click')
    expect(wrapper.emitted('download')).toEqual([[item]])
  })

  it('파일이 없으면 안내 문구를 보인다', () => {
    const wrapper = mount(XFileDownloader, { props: { files: [] } })
    expect(wrapper.text()).toContain('첨부 파일이 없습니다.')
  })
})
