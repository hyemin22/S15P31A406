// 규칙 본문(Markdown) 미리보기용의 작은 해석기입니다. 규칙 파일에 쓰는 문법(제목, 문단, 목록, 코드 블록, 인라인 코드, 굵게)만 다룹니다.
// HTML 문자열을 만들지 않고 블록 목록을 돌려주며, 화면은 이것을 Vue 템플릿으로 그립니다(v-html을 쓰지 않아 원문의 HTML이 실행되지 않음).
// 새 Markdown 라이브러리를 들이지 않으려고 직접 둡니다(ADR 0025).

export type MarkdownInline = { type: 'text' | 'code' | 'strong'; text: string }

export type MarkdownBlock =
  | { type: 'heading'; level: number; inlines: MarkdownInline[] }
  | { type: 'paragraph'; inlines: MarkdownInline[] }
  | { type: 'list'; ordered: boolean; items: MarkdownInline[][] }
  | { type: 'code'; language: string; text: string }

/** 한 줄 안의 인라인 코드(`x`)와 굵게(**x**)를 나눕니다. */
export function parseInline(text: string): MarkdownInline[] {
  const inlines: MarkdownInline[] = []
  const pattern = /`([^`]+)`|\*\*([^*]+)\*\*/g
  let last = 0
  for (const match of text.matchAll(pattern)) {
    const index = match.index ?? 0
    if (index > last) inlines.push({ type: 'text', text: text.slice(last, index) })
    if (match[1] !== undefined) inlines.push({ type: 'code', text: match[1] })
    else inlines.push({ type: 'strong', text: match[2] ?? '' })
    last = index + match[0].length
  }
  if (last < text.length) inlines.push({ type: 'text', text: text.slice(last) })
  return inlines
}

const LIST_ITEM = /^\s*(?:([-*])|(\d+)\.)\s+(.*)$/

/** Markdown을 블록 목록으로 나눕니다. */
export function parseMarkdown(source: string): MarkdownBlock[] {
  const blocks: MarkdownBlock[] = []
  const lines = source.replace(/\r\n/g, '\n').split('\n')
  let paragraph: string[] = []

  const flushParagraph = () => {
    if (paragraph.length)
      blocks.push({ type: 'paragraph', inlines: parseInline(paragraph.join(' ')) })
    paragraph = []
  }

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i] ?? ''
    const fence = line.match(/^\s*```(.*)$/)
    if (fence) {
      flushParagraph()
      const code: string[] = []
      i++
      while (i < lines.length && !(lines[i] ?? '').trimStart().startsWith('```')) {
        code.push(lines[i] ?? '')
        i++
      }
      blocks.push({ type: 'code', language: (fence[1] ?? '').trim(), text: code.join('\n') })
      continue
    }
    const heading = line.match(/^(#{1,6})\s+(.*)$/)
    if (heading) {
      flushParagraph()
      blocks.push({
        type: 'heading',
        level: heading[1]?.length ?? 1,
        inlines: parseInline(heading[2] ?? ''),
      })
      continue
    }
    const item = line.match(LIST_ITEM)
    if (item) {
      flushParagraph()
      const ordered = item[2] !== undefined
      const previous = blocks[blocks.length - 1]
      const text = parseInline(item[3] ?? '')
      if (previous?.type === 'list' && previous.ordered === ordered) previous.items.push(text)
      else blocks.push({ type: 'list', ordered, items: [text] })
      continue
    }
    if (!line.trim()) {
      flushParagraph()
      continue
    }
    paragraph.push(line.trim())
  }
  flushParagraph()
  return blocks
}
