import { createCn } from 'cn/config'

// main.css의 글자 크기 토큰(text-body 등)을 font-size로 등록합니다.
// 등록하지 않으면 cn이 색 클래스로 보고, text-danger 같은 색과 합칠 때 글자 크기를 지웁니다.
export const cn = createCn({
  extend: {
    classGroups: {
      'font-size': [{ text: ['body', 'caption', 'card-title', 'page-title'] }],
    },
  },
})
