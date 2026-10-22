import unittest
from test_mock import MockTest

class AdditionalMockTest(unittest.TestCase):
    start = MockTest.start
    stop = MockTest.stop
    tool = MockTest.tool
    rpc = MockTest.rpc
    tearDown = MockTest.tearDown
    def test_setup_connected(self):
        self.start('ready')
        data=self.tool('get_connection_status')
        self.assertTrue(data['connected'])
        self.assertTrue(data['authenticated'])
        self.assertIn('get_rules',data['available_tools'])

    def test_setup_unauthenticated(self):
        self.start('unauthenticated')
        self.assertEqual(self.tool('get_connection_status')['error']['code'],'UNAUTHENTICATED')

    def test_rules_fulltext(self):
        self.start('ready')
        policy=self.tool('get_rules',project_type='frontend')
        rule=self.tool('get_rule',rule_id='G-01',policy_set_id=policy['policy_set_id'],policy_set_version=policy['policy_set_version'])
        self.assertTrue(rule['text'])
        self.assertNotEqual(policy['rules'][0]['summary'],rule['text'])

    def test_deploy_central_block(self):
        self.start('deploy-blocked')
        self.assertEqual(self.tool('request_dev_deploy',project_id='proj-1',source_ref='sha-test')['error']['code'],'BLOCKED')

    def test_deploy_status(self):
        self.start('deploy-failed')
        job=self.tool('request_dev_deploy',project_id='proj-1',source_ref='sha-test')
        s=self.tool('get_dev_deploy_status',deployment_id=job['deployment_id'])
        self.assertEqual(s['status'],'FAILED')
        self.assertIn('G-01',s['failed_rule_ids'])

    def test_deploy_missing_source(self):
        self.start('ready')
        self.assertEqual(self.tool('request_dev_deploy',project_id='proj-1')['error']['code'],'VALIDATION_ERROR')
