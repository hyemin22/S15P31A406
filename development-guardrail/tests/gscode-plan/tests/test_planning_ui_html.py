import unittest
from pathlib import Path
class PlanningUiHtmlTest(unittest.TestCase):
    def test_local_ui_has_required_controls(self):
        html=(Path(__file__).resolve().parent.parent/'planning-ui'/'index.html').read_text()
        for name in ['similarDecision','previewConfirmed','policyConfirmed','dataKind','operation','scope','exportPlan','drawDash','Mock','data-feature']:
            with self.subTest(name=name): self.assertIn(name,html)
    def test_no_actual_creation_api(self):
        html=(Path(__file__).resolve().parent.parent/'planning-ui'/'index.html').read_text()
        self.assertNotIn('fetch(',html)
        self.assertNotIn('XMLHttpRequest',html)
        self.assertNotIn('tools/call',html)
if __name__=='__main__':unittest.main()
