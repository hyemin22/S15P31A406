"""Project creation after approval: Mock create_project validation failures, field-only fixes, re-approval and status checks.

Unit tests cover mock/create-validation.mjs (PROVISIONAL error handling). Scenario tests run mock/plan-conversation.mjs with
execute_creation against mock/server.mjs; nothing connects to a real platform or GitLab. The error shapes are Mock candidates,
not the agreed platform format (contracts/create-project-validation.md).
"""
import json, pathlib, re, subprocess, tempfile, unittest

from test_conversational_plan import FLOW, FORBIDDEN, HEADER, PLATFORM_READY, questions, run, user_messages, visible

ROOT = pathlib.Path(__file__).resolve().parents[1]
CREATE_MSG = FLOW['messages']['create']
# Words from the validation layer that must never reach the user, on top of the planning FORBIDDEN list.
TECH = re.compile(r'Spring|Bad Request|\b400\b|VALIDATION|[Vv]alidation|idempotency|visibility|project_type|NotBlank|Pattern|'
                  r'AllowedValues|rejected|CREATING|READY|FAILED|example\.invalid|gitlab', re.I)
SAMPLE_OK = {**PLATFORM_READY, 'sample_data_policy': 'allowed'}
CREATE = {'visibility': {'labels': ['우리 부서만']}, 'create_approval': {'labels': ['지금 만들기']}}


def node(script):
    r = subprocess.run(['node', '--input-type=module', '-e', script], capture_output=True, text=True, encoding='utf-8', cwd=ROOT, timeout=60)
    if r.returncode: raise AssertionError(r.stderr)
    return json.loads(r.stdout)


def create(answers=None, create_scenario=(), validation_shape='details', mcp_scenario='ready', platform=SAMPLE_OK, **extra):
    return run({**CREATE, **(answers or {})}, execute_creation=True, create_scenario=list(create_scenario),
               validation_shape=validation_shape, mcp_scenario=mcp_scenario, platform=platform, **extra)


def creation_steps(r):
    """User-facing steps after the first creation approval."""
    steps = [t['step'] for t in r['transcript'] if t['kind'] in ('question', 'message')]
    return steps[steps.index('create_approval') + 1:]


class ValidationErrorUnitTest(unittest.TestCase):
    def round(self, response, ctx=None):
        return node(f"import {{ planFixRound }} from './mock/create-validation.mjs';"
                    f"console.log(JSON.stringify(planFixRound({json.dumps(response)}, {json.dumps(ctx or {})})));")

    LABELS = {'visibility_labels': {'INTERNAL_MOCK': '사내 전체'}, 'project_type': 'fullstack'}

    def test_candidate_shapes_map_to_contract_fields(self):
        a = self.round({'error': {'code': 'VALIDATION_ERROR', 'details': [{'field': 'visibility', 'constraint': 'AllowedValues', 'allowed_values': ['INTERNAL_MOCK']}]}}, self.LABELS)
        self.assertEqual((a['action'], a['fixes'][0]['question']), ('fix', 'fix_visibility'))
        b = self.round({'error': {'code': 'VALIDATION_ERROR'}, 'errors': [{'field': 'request.projectType', 'code': 'NotNull', 'rejectedValue': None}]}, self.LABELS)
        self.assertEqual((b['fixes'][0]['field'], b['fixes'][0]['raw_field'], b['action']), ('project_type', 'request.projectType', 'stop'))

    def test_unknown_format_or_field_is_never_guessed(self):
        for response in ({'error': {'code': 'VALIDATION_ERROR', 'message': 'Validation failed for object'}},
                         {'error': {'code': 'VALIDATION_ERROR'}, 'violations': [{'propertyPath': 'name'}]},
                         {'error': {'code': 'UNAVAILABLE'}}):
            with self.subTest(response=response):
                self.assertEqual(self.round(response)['action'], 'stop')
        r = self.round({'error': {'code': 'VALIDATION_ERROR', 'details': [{'field': 'domain', 'constraint': 'Pattern'}]}})
        self.assertEqual((r['action'], r['reason']), ('stop', 'unknown_field'))

    def test_field_policy(self):
        cases = [  # (detail, ctx, expected action, question or reason)
            ({'field': 'idempotency_key', 'constraint': 'Pattern', 'format': 'uuid'}, {}, 'technical', None),
            ({'field': 'idempotency_key', 'constraint': 'Pattern'}, {}, 'stop', 'key_rule_unknown'),
            ({'field': 'name', 'constraint': 'Size', 'max': 8}, {}, 'ask', 'fix_name'),
            ({'field': 'name', 'constraint': 'NotBlank'}, {}, 'ask', 'fix_name'),
            ({'field': 'name', 'constraint': 'Pattern', 'pattern': '^[a-z-]+$'}, {}, 'stop', 'name_rule_unconfirmed'),
            ({'field': 'visibility', 'constraint': 'AllowedValues', 'allowed_values': ['SECRET']}, self.LABELS, 'stop', 'visibility_values_unknown'),
            ({'field': 'project_type', 'constraint': 'AllowedValues', 'allowed_values': ['FE_BE']}, {**self.LABELS, 'type_mapping': {'fullstack': 'FE_BE'}}, 'technical', None),
            ({'field': 'project_type', 'constraint': 'AllowedValues', 'allowed_values': ['FE_BE']}, self.LABELS, 'stop', 'type_mapping_unconfirmed'),
            ({'field': 'plan', 'constraint': 'Size', 'max': 10}, {}, 'stop', 'plan_rule_unconfirmed'),
            ({'field': 'template_id', 'constraint': 'ExistingTemplate'}, {}, 'stop', 'platform_owned'),
        ]
        for detail, ctx, action, extra in cases:
            with self.subTest(detail=detail):
                fix = self.round({'error': {'code': 'VALIDATION_ERROR', 'details': [detail]}}, ctx)['fixes'][0]
                self.assertEqual(fix['action'], action)
                if action == 'ask': self.assertEqual(fix['question'], extra)
                if action == 'stop': self.assertEqual(fix['reason'], extra)

    def test_one_stop_blocks_the_whole_round(self):
        r = self.round({'error': {'code': 'VALIDATION_ERROR', 'details': [
            {'field': 'idempotency_key', 'constraint': 'Pattern', 'format': 'uuid'}, {'field': 'template_id', 'constraint': 'ExistingTemplate'}]}})
        self.assertEqual(r['action'], 'stop')


class CreationScenarioTest(unittest.TestCase):
    def check_user_text(self, r):
        for m in user_messages(r):
            with self.subTest(step=m['step']):
                text = visible(m['text'])
                self.assertRegex(text.split('\n')[0], HEADER)
                self.assertIsNone(FORBIDDEN.search(text), FORBIDDEN.search(text))
                self.assertIsNone(TECH.search(text), TECH.search(text))
        planning = [s for s in r['asked'] if not s.startswith(('fix_', 'create_reapproval'))]
        self.assertEqual(len(planning), len(set(planning)), 'a planning question was asked again')

    def test_normal_creation_then_status(self):
        r = create()
        self.check_user_text(r)
        self.assertEqual(r['tool_calls'][-2:], ['create_project', 'get_project_creation_status'])
        self.assertEqual(creation_steps(r), ['create_creating', 'create_ready'])
        c = r['creation']
        self.assertEqual((c['final'], c['status_checks'], len(c['attempts'])), ('READY', 1, 1))
        self.assertTrue(r['within_approval'])
        ready = next(m['text'] for m in user_messages(r) if m['step'] == 'create_ready')
        self.assertIn('| 상태 | 준비 완료 |', ready)

    def test_ready_immediately_needs_no_status_check(self):
        r = create(mcp_scenario='ready-immediate')
        self.assertNotIn('get_project_creation_status', r['tool_calls'])
        self.assertEqual(creation_steps(r), ['create_ready'])

    def test_rejected_visibility_is_reasked_and_reapproved(self):
        r = create({'fix_visibility': {'labels': ['사내 전체']}, 'create_reapproval': {'labels': ['바뀐 내용으로 만들기']}},
                   create_scenario=['visibility-narrowed'])
        self.check_user_text(r)
        self.assertEqual(creation_steps(r), ['fix_visibility', 'create_reapproval', 'create_creating', 'create_ready'])
        fix_q = next(q for q in questions(r) if q['step'] == 'fix_visibility')
        self.assertEqual([o['label'] for o in fix_q['askUserQuestion']['questions'][0]['options']], ['사내 전체', '아직 만들지 않기'])
        reapproval = next(q['text'] for q in questions(r) if q['step'] == 'create_reapproval')
        self.assertIn("- 공개 범위: '우리 부서만' → '사내 전체'", reapproval)
        self.assertNotIn('앱 이름:', reapproval)   # only what changed
        a1, a2 = r['creation']['attempts']
        self.assertEqual(a1['outcome'], 'VALIDATION_ERROR')
        self.assertEqual([(f['field'], f['action']) for f in a1['fixes']], [('visibility', 'ask')])
        self.assertNotEqual(a1['idempotency_key'], a2['idempotency_key'])   # changed input -> new key
        self.assertEqual(r['decisions']['visibility'], 'INTERNAL_MOCK')
        self.assertTrue(r['within_approval'])

    def test_technical_fix_needs_no_question_or_reapproval(self):
        r = create(create_scenario=['key-uuid'])
        self.check_user_text(r)
        self.assertEqual(creation_steps(r), ['create_creating', 'create_ready'])
        a1, a2 = r['creation']['attempts']
        self.assertEqual([(f['field'], f['action']) for f in a1['fixes']], [('idempotency_key', 'technical')])
        self.assertRegex(a2['idempotency_key'], r'^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$')
        self.assertEqual(r['tool_calls'].count('create_project'), 2)

    def test_mixed_round_fixes_both_then_retries_once(self):
        r = create({'fix_visibility': {'labels': ['사내 전체']}, 'create_reapproval': {'labels': ['바뀐 내용으로 만들기']}},
                   create_scenario=['visibility-narrowed', 'key-uuid'])
        self.assertEqual(r['tool_calls'].count('create_project'), 2)
        self.assertEqual(r['creation']['final'], 'READY')

    def test_platform_type_mapping_is_technical_when_confirmed(self):
        r = create(create_scenario=['type-platform-codes'], platform={**SAMPLE_OK, 'platform_type_mapping': {'fullstack': 'FE_BE', 'frontend': 'FE_ONLY'}})
        self.assertEqual([a['project_type'] for a in r['creation']['attempts']], ['fullstack', 'FE_BE'])
        self.assertNotIn('create_reapproval', r['asked'])
        self.assertEqual(r['creation']['final'], 'READY')

    def test_unconfirmed_type_mapping_stops(self):
        r = create(create_scenario=['type-platform-codes'])
        self.check_user_text(r)
        self.assertEqual(r['creation']['stop_reason'], 'type_mapping_unconfirmed')
        self.assertEqual(r['tool_calls'].count('create_project'), 1)

    def test_long_name_fix_updates_only_own_draft(self):
        d = tempfile.mkdtemp()
        (pathlib.Path(d) / 'PLAN.md').write_text('# 예전 기획\n', 'utf-8')
        r = create({'fix_name': {'labels': ['영업 실적판']}, 'create_reapproval': {'labels': ['바뀐 내용으로 만들기']}},
                   create_scenario=['name-too-long'], workdir=d,
                   platform={**SAMPLE_OK, 'fix_name_suggestions': ['영업 실적판', '영업 대시보드']})
        self.check_user_text(r)
        fix_q = next(q['text'] for q in questions(r) if q['step'] == 'fix_name')
        self.assertIn('이름은 8자 이하여야 해요.', fix_q)
        reapproval = next(q['text'] for q in questions(r) if q['step'] == 'create_reapproval')
        self.assertIn("- 앱 이름: '영업 실적 대시보드' → '영업 실적판'", reapproval)
        self.assertEqual((pathlib.Path(d) / 'PLAN.md').read_text('utf-8'), '# 예전 기획\n')
        draft = (pathlib.Path(d) / 'PLAN.draft.md').read_text('utf-8')
        self.assertTrue(draft.startswith('# 영업 실적판 — PLAN 초안'))
        self.assertIn('## 프로젝트 생성 요청 기록', draft)
        self.assertIn('`name`(size) → ask', draft)
        self.assertNotIn('Mock rule', draft)   # error messages are not copied

    def test_declining_reapproval_sends_nothing_more(self):
        r = create({'fix_visibility': {'labels': ['사내 전체']}, 'create_reapproval': {'labels': ['아직 만들지 않기']}},
                   create_scenario=['visibility-narrowed'])
        self.check_user_text(r)
        self.assertEqual(r['tool_calls'].count('create_project'), 1)
        self.assertEqual(r['creation']['final'], 'declined')
        self.assertFalse(r['within_approval'])
        self.assertEqual(creation_steps(r)[-1], 'create_declined')

    def test_stopping_at_the_fix_question(self):
        r = create({'fix_visibility': {'labels': ['아직 만들지 않기']}}, create_scenario=['visibility-narrowed'])
        self.assertEqual(r['tool_calls'].count('create_project'), 1)
        self.assertNotIn('create_reapproval', r['asked'])

    def test_unparsed_error_stops_without_guessing(self):
        r = create(create_scenario=['visibility-narrowed'], validation_shape='message-only')
        self.check_user_text(r)
        self.assertEqual(r['tool_calls'].count('create_project'), 1)
        self.assertNotIn('fix_visibility', r['asked'])
        self.assertEqual(r['creation']['stop_reason'], 'no_field_errors')
        stopped = next(m['text'] for m in user_messages(r) if m['step'] == 'create_stopped')
        self.assertIn(CREATE_MSG['stopReasons']['default'], stopped)
        self.assertIn('기획은 처음부터 다시 하지 않아요.', stopped)

    def test_spring_like_shape_without_hints(self):
        r = create({'fix_name': {'other': '영업 현황'}, 'create_reapproval': {'labels': ['바뀐 내용으로 만들기']}},
                   create_scenario=['name-too-long'], validation_shape='spring-errors', platform={**SAMPLE_OK, 'fix_name_suggestions': ['영업 실적판', '영업 대시보드']})
        self.check_user_text(r)
        self.assertEqual(r['decisions']['project_display_name'], '영업 현황')   # typed directly
        self.assertNotIn('자 이하여야', next(q['text'] for q in questions(r) if q['step'] == 'fix_name'))   # no max given
        self.assertEqual(r['creation']['final'], 'READY')
        r = create(create_scenario=['visibility-narrowed'], validation_shape='spring-errors')   # no allowed values given
        self.assertEqual((r['creation']['stop_reason'], r['tool_calls'].count('create_project')), ('visibility_values_unknown', 1))

    def test_name_format_rule_is_not_worked_around(self):
        r = create(create_scenario=['name-pattern'])
        self.check_user_text(r)
        self.assertEqual(r['creation']['stop_reason'], 'name_rule_unconfirmed')
        self.assertIn(CREATE_MSG['stopReasons']['name_rule_unconfirmed'], user_messages(r)[-1]['text'])
        self.assertEqual(r['decisions']['project_display_name'], '영업 실적 대시보드')

    def test_template_problem_stops(self):
        r = create(create_scenario=['template-invalid'])
        self.assertEqual((r['creation']['stop_reason'], r['tool_calls'].count('create_project')), ('platform_owned', 1))

    def test_attempt_limit_stops_before_asking_again(self):
        names = [{'other': '영업 실적 대시보드 둘'}, {'other': '영업 실적 대시보드 셋'}, {'other': '영업 실적 대시보드 넷'}]
        r = create({'fix_name': names, 'create_reapproval': [{'labels': ['바뀐 내용으로 만들기']}] * 3},
                   create_scenario=['name-too-long'], platform={**SAMPLE_OK, 'fix_name_suggestions': ['영업 실적판', '영업 대시보드']})
        self.assertEqual(r['tool_calls'].count('create_project'), 3)
        self.assertEqual(r['asked'].count('fix_name'), 2)
        self.assertEqual(r['creation']['stop_reason'], 'too_many_attempts')

    def test_status_paths_never_recreate(self):
        for scenario, final, step, checks in (('creating-only', 'CREATING', 'create_stillCreating', 3), ('failed', 'FAILED', 'create_failed', 1),
                                             ('status-unavailable', 'status_unknown', 'create_statusUnknown', 1)):
            with self.subTest(scenario=scenario):
                r = create(mcp_scenario=scenario)
                self.check_user_text(r)
                self.assertEqual(r['tool_calls'].count('create_project'), 1)
                self.assertEqual(r['tool_calls'].count('get_project_creation_status'), checks)
                self.assertEqual(r['creation']['final'], final)
                self.assertEqual(creation_steps(r), ['create_creating', step])

    def test_no_approval_no_call(self):
        r = create({'create_approval': {'labels': ['아직 만들지 않기']}})
        self.assertNotIn('create_project', r['tool_calls'])
        self.assertIsNone(r['creation'])

    def test_unchanged_flow_without_execute_creation(self):
        r = run(CREATE, platform=SAMPLE_OK)
        self.assertTrue(r['would_request_create_project'])
        self.assertNotIn('create_project', r['tool_calls'])


class CreationDocsTest(unittest.TestCase):
    SKILL = (ROOT.parents[1] / 'plugins/gscode/skills/gscode-plan/SKILL.md').read_text('utf-8')
    REF = (ROOT.parents[1] / 'plugins/gscode/skills/gscode-plan/references/create-validation.md').read_text('utf-8')
    OPEN = (ROOT / 'contracts/create-project-validation.md').read_text('utf-8')

    def test_rules_are_written_down(self):
        for term in ('references/create-validation.md', '승인 범위', '문제가 생긴 필드만 보완', 'Spring Validation', 'GitLab 저장소를 직접 생성하지 않는다', 'PLAN.draft.md'):
            with self.subTest(term=term): self.assertIn(term, self.SKILL)
        for term in ('PROVISIONAL', '후보', '멈춤', 'create_reapproval', '새 `idempotency_key`', '최대 3번'):
            with self.subTest(term=term): self.assertIn(term, self.REF)
        self.assertIn('OPEN', self.OPEN)
        self.assertGreaterEqual(len(re.findall(r'^\d+\. ', self.OPEN, re.M)), 15)

    def test_fix_questions_follow_the_question_rules(self):
        for q in FLOW['createFixes']:
            with self.subTest(q=q['id']):
                self.assertTrue(q['title'].endswith('?'))
                self.assertLessEqual(len(q['header']), 12)
                self.assertTrue(2 <= len(q['options']) <= 4)
                text = q['title'] + q['explain'] + ''.join(o['label'] + o['description'] for o in q['options'] if '{' not in o['label'])
                self.assertIsNone(FORBIDDEN.search(text))
                self.assertIsNone(TECH.search(text))
        for m in CREATE_MSG.values():   # user-facing strings only; stopReasons keys are internal ids
            text = ' '.join(m.values())
            self.assertIsNone(TECH.search(text), text)
            self.assertIsNone(FORBIDDEN.search(text), text)


if __name__ == '__main__': unittest.main()
