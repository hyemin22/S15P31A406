"""Conversational gscode-plan flow (AskUserQuestion + one HTML screen preview), checked with the Mock driver mock/plan-conversation.mjs.

The driver plays the Agent with scripted answers against mock/server.mjs. It verifies the question flow, message format,
preview reuse, plan-file preservation and creation gate as written in skills/gscode-plan; it is not a test of Claude itself
or of the Desktop preview pane (see tests/agent-planning-ux.md for that).
Preview tests run only on Windows (PowerShell); everything else runs anywhere Node.js is installed.
"""
import json, os, pathlib, re, subprocess, sys, tempfile, unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
SKILL_DIR = ROOT.parents[1] / 'plugins/gscode/skills/gscode-plan'   # skill ships in the GSCode plugin
DRIVER = ROOT / 'mock/plan-conversation.mjs'
PREVIEW = SKILL_DIR / 'scripts/preview.ps1'
FLOW = json.loads((SKILL_DIR / 'references/question-flow.json').read_text('utf-8'))
WINDOWS = sys.platform == 'win32'
HEADER = re.compile(r'^\*\*GSCode · 서비스 기획\*\* · (기존 앱 확인|기능 선택|디자인 선택|자료와 이용 범위|기획 확인) \(\d/5\)$|^\*\*GSCode · 프로젝트 만들기\*\*$')
# Nothing technical may reach the user: tool names, JSON/ids, file paths, English field values, internal states, "Mock".
FORBIDDEN = re.compile(r'search_|get_rule|create_project|get_project|open_planning|session_id|JSON|\.png|\.ps1|\.html|AskUserQuestion|SendUserFile|'
                       r'frontend|fullstack|own_department|all_departments|designated_users|read_only|write_requested|template|'
                       r'PENDING|APPROVED|FORBIDDEN|UNAVAILABLE|NOT_FOUND|deferred|unconfirmed|정책|개발 규칙|'
                       r'Mock|MCP|[A-Za-z]:[\\/]|gscode-preview|gscode-mockups|\{')
LINK = re.compile(r'\[화면 미리보기\]\((file:///[^)]+)\)')
FALLBACK = '화면 미리보기를 클릭해 디자인을 확인해주세요.'

BASE_ANSWERS = {
    'similar_app': {'labels': ['새 앱 만들기']},
    'features': {'labels': ['월별 추이 그래프', '부서별 비교 그래프']},
    'design': {'labels': ['A. 한 화면형']},
    'data_sources': {'labels': ['회사 내부 자료']},
    'sales_basis': {'labels': ['매출 확정 기준']},
    'metrics': {'labels': ['매출액']},
    'period': {'labels': ['최근 1년']},
    'refresh': {'labels': ['하루 한 번']},
    'data_operation': {'labels': ['보기만 해요']},
    'data_scope': {'labels': ['전체 부서']},
    'project_name': {'labels': ['영업 실적 대시보드']},
    'plan_confirm': {'labels': ['이대로 확정']},
}
PLATFORM_READY = {'platform_ready': True, 'template_id': 'template-mock', 'allowed_visibility': [
    {'label': '사내 전체', 'value': 'INTERNAL_MOCK'}, {'label': '우리 부서만', 'value': 'DEPARTMENT_MOCK'}]}


# What the Agent reads off the request below before asking anything: '매출' and '부서별'.
KNOWN = {'data_subject': ['sales'], 'breakdown': 'department'}


def run(answers=None, **extra):
    sc = {'request': '영업팀 실적 대시보드. 월별 매출 추이와 부서별 비교', 'mcp_scenario': 'ready', 'known': KNOWN,
          'name_suggestions': ['영업 실적 대시보드', '영업 매출 현황판'], 'answers': {**BASE_ANSWERS, **(answers or {})}, **extra}
    with tempfile.TemporaryDirectory() as d:
        f = pathlib.Path(d) / 'scenario.json'
        f.write_text(json.dumps(sc, ensure_ascii=False), 'utf-8')
        r = subprocess.run(['node', str(DRIVER), str(f)], capture_output=True, text=True, encoding='utf-8', timeout=300)
    if r.returncode: raise AssertionError(r.stderr)
    return json.loads(r.stdout)


def questions(result):
    return [t for t in result['transcript'] if t['kind'] == 'question']


def user_messages(result):
    return [t for t in result['transcript'] if t['kind'] in ('question', 'message')]


def visible(text):
    """What the user reads: a preview link shows only its label."""
    return LINK.sub('[화면 미리보기]', text)


class FullFlowTest(unittest.TestCase):
    """The sales dashboard scenario from the test session: trend + departments, design A, internal data, all departments."""

    @classmethod
    def setUpClass(cls):
        cls.r = run()

    def test_question_order(self):
        self.assertEqual(self.r['asked'], ['similar_app', 'features', 'design', 'data_sources', 'sales_basis', 'metrics', 'period', 'refresh',
                                           'data_operation', 'data_scope', 'project_name', 'plan_confirm'])

    def test_preview_shown_before_feature_and_design_questions(self):
        kinds = [(t['kind'], t.get('stage') if t['kind'] == 'preview' else t.get('step')) for t in self.r['transcript']]
        self.assertLess(kinds.index(('preview', 'features')), kinds.index(('question', 'features')))
        self.assertLess(kinds.index(('question', 'features')), kinds.index(('preview', 'design')))
        self.assertLess(kinds.index(('preview', 'design')), kinds.index(('question', 'design')))
        self.assertLess(kinds.index(('question', 'design')), kinds.index(('preview', 'final')))

    @unittest.skipUnless(WINDOWS, 'preview script is Windows-only')
    def test_one_preview_file_is_reused_then_cleaned(self):
        p = self.r['previews']
        self.assertEqual([x['stage'] for x in p], ['features', 'design', 'final'])
        self.assertEqual(len({x['path'] for x in p}), 1)
        self.assertEqual([x['created'] for x in p], [True, False, False])
        self.assertEqual([x['revision'] for x in p], [1, 2, 3])
        self.assertEqual(p[1]['features'], ['trend', 'departments'])
        self.assertEqual(p[2]['design'], 'one-screen')
        self.assertEqual([x['display'] for x in p], ['pane-open', 'pane-refresh', 'pane-refresh'])
        self.assertTrue(self.r['cleaned']['cleaned'])
        self.assertFalse(os.path.exists(self.r['cleaned']['path']))

    def test_decisions_accumulated_with_korean_name(self):
        d = self.r['decisions']
        self.assertEqual(d['features'], ['trend', 'departments'])
        self.assertEqual(d['design_choice'], 'one-screen')
        self.assertEqual(d['data_scope_requested'], 'all_departments')
        self.assertEqual(d['project_display_name'], '영업 실적 대시보드')

    def test_plan_confirmation_does_not_create(self):
        self.assertNotIn('create_project', self.r['tool_calls'])
        self.assertEqual(self.r['tool_calls'], ['search_similar_apps', 'search_data_sources', 'get_rules'])
        g = self.r['gate']
        self.assertTrue(g['plan_confirmed'])
        self.assertFalse(g['can_ask_approval'])
        self.assertFalse(g['allowed'])
        self.assertFalse(self.r['would_request_create_project'])
        self.assertNotIn('create_approval', self.r['asked'])
        saved = next(t for t in self.r['transcript'] if t['kind'] == 'message')
        self.assertNotIn('만들까요', saved['text'])
        self.assertIn(FLOW['messages']['dataAccessNeeded'], saved['text'])
        self.assertIn(FLOW['messages']['creationCheckNeeded'], saved['text'])
        self.assertNotRegex(saved['text'], r'만들 수(는)? 없|불가')   # pending data approval is not declared a dead end

    def test_requested_scope_is_not_approval(self):
        self.assertEqual(self.r['facts']['data_access'], 'PENDING')
        self.assertIn('data_connection_unconfirmed', self.r['gate']['platform_blockers'])
        self.assertEqual(self.r['gate']['data_connection'], 'unconfirmed')
        self.assertIn('실제 승인 `PENDING`', self.r['plan_markdown'])
        confirm = questions(self.r)[-1]['text']
        self.assertIn('- ' + FLOW['messages']['dataAccessNeeded'], confirm)
        self.assertLessEqual(confirm.count('\n- '), 2)
        for tech in ('template', 'visibility', 'policy', '승인 대기', '확인 미완료'):
            self.assertNotIn(tech, confirm)

    def test_project_type_decided_internally(self):
        self.assertEqual(self.r['project_type'], 'fullstack')
        self.assertIn('`fullstack`', self.r['plan_markdown'])
        self.assertNotIn('앱 구성', questions(self.r)[-1]['text'])

    def test_every_user_message_follows_response_style(self):
        msgs = user_messages(self.r)
        self.assertEqual(msgs[-1]['step'], 'plan_saved')
        for m in msgs:
            with self.subTest(step=m['step']):
                text = visible(m['text'])
                lines = text.split('\n')
                self.assertRegex(lines[0], HEADER)
                self.assertEqual(lines[1], '')
                self.assertTrue(lines[2].startswith('### '), lines[2])
                self.assertLessEqual(len(re.findall(r'[.?!](?:\s|$)', lines[3])), 2, lines[3])
                self.assertIsNone(FORBIDDEN.search(text), FORBIDDEN.search(text))
                if m['kind'] != 'question': continue
                self.assertTrue(lines[2].endswith('?'), lines[2])
                aq = m['askUserQuestion']['questions']
                self.assertEqual(len(aq), 1)
                self.assertTrue(2 <= len(aq[0]['options']) <= 4)
                self.assertLessEqual(len(aq[0]['header']), 12)
                self.assertTrue(aq[0]['question'].startswith(lines[2][4:]))
                for o in aq[0]['options']:
                    self.assertNotIn('preview', o)
                    self.assertIsNone(FORBIDDEN.search(o['label'] + o['description']))
        self.assertIn('테스트 환경', questions(self.r)[0]['text'])
        self.assertIn('찾은 앱: 업무 대시보드', questions(self.r)[0]['text'])

    def test_preview_lines_in_questions(self):
        q = {t['step']: t['text'] for t in questions(self.r)}
        self.assertIn(FLOW['messages']['previewOpened']['features'], q['features'])
        self.assertIn(FLOW['messages']['previewOpened']['design'], q['design'])
        self.assertIn(FLOW['messages']['previewOpened']['final'], q['data_sources'])
        self.assertNotIn(FALLBACK, q['design'])


class PreviewDisplayTest(unittest.TestCase):
    @unittest.skipUnless(WINDOWS, 'preview script is Windows-only')
    def test_fallback_gives_click_hint_and_link_only(self):
        for host in ('none', 'fail'):
            with self.subTest(host=host):
                r = run(host_preview=host)
                self.assertEqual({x['display'] for x in r['previews']}, {'link'})
                self.assertEqual(len({x['path'] for x in r['previews']}), 1)
                design = next(q['text'] for q in questions(r) if q['step'] == 'design')
                self.assertIn(FALLBACK, design.split('\n'))
                links = LINK.findall(design)
                self.assertEqual(len(links), 1)
                self.assertRegex(links[0], r'^file:///.+/gscode-preview-[0-9a-f]{12}/preview\.html$')
                self.assertNotIn('열어 두었어요', design)
                self.assertNotIn('open_planning_ui', r['tool_calls'])
                after = next(q['text'] for q in questions(r) if q['step'] == 'data_sources')
                self.assertNotIn(FALLBACK, after)   # the final refresh needs no new click hint

    def test_images_not_visible_falls_back_to_text_not_other_ui(self):
        r = run({'design': [{'other': '안 보여요'}, {'labels': ['A. 한 화면형']}]})
        again = [q['text'] for q in questions(r) if q['step'] == 'design'][1]
        self.assertIn('- A. 한 화면형:', again)
        self.assertEqual(sum(1 for t in r['transcript'] if t['kind'] == 'preview' and t['stage'] == 'design'), 1)
        self.assertNotIn('open_planning_ui', r['tool_calls'])

    @unittest.skipUnless(WINDOWS, 'preview script is Windows-only')
    def test_design_change_request_updates_same_file_and_reasks(self):
        r = run({'design': [{'other': '표를 맨 위로 올려 주세요'}, {'labels': ['A. 한 화면형']}]})
        self.assertEqual(r['decisions']['preview_change_request'], '표를 맨 위로 올려 주세요')
        self.assertEqual(r['asked'].count('design'), 2)
        self.assertEqual(r['asked'].count('features'), 1)
        self.assertEqual([x['stage'] for x in r['previews']], ['features', 'design', 'design', 'final'])
        self.assertEqual(len({x['path'] for x in r['previews']}), 1)
        self.assertEqual(sum(x['created'] for x in r['previews']), 1)

    @unittest.skipUnless(WINDOWS, 'preview script is Windows-only')
    def test_skipping_feature_examples_creates_preview_at_design(self):
        r = run(skip_feature_examples=True)
        self.assertEqual([x['stage'] for x in r['previews']], ['design', 'final'])
        self.assertTrue(r['previews'][0]['created'])


class PlanFileTest(unittest.TestCase):
    def run_in(self, files, answers=None):
        d = tempfile.mkdtemp()
        for name, text in files.items(): (pathlib.Path(d) / name).write_text(text, 'utf-8')
        return d, run(answers, workdir=d)

    def test_existing_plan_is_preserved(self):
        d, r = self.run_in({'PLAN.md': '# 예전 기획\n'})
        self.assertEqual((pathlib.Path(d) / 'PLAN.md').read_text('utf-8'), '# 예전 기획\n')
        self.assertEqual(pathlib.Path(r['plan_file']).name, 'PLAN.draft.md')
        self.assertIn('영업 실적 대시보드', (pathlib.Path(d) / 'PLAN.draft.md').read_text('utf-8'))
        saved = next(t for t in r['transcript'] if t['kind'] == 'message')['text']
        self.assertIn('기존 기획서는 그대로 두고 새 기획서를 따로 저장했어요.', saved)

    def test_existing_draft_is_preserved_too(self):
        d, r = self.run_in({'PLAN.md': 'a', 'PLAN.draft.md': 'b'})
        self.assertEqual(pathlib.Path(r['plan_file']).name, 'PLAN.draft-2.md')
        self.assertEqual(((pathlib.Path(d) / 'PLAN.md').read_text('utf-8'), (pathlib.Path(d) / 'PLAN.draft.md').read_text('utf-8')), ('a', 'b'))

    def test_empty_folder_gets_plan_md(self):
        d, r = self.run_in({})
        self.assertEqual(pathlib.Path(r['plan_file']).name, 'PLAN.md')
        saved = next(t for t in r['transcript'] if t['kind'] == 'message')['text']
        self.assertIn('기획서를 정리해 두었어요.', saved)

    def test_revision_loop_writes_one_new_file(self):
        d, r = self.run_in({'PLAN.md': 'keep'}, {'plan_confirm': [{'labels': ['고칠 부분이 있어요']}, {'labels': ['이대로 확정']}],
                                                 'revise_target': {'labels': ['앱 이름']}, 'project_name': [{'labels': ['영업 실적 대시보드']}, {'other': '영업 현황'}]})
        self.assertEqual(sorted(p.name for p in pathlib.Path(d).iterdir()), ['PLAN.draft.md', 'PLAN.md'])
        self.assertIn('# 영업 현황', (pathlib.Path(d) / 'PLAN.draft.md').read_text('utf-8'))


class BranchTest(unittest.TestCase):
    def test_revise_reasks_only_target(self):
        r = run({'plan_confirm': [{'labels': ['고칠 부분이 있어요']}, {'labels': ['이대로 확정']}],
                 'revise_target': {'labels': ['디자인']}, 'design': [{'labels': ['B. 탭 분리형']}, {'labels': ['C. 분석형']}]})
        self.assertEqual(r['asked'].count('features'), 1)
        self.assertEqual(r['asked'].count('data_scope'), 1)
        self.assertEqual(r['asked'].count('design'), 2)
        self.assertEqual(r['decisions']['design_choice'], 'analysis')
        self.assertEqual(sum(1 for t in r['transcript'] if t['kind'] == 'preview' and t['stage'] == 'design'), 2)
        self.assertNotIn('create_project', r['tool_calls'])

    def test_no_preference_is_not_a_decision(self):
        r = run({'data_operation': ['[No preference]', {'labels': ['보기만 해요']}]})
        self.assertEqual(r['asked'].count('data_operation'), 2)
        self.assertEqual(r['decisions']['data_operation'], 'read_only')

    def test_no_data_skips_operation_and_scope(self):
        r = run({'data_sources': {'labels': ['자료 없이 화면만']}})
        self.assertNotIn('data_operation', r['asked'])
        self.assertNotIn('data_scope', r['asked'])
        self.assertNotIn('search_data_sources', r['tool_calls'])
        self.assertEqual(r['project_type'], 'frontend')

    def test_file_asks_usage(self):
        r = run({'data_sources': {'labels': ['가지고 있는 Excel·CSV']}, 'file_usage': {'labels': ['앱에서 사용자가 올리기']},
                 'file_uploader': {'labels': ['부서 담당자']}})
        self.assertIn('file_usage', r['asked'])
        self.assertEqual(r['project_type'], 'fullstack')

    def test_reuse_existing_app_stops_without_creation(self):
        r = run({'similar_app': {'labels': ['기존 앱 그대로 사용']}})
        self.assertEqual(r['asked'], ['similar_app'])
        self.assertEqual(r['tool_calls'], ['search_similar_apps'])

    def test_no_similar_apps_is_a_quote_line_not_a_question(self):
        r = run(mcp_scenario='no-apps')
        self.assertNotIn('similar_app', r['asked'])
        first = questions(r)[0]
        self.assertEqual(first['step'], 'features')
        self.assertIn('> ' + FLOW['messages']['similarNone'], first['text'].split('\n'))
        self.assertIn('테스트 환경', first['text'])

    def test_similar_lookup_failure_is_not_zero_results(self):
        r = run({'similar_retry': [{'labels': ['다시 확인하기']}, {'labels': ['새 앱 기획 계속하기']}]}, mcp_scenario='apps-unavailable')
        self.assertEqual(r['asked'][:2], ['similar_retry', 'similar_retry'])
        self.assertEqual(r['tool_calls'].count('search_similar_apps'), 2)
        self.assertIn('유사 앱 조회: 확인 미완료', r['plan_markdown'])
        self.assertNotIn('비슷한 앱', questions(r)[-1]['text'])   # kept in the PLAN draft, not listed to the user

    def test_undecided_scope_blocks_creation(self):
        r = run({'data_scope': {'other': '아직 모르겠어요'}}, platform=PLATFORM_READY)
        self.assertEqual(r['decisions']['data_scope_requested'], 'undecided')
        self.assertIn('data_scope_requested', r['gate']['missing'])
        self.assertNotIn('create_approval', r['asked'])
        self.assertIn('- 자료 이용 대상을 아직 정하지 않았어요.', questions(r)[-1]['text'])
        self.assertIn('| 이용 대상 | 아직 정하지 않음 |', questions(r)[-1]['text'])


class CreationGateTest(unittest.TestCase):
    NO_DATA = {'data_sources': {'labels': ['자료 없이 화면만']}}

    def test_platform_ready_but_data_pending_never_asks(self):
        r = run(platform=PLATFORM_READY)
        self.assertFalse(r['gate']['can_ask_approval'])
        self.assertNotIn('visibility', r['asked'])

    def test_creation_question_is_separate_from_plan_confirmation(self):
        r = run({**self.NO_DATA, 'visibility': {'labels': ['사내 전체']}, 'create_approval': {'labels': ['아직 만들지 않기']}}, platform=PLATFORM_READY)
        self.assertEqual(r['asked'][-3:], ['plan_confirm', 'visibility', 'create_approval'])
        confirm = next(q for q in questions(r) if q['step'] == 'plan_confirm')
        self.assertNotIn('만들까요', confirm['text'])
        self.assertFalse(r['gate']['allowed'])
        self.assertNotIn('create_project', r['tool_calls'])

    def test_explicit_approval_is_required(self):
        r = run({**self.NO_DATA, 'visibility': {'labels': ['사내 전체']}, 'create_approval': {'labels': ['지금 만들기']}}, platform=PLATFORM_READY)
        self.assertTrue(r['gate']['allowed'])
        self.assertTrue(r['would_request_create_project'])
        self.assertNotIn('create_project', r['tool_calls'])   # the planning driver itself never calls it


SAMPLE_OK = {**PLATFORM_READY, 'sample_data_policy': 'allowed'}


class DataScenarioTest(unittest.TestCase):
    """Scenarios A-F: each checks re-asking, missing questions, technical words, granted permissions and creation calls."""

    def check_common(self, r, must_ask=(), must_not_ask=()):
        asked = r['asked']
        for step in must_ask: self.assertIn(step, asked)
        for step in must_not_ask: self.assertNotIn(step, asked)
        asked_fields = {s['field'] for s in FLOW['steps'] if s['id'] in asked}
        self.assertEqual(asked_fields & set(r['known']), set())   # known from the request: never asked (implied ones: per test)
        repeats = {s for s in asked if asked.count(s) > 1}
        self.assertEqual(repeats, set(), f'asked twice: {repeats}')
        for m in user_messages(r):
            with self.subTest(step=m['step']):
                text = visible(m['text'])
                self.assertRegex(text.split('\n')[0], HEADER)
                self.assertIsNone(FORBIDDEN.search(text), FORBIDDEN.search(text))
                self.assertNotRegex(text, r'자료가 없어요|자료는 없|만들 수(는)? 없')
        self.assertNotIn('create_project', r['tool_calls'])
        self.assertIn(r['facts']['data_access'], (None, 'PENDING', 'APPROVED', 'NOT_FOUND', 'FORBIDDEN', 'UNAVAILABLE'))
        if r['facts']['data_access'] != 'APPROVED':   # nothing the user picked turns into an approval
            self.assertNotEqual(r['gate']['data_connection'], 'approved')

    def data_text(self, r):
        return '\n'.join(q['text'] for q in questions(r) if q['stage'] == 'data')

    def test_a_internal_sales_read_only(self):
        r = run(mcp_scenario='no-apps')
        self.check_common(r, must_ask=['data_sources', 'sales_basis', 'metrics', 'period', 'refresh', 'data_operation', 'data_scope'],
                          must_not_ask=['data_subject', 'breakdown', 'file_usage', 'public_subject', 'edit_target', 'edit_who', 'target_source'])
        self.assertEqual(r['tool_calls'].count('search_data_sources'), 1)
        self.assertEqual(r['facts']['data_lookup'], 'found')
        self.assertIn("'예시 데이터' 자료를 후보로 찾았어요", self.data_text(r))
        self.assertIn('| `data_subject` | `sales` | 요청에서 확인 |', r['plan_markdown'])
        self.assertIn('| `breakdown` | `department` | 요청에서 확인 |', r['plan_markdown'])
        confirm = questions(r)[-1]['text']
        self.assertIn('| 자료 기준 | 매출 실적 · 매출 확정 기준 · 매출액 · 본부·부서 · 최근 1년 · 하루 한 번 |', confirm)
        self.assertEqual(r['project_type'], 'fullstack')

    def test_b_internal_with_public_data(self):
        r = run({'data_sources': {'labels': ['회사 내부 자료', '외부 공개 자료']}, 'public_subject': {'labels': ['경제 지표']},
                 'public_source': {'other': '한국은행 경제통계시스템'}, 'public_link': {'labels': ['같은 그래프에 겹쳐 보기']}})
        self.check_common(r, must_ask=['public_subject', 'public_source', 'public_link', 'sales_basis', 'period', 'refresh'])
        self.assertEqual(r['decisions']['public_source'], 'specified')
        self.assertEqual(r['decisions']['public_source_note'], '한국은행 경제통계시스템')
        self.assertIn('| 외부 자료 | 경제 지표 · 한국은행 경제통계시스템 · 같은 그래프에 겹쳐 보기 |', questions(r)[-1]['text'])
        self.assertEqual(r['tool_calls'].count('search_data_sources'), 1)

    def test_b_public_only_skips_company_questions(self):
        r = run({'data_sources': {'labels': ['외부 공개 자료']}, 'public_subject': {'labels': ['경제 지표']},
                 'public_source': {'labels': ['알맞은 곳을 추천해 주세요']}})
        self.check_common(r, must_ask=['public_subject', 'public_source', 'period', 'refresh'],
                          must_not_ask=['sales_basis', 'metrics', 'public_link', 'source_roles'])
        self.assertNotIn('search_data_sources', r['tool_calls'])
        self.assertEqual(r['project_type'], 'frontend')
        self.assertEqual(r['gate']['data_connection'], 'not_needed')

    def test_c_excel_for_development_reference(self):
        r = run({'data_sources': {'labels': ['가지고 있는 Excel·CSV']}, 'file_usage': {'labels': ['개발할 때 참고용']}})
        self.check_common(r, must_ask=['file_usage', 'sales_basis', 'metrics', 'data_operation', 'data_scope'],
                          must_not_ask=['file_uploader', 'period', 'refresh', 'source_roles'])
        self.assertNotIn('search_data_sources', r['tool_calls'])
        self.assertEqual(r['project_type'], 'frontend')

    def test_c_excel_uploaded_in_the_app(self):
        r = run({'data_sources': {'labels': ['가지고 있는 Excel·CSV']}, 'file_usage': {'labels': ['앱에서 사용자가 올리기']},
                 'file_uploader': {'labels': ['부서 담당자']}})
        self.check_common(r, must_ask=['file_usage', 'file_uploader', 'period'], must_not_ask=['refresh', 'source_roles'])
        self.assertEqual(r['project_type'], 'fullstack')
        self.assertIn('| 파일 | 앱에서 사용자가 올리기 · 올리는 사람: 부서 담당자 |', questions(r)[-1]['text'])

    def test_c_company_data_with_periodic_file(self):
        r = run({'data_sources': {'labels': ['회사 내부 자료', '가지고 있는 Excel·CSV']}, 'file_usage': {'labels': ['주기적으로 새 파일 반영']},
                 'file_uploader': {'labels': ['나만']}, 'source_roles': {'labels': ['둘을 나란히 비교']}, 'refresh': {'labels': ['월 마감 후 한 번']}})
        self.check_common(r, must_ask=['file_usage', 'file_uploader', 'source_roles', 'refresh'])
        self.assertEqual(r['decisions']['source_roles'], 'compare')

    def test_c_targets_in_excel_add_the_file_without_asking_its_role(self):
        r = run({'metrics': {'labels': ['매출액', '목표 대비 달성률']}, 'target_source': {'labels': ['엑셀로 가지고 있어요']},
                 'file_usage': {'labels': ['주기적으로 새 파일 반영']}, 'file_uploader': {'labels': ['나만']}})
        self.check_common(r, must_ask=['target_source', 'file_usage', 'file_uploader'], must_not_ask=['source_roles'])
        self.assertEqual(r['decisions']['data_sources_requested'], ['internal', 'file'])
        self.assertEqual(r['decisions']['source_roles'], 'fill_gap')
        self.assertIn('| `source_roles` | `fill_gap` | 답에서 추론 |', r['plan_markdown'])

    def test_d_editing_asks_what_and_who(self):
        r = run({'data_operation': {'labels': ['입력·수정도 필요해요']}, 'edit_target': {'labels': ['실적 보정', '메모·코멘트']},
                 'edit_who': {'labels': ['지정된 관리자']}}, data_scenario='approved')
        self.check_common(r, must_ask=['edit_target', 'edit_who'])
        self.assertEqual(r['project_type'], 'fullstack')
        confirm = questions(r)[-1]['text']
        self.assertIn('| 입력·수정 | 실적 보정, 메모·코멘트 · 고치는 사람: 지정된 관리자 |', confirm)
        self.assertIn('- ' + FLOW['messages']['dataWriteNeeded'], confirm)   # read approved, write not
        self.assertEqual(r['gate']['data_connection'], 'unconfirmed')

    def test_d_targets_typed_in_the_app_imply_editing(self):
        r = run({'metrics': {'labels': ['목표 대비 달성률']}, 'target_source': {'labels': ['앱에서 직접 입력']},
                 'edit_who': {'labels': ['각 부서 담당자']}}, data_scenario='approved-write')
        self.check_common(r, must_ask=['target_source', 'edit_who'], must_not_ask=['data_operation', 'edit_target'])
        self.assertEqual(r['decisions']['data_operation'], 'write_requested')
        self.assertEqual(r['decisions']['edit_target'], ['targets'])
        self.assertEqual(r['gate']['data_connection'], 'approved')
        self.assertNotIn('**확인이 필요한 것**', questions(r)[-1]['text'])

    def test_d_designated_people_typed_directly(self):
        r = run({'data_scope': {'other': '영업본부 팀장들'}})
        self.check_common(r, must_not_ask=['scope_designated'])
        self.assertEqual(r['decisions']['data_scope_requested'], 'designated_users')
        self.assertIn('| 이용 대상 | 지정된 사람만 (영업본부 팀장들) (승인 요청 예정) |', questions(r)[-1]['text'])

    def test_e_lookup_states_stay_distinct(self):
        expect = {'unavailable': ('UNAVAILABLE', 'unavailable', '조회 실패 — 확인 미완료'),
                  'forbidden': ('FORBIDDEN', 'forbidden', '목록 조회 권한 없음'),
                  'none': ('NOT_FOUND', 'none', '회사에 자료가 없다는 뜻은 아님')}
        for scenario, (access, notice, plan_text) in expect.items():
            with self.subTest(scenario=scenario):
                r = run(data_scenario=scenario)
                self.check_common(r)
                self.assertEqual(r['facts']['data_lookup'], scenario)
                self.assertEqual(r['facts']['data_access'], access)
                self.assertIn('> ' + FLOW['messages']['dataLookup'][notice], self.data_text(r))
                self.assertIn(plan_text, r['plan_markdown'])
                self.assertIn('- ' + FLOW['messages']['dataAccessNeeded'], questions(r)[-1]['text'])

    def test_e_policy_lookup_failure_leaves_creation_unsettled(self):
        r = run(mcp_scenario='rules-unavailable', platform=SAMPLE_OK)
        self.check_common(r)
        self.assertIn('policy_unconfirmed', r['gate']['platform_blockers'])
        self.assertFalse(r['gate']['can_ask_approval'])
        self.assertIn(FLOW['messages']['creationCheckNeeded'], user_messages(r)[-1]['text'])
        self.assertIn('정책: **미확정**', r['plan_markdown'])

    def test_f_separate_approval_with_sample_data(self):
        r = run({'visibility': {'labels': ['사내 전체']}, 'create_approval': {'labels': ['지금 만들기']}}, platform=SAMPLE_OK)
        self.check_common(r)
        self.assertEqual(r['asked'][-3:], ['plan_confirm', 'visibility', 'create_approval'])
        kinds = [(t['kind'], t['step']) for t in r['transcript'] if t['kind'] in ('question', 'message')]
        self.assertLess(kinds.index(('message', 'plan_saved')), kinds.index(('question', 'visibility')))
        saved = next(t['text'] for t in r['transcript'] if t.get('step') == 'plan_saved')
        self.assertNotIn('만들까요', saved)
        for row in ('서비스 이름', '기능', '화면 디자인', '사용할 자료', '이용 대상'): self.assertIn(f'| {row} |', saved)
        approval = next(q['text'] for q in questions(r) if q['step'] == 'create_approval')
        self.assertIn("'영업 실적 대시보드'를 서버 처리가 함께 있는 앱으로, 공개 범위는 '사내 전체'로 만들어요.", approval)
        self.assertIn(FLOW['messages']['sampleDataDeferred'], approval)
        self.assertEqual(r['facts']['data_access'], 'PENDING')   # still not approved: only the plan to connect later changed
        self.assertEqual(r['gate']['data_connection'], 'deferred_sample')
        self.assertTrue(r['gate']['allowed'])
        self.assertIn('샘플 데이터로 개발하고 실제 연결은 승인 후 별도 진행', r['plan_markdown'])

    def test_f_declining_keeps_the_plan_only(self):
        r = run({'visibility': {'labels': ['사내 전체']}, 'create_approval': {'labels': ['아직 만들지 않기']}}, platform=SAMPLE_OK)
        self.check_common(r)
        self.assertFalse(r['gate']['allowed'])
        self.assertFalse(r['would_request_create_project'])

    def test_f_approved_data_needs_no_sample_policy(self):
        r = run({'visibility': {'labels': ['사내 전체']}, 'create_approval': {'labels': ['지금 만들기']}}, platform=PLATFORM_READY, data_scenario='approved')
        self.check_common(r)
        self.assertEqual(r['gate']['data_connection'], 'approved')
        self.assertTrue(r['gate']['allowed'])
        approval = next(q['text'] for q in questions(r) if q['step'] == 'create_approval')
        self.assertNotIn(FLOW['messages']['sampleDataDeferred'], approval)

    def test_scope_narrower_than_comparison_is_pointed_out(self):
        r = run({'data_scope': {'labels': ['소속 부서']}})
        name_q = next(q['text'] for q in questions(r) if q['step'] == 'project_name')
        self.assertIn('> ' + FLOW['messages']['scopeLimitsComparison'], name_q)

    def test_revising_data_reasks_only_data_and_keeps_request_facts(self):
        r = run({'plan_confirm': [{'labels': ['고칠 부분이 있어요']}, {'labels': ['이대로 확정']}],
                 'revise_target': {'labels': ['자료와 이용 범위']},
                 'data_sources': [{'labels': ['회사 내부 자료']}, {'labels': ['회사 내부 자료']}],
                 'data_operation': [{'labels': ['보기만 해요']}, {'labels': ['보기만 해요']}],
                 'data_scope': [{'labels': ['전체 부서']}, {'labels': ['소속 부서']}],
                 'sales_basis': [{'labels': ['매출 확정 기준']}, {'labels': ['입금 완료 기준']}],
                 'metrics': [{'labels': ['매출액']}, {'labels': ['매출액']}],
                 'period': [{'labels': ['최근 1년']}, {'labels': ['올해']}],
                 'refresh': [{'labels': ['하루 한 번']}, {'labels': ['하루 한 번']}]})
        self.assertEqual(r['asked'].count('features'), 1)
        self.assertEqual(r['asked'].count('sales_basis'), 2)
        self.assertNotIn('data_subject', r['asked'])          # still known from the request
        self.assertEqual(r['decisions']['sales_basis'], 'paid')
        self.assertEqual(r['tool_calls'].count('search_data_sources'), 2)


class FlowCatalogTest(unittest.TestCase):
    def test_every_question_is_one_easy_decision(self):
        ids = set()
        for step in FLOW['steps']:
            self.assertNotIn(step['id'], ids); ids.add(step['id'])
            if step['type'] != 'question': continue
            with self.subTest(step=step['id']):
                self.assertTrue(2 <= len(step['options']) <= 4)
                self.assertLessEqual(len(step['header']), 12)
                self.assertTrue(step['title'].endswith('?'))
                self.assertLessEqual(len(re.findall(r'[.?!](?:\s|$)', step['explain'])), 2)
                values = [o['value'] for o in step['options']]
                self.assertEqual(len(values), len(set(values)))
                text = step['title'] + step['explain'] + ''.join(o['label'] + o['description'] for o in step['options'] if '{' not in o['label'])
                self.assertIsNone(FORBIDDEN.search(text))

    def test_preview_steps_and_messages(self):
        steps = {s['id']: s for s in FLOW['steps']}
        self.assertEqual({s['type'] for s in FLOW['steps']}, {'question', 'preview'})
        self.assertEqual(steps['feature_examples']['previewStage'], 'features')
        self.assertEqual(steps['layouts']['previewStage'], 'design')
        self.assertEqual(steps['design']['afterAnswer'], {'previewStage': 'final'})
        self.assertEqual(FLOW['messages']['previewFallback'], FALLBACK)
        for text in json.dumps(FLOW['messages'], ensure_ascii=False), :
            self.assertIsNone(re.search(r'\.png|이미지|그림', text))

    def test_data_questions_use_plain_wording(self):
        titles = {s['id']: s['title'] for s in FLOW['steps'] if s['type'] == 'question'}
        self.assertEqual(titles['data_sources'], '어떤 자료를 사용할까요?')
        self.assertEqual(titles['data_operation'], '보기만 하나요, 수정도 필요한가요?')
        self.assertEqual(titles['data_scope'], '누가 어느 범위까지 볼 수 있어야 하나요?')
        scope = next(s for s in FLOW['steps'] if s['id'] == 'data_scope')
        self.assertEqual([o['label'] for o in scope['options']], ['본인 자료만', '소속 부서', '전체 부서', '지정된 사람만'])

    def test_no_technical_choice_is_asked(self):
        fields = {s.get('field') for s in FLOW['steps']}
        for tech in ('project_type', 'template_id', 'policy_set_version', 'repo_slug'):
            self.assertNotIn(tech, fields)

    def test_resets_cover_known_fields(self):
        fields = {s.get('field') for s in FLOW['steps']} | {'preview_change_request'}
        notes = {f + '_note' for f in fields if f}
        for target, reset in FLOW['resets'].items():
            self.assertIn(target, fields)
            self.assertTrue(set(reset) <= fields | notes, set(reset) - fields - notes)
        data = {s['field'] for s in FLOW['steps'] if s.get('stage') == 'data'}
        self.assertTrue(data <= set(FLOW['resets']['data_sources_requested']), data - set(FLOW['resets']['data_sources_requested']))


class SkillDocumentTest(unittest.TestCase):
    SKILL = (SKILL_DIR / 'SKILL.md').read_text('utf-8')
    STYLE = (SKILL_DIR / 'references/response-style.md').read_text('utf-8')

    def test_skill_links_references_and_tools(self):
        for term in ('references/response-style.md', 'references/question-flow.json', 'scripts/preview.ps1', 'assets/preview-template.html',
                     'AskUserQuestion', '-Cleanup', '-Preview', '`preview` 필드에 의존하지 않는다', '기획 확정과 생성 승인은 반드시 별개다',
                     FALLBACK, '정적 스냅샷', 'PLAN.draft.md', '임시 폴더 복사본은 백업으로 치지 않는다', 'GitLab 저장소를 직접 생성하지 않는다'):
            with self.subTest(term=term): self.assertIn(term, self.SKILL)
        for gone in ('render-mockup', 'SendUserFile', 'PNG'):
            self.assertNotIn(gone, self.SKILL)

    def test_alternate_paths_kept(self):
        for term in ('open_planning_ui', 'get_planning_result', '선택 완료', 'MCP Apps', '자동 재개는 없다'):
            with self.subTest(term=term): self.assertIn(term, self.SKILL)

    def test_style_guide_sections(self):
        for term in ('**GSCode · 서비스 기획** · {단계 이름} ({n}/5)', '### 5.1', '### 5.2', '### 5.3', '### 5.4', '### 5.5',
                     '### 5.6', '### 5.7', '### 5.8', 'AskUserQuestion', '`preview` 필드는 쓰지 않는다', '파일 경로', 'session_id',
                     FALLBACK, '[화면 미리보기]', '회사 자료를 연결하기 전에 사용 권한을 확인해야 해요', '### 5.9', '완료 안내'):
            with self.subTest(term=term): self.assertIn(term, self.STYLE)

    def test_style_examples_use_header_format(self):
        blocks = re.findall(r'```markdown\n(.*?)```', self.STYLE, re.S)
        self.assertGreaterEqual(len(blocks), 10)
        for b in blocks:
            self.assertRegex(b.split('\n')[0], HEADER)
            self.assertIsNone(re.search(r'\bfrontend\b|\bfullstack\b|PENDING|승인 대기|개발 규칙 확인', b))


class PreviewScriptTest(unittest.TestCase):
    TEMPLATE = (SKILL_DIR / 'assets/preview-template.html').read_text('utf-8')

    def test_script_is_ascii_and_spec_is_complete(self):
        PREVIEW.read_bytes().decode('ascii')   # parses identically under any Windows code page
        spec = json.loads((SKILL_DIR / 'assets/preview-default.json').read_text('utf-8'))
        for key in ('title', 'unit', 'accent', 'sampleNote', 'text', 'layouts', 'featureNames', 'tabNames', 'kpis', 'trend', 'departments', 'table'):
            self.assertIn(key, spec)
        self.assertIn('샘플', spec['sampleNote'])
        self.assertEqual(set(spec['layouts']), {'one-screen', 'tabs', 'analysis'})

    def test_template_is_one_static_page_that_asks_nothing(self):
        for slot in ('{{TITLE}}', '{{BODY}}', '{{STATE}}', '{{ACCENT_STYLE}}'):
            self.assertEqual(self.TEMPLATE.count(slot), 1, slot)
        scripts = re.findall(r'<script[^>]*>', self.TEMPLATE)
        self.assertEqual(scripts, ['<script type="application/json" id="gscode-preview-state">'])   # data only, nothing runs
        for tag in ('<form', '<button', '<select', '<textarea', 'http://', 'https://'):
            self.assertNotIn(tag, self.TEMPLATE)
        for s in FLOW['steps']:
            if s['type'] == 'question': self.assertNotIn(s['title'], self.TEMPLATE)

    def ps(self, *args):
        r = subprocess.run(['powershell.exe', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', str(PREVIEW), *args],
                           capture_output=True, text=True, encoding='utf-8', timeout=180)
        return r.returncode, json.loads(r.stdout.strip().splitlines()[-1])

    @staticmethod
    def state(path):
        html = pathlib.Path(path).read_text('utf-8')
        return html, json.loads(re.search(r'id="gscode-preview-state">(.*?)</script>', html, re.S).group(1))

    @unittest.skipUnless(WINDOWS, 'preview script is Windows-only')
    def test_create_update_in_place_then_cleanup(self):
        with tempfile.TemporaryDirectory() as parent:
            spec = pathlib.Path(parent) / 'spec.json'
            spec.write_text(json.dumps({'title': '재고 현황 대시보드', 'trend': {'chart': 'bar'}}, ensure_ascii=False), 'utf-8')
            code, a = self.ps('-Stage', 'features', '-Spec', str(spec), '-OutDir', parent)
            self.assertEqual(code, 0, a)
            self.assertTrue(a['created']); self.assertEqual(a['revision'], 1)
            self.assertRegex(pathlib.Path(a['path']).parent.name, r'^gscode-preview-[0-9a-f]{12}$')
            self.assertTrue(a['url'].startswith('file:///') and a['url'].endswith('/preview.html'))
            code, b = self.ps('-Preview', a['path'], '-Stage', 'design', '-Features', 'trend', '-Note', '<b>막대로</b>')
            self.assertEqual(code, 0, b)
            self.assertEqual((b['path'], b['created'], b['revision']), (a['path'], False, 2))
            html, st = self.state(b['path'])
            self.assertEqual(st['features'], ['trend'])        # a one-item list stays a list
            self.assertEqual(st['spec']['title'], '재고 현황 대시보드')   # earlier -Spec is kept
            self.assertIn('&lt;b&gt;막대로&lt;/b&gt;', html)
            self.assertNotIn('<b>막대로', html)
            self.assertEqual(html.count('class="cand"'), 3)
            self.assertIn('class="vb', html)                    # bar variant of the trend graph
            self.assertNotIn('class="hbars"', html)              # departments not selected
            code, c = self.ps('-Preview', a['path'], '-Stage', 'final', '-Design', 'tabs', '-Note', '')
            self.assertEqual((code, c['revision'], c['design']), (0, 3, 'tabs'))
            html, st = self.state(c['path'])
            self.assertEqual(html.count('class="cand"'), 1)
            self.assertNotIn('class="note"', html)
            self.assertEqual(os.listdir(pathlib.Path(a['path']).parent), ['preview.html'])
            code, out = self.ps('-Cleanup', a['path'])
            self.assertEqual((code, out['cleaned']), (0, True))
            self.assertFalse(pathlib.Path(a['path']).parent.exists())

    @unittest.skipUnless(WINDOWS, 'preview script is Windows-only')
    def test_cleanup_and_update_refuse_other_files(self):
        with tempfile.TemporaryDirectory() as parent:
            other = pathlib.Path(parent) / 'my-files'; other.mkdir()
            (other / 'preview.html').write_text('x')
            self.assertEqual(self.ps('-Cleanup', str(other))[0], 2)
            self.assertEqual(self.ps('-Preview', str(other / 'preview.html'), '-Stage', 'design')[0], 2)
            self.assertTrue((other / 'preview.html').exists())
            mixed = pathlib.Path(parent) / 'gscode-preview-test'; mixed.mkdir()
            (mixed / 'notes.txt').write_text('keep')
            self.assertEqual(self.ps('-Cleanup', str(mixed))[0], 2)
            self.assertTrue((mixed / 'notes.txt').exists())

    @unittest.skipUnless(WINDOWS, 'preview script is Windows-only')
    def test_rejects_bad_arguments_without_writing(self):
        with tempfile.TemporaryDirectory() as parent:
            for args in (['-Stage', 'carousel'], ['-Features', 'map'], ['-Stage', 'final'], ['-Stage', 'final', '-Design', 'grid']):
                with self.subTest(args=args):
                    self.assertEqual(self.ps(*args, '-OutDir', parent)[0], 2)
            self.assertEqual(os.listdir(parent), [])


if __name__ == '__main__': unittest.main()
