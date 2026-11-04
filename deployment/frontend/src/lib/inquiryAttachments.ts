// 문의 첨부(S15P31A406-491)를 쓰기 · 고치기 · 답 쓰기 화면이 함께 다루는 함수입니다.
// x-file-uploader는 고른 파일 목록만 들고, 실제 올리기 · 빼기는 글이나 답을 저장한 뒤 여기서 합니다.
import {
  removeInquiryAttachment,
  uploadInquiryAttachment,
  type InquiryAttachment,
} from '@/api/inquiry'
import { notify, type XFileItem } from '@/components/x'

/** 이미 올린 첨부를 x-file-uploader · x-file-downloader의 한 줄로 바꿉니다. */
export function attachmentItem(attachment: InquiryAttachment): XFileItem {
  return {
    key: `saved-${attachment.attachmentId}`,
    name: attachment.fileName,
    size: attachment.sizeBytes,
    id: attachment.attachmentId,
  }
}

/** x-file-uploader가 더하지 않은 파일을 알립니다. */
export function notifyRejected(file: File, reason: 'size' | 'type') {
  notify({
    text:
      reason === 'size'
        ? `「${file.name}」을(를) 더하면 합계 100MB를 넘어 더하지 않았습니다.`
        : `「${file.name}」은(는) 올릴 수 없는 형식입니다. 이미지(PNG · JPG · GIF · WebP), PDF, TXT만 올릴 수 있습니다.`,
    color: 'warning',
  })
}

/**
 * 붙여 넣은 내용에서 파일(스크린샷 등)만 꺼냅니다. 파일이 없으면 빈 목록이라 글자 붙여 넣기는 그대로 둡니다.
 * 브라우저가 「image.png」로 주는 스크린샷은 「스크린샷-20261104-153012.png」처럼 붙여 넣은 시각으로 이름을 바꿉니다.
 */
export function pastedFiles(event: ClipboardEvent, now = new Date()): File[] {
  const files = Array.from(event.clipboardData?.files ?? [])
  const pad = (value: number) => String(value).padStart(2, '0')
  const stamp =
    `${now.getFullYear()}${pad(now.getMonth() + 1)}${pad(now.getDate())}-` +
    `${pad(now.getHours())}${pad(now.getMinutes())}${pad(now.getSeconds())}`
  return files.map((file, index) => {
    if (!/^image\.\w+$/.test(file.name)) return file
    const suffix = files.length > 1 ? `-${index + 1}` : ''
    return new File([file], `스크린샷-${stamp}${suffix}.${file.name.split('.').pop()}`, {
      type: file.type,
    })
  })
}

/**
 * 저장한 글 · 답의 첨부를 화면 목록과 맞춥니다. 목록에서 뺀 첨부를 먼저 빼고, 새 파일을 하나씩 올립니다.
 * 실패한 파일 이름을 돌려주며, 실패해도 나머지는 계속합니다.
 */
export async function syncAttachments(
  inquiryId: number,
  items: XFileItem[],
  saved: InquiryAttachment[] = [],
  replyId?: number,
): Promise<string[]> {
  const failed: string[] = []
  const kept = new Set(items.map((item) => item.id).filter((id) => id != null))
  for (const attachment of saved) {
    if (kept.has(attachment.attachmentId)) continue
    await removeInquiryAttachment(inquiryId, attachment.attachmentId).catch(() =>
      failed.push(attachment.fileName),
    )
  }
  for (const item of items) {
    if (!item.file) continue
    await uploadInquiryAttachment(inquiryId, item.file, replyId).catch(() => failed.push(item.name))
  }
  return failed
}

/** 올리거나 빼지 못한 첨부가 있으면 알립니다. */
export function notifyAttachmentFailures(failed: string[]) {
  if (!failed.length) return
  notify({
    text: `첨부 ${failed.length}개를 처리하지 못했습니다(${failed.join(', ')}). 잠시 후 다시 시도해 주세요.`,
    color: 'warning',
  })
}
