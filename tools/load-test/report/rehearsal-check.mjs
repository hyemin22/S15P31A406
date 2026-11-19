#!/usr/bin/env node
// 리허설(rehearse.sh)에서 시나리오 결과 하나를 판정합니다. 보고서(report.json)에 요청이 있고 check 실패가 없으면 통과입니다.
// 2026-11-19 ST-04 첫 실행처럼 k6가 정상 종료했지만 요청을 하나도 보내지 못한 경우를 실패로 잡습니다.
//   node tools/load-test/report/rehearsal-check.mjs <결과 폴더>    → 한 줄 요약을 출력하고, 실패면 종료 코드 1
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export function judge(report) {
  const requests = (report.stages || []).reduce((a, s) => a + (s.requests || 0), 0);
  const checks = report.checks || [];
  const fails = checks.reduce((a, c) => a + (c.fails || 0), 0);
  const failed = checks.filter((c) => c.fails > 0).map((c) => c.name);
  const ok = requests > 0 && fails === 0;
  const text = `요청 ${requests}건, check 실패 ${fails}건${failed.length ? `(${failed.join(', ')})` : ''}${requests === 0 ? ', 요청을 하나도 보내지 못함' : ''}`;
  return { ok, requests, fails, text };
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const dir = process.argv[2];
  const file = dir && path.join(dir, 'report.json');
  if (!file || !fs.existsSync(file)) {
    console.log('보고서(report.json)가 없음');
    process.exit(1);
  }
  const r = judge(JSON.parse(fs.readFileSync(file, 'utf8')));
  console.log(r.text);
  process.exit(r.ok ? 0 : 1);
}
