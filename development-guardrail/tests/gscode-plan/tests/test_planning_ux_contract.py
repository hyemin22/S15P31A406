import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
SKILL = (ROOT.parents[1] / 'plugins/gscode/skills/gscode-plan/SKILL.md').read_text(encoding='utf-8')
CONTRACT = (ROOT / 'contracts/planning-ui.md').read_text(encoding='utf-8')

class PlanningUxContractTest(unittest.TestCase):
    def test_required_sections(self):
        for term in ('search_similar_apps', 'search_data_sources', 'get_rules', 'get_rule', 'create_project', 'get_project_creation_status', 'PLAN.md'):
            with self.subTest(term=term): self.assertIn(term, SKILL)

    def test_visual_and_decisions(self):
        for term in ('HTML', '썸네일', '전체 대시보드 미리보기', '기존 앱 그대로 사용', '새 앱 만들기', '기타', '추천'):
            with self.subTest(term=term): self.assertIn(term, SKILL)

    def test_guards(self):
        for term in ('승인 이전에는 호출하지 않는다', '접근·수정 권한', 'Mock', '미확정이면', 'READY'):
            with self.subTest(term=term): self.assertIn(term, SKILL)

    def test_ui_contract_exists(self):
        self.assertIn('creation_approved', CONTRACT)
        self.assertIn('preview_reviewed', CONTRACT)
        self.assertIn('similar_app_decision', CONTRACT)
        self.assertIn('Codex Desktop', CONTRACT)

if __name__ == '__main__': unittest.main()
