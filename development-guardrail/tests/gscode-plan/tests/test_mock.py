import subprocess,json,os,pathlib,unittest
SERVER=pathlib.Path(__file__).resolve().parents[1]/'mock/server.mjs'
class MockTest(unittest.TestCase):
 def start(self,scenario):
  self.p=subprocess.Popen(['node',str(SERVER)],stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True,env={**os.environ,'GSCODE_SCENARIO':scenario})
  self.addCleanup(self.stop)
 def stop(self):
  if self.p.poll() is None: self.p.terminate()
  try: self.p.communicate(timeout=2)
  except subprocess.TimeoutExpired: self.p.kill(); self.p.communicate()
 def rpc(self,method,params=None):
  self.p.stdin.write(json.dumps({'jsonrpc':'2.0','id':1,'method':method,'params':params or {}},ensure_ascii=False)+'\n');self.p.stdin.flush()
  return json.loads(self.p.stdout.readline())['result']
 def tool(self,tool_name,**args):
  r=self.rpc('tools/call',{'name':tool_name,'arguments':args});return json.loads(r['content'][0]['text'])
 def payload(self):return dict(name='업무앱',project_type='frontend',visibility='INTERNAL_MOCK',plan='# PLAN\n샘플',template_id='template-mock',idempotency_key='key-1')
 def test_tools_and_rules(self):
  self.start('ready');self.assertEqual(self.rpc('initialize')['serverInfo']['name'],'gscode-mock');self.assertEqual(len(self.rpc('tools/list')['tools']),9)
  rules=self.tool('get_rules',project_type='frontend');rule=self.tool('get_rule',rule_id='G-01',policy_set_id=rules['policy_set_id'],policy_set_version=rules['policy_set_version']);self.assertIn('인증정보',rule['text'])
 def test_create_then_ready(self):
  self.start('ready');v=self.tool('create_project',**self.payload());self.assertEqual(v['status'],'CREATING');s=self.tool('get_project_creation_status',project_id=v['project_id']);self.assertEqual(s['status'],'READY');self.assertIn('repo_url',s)
 def test_create_then_failed(self):
  self.start('failed');v=self.tool('create_project',**self.payload());s=self.tool('get_project_creation_status',project_id=v['project_id']);self.assertEqual(s['status'],'FAILED')
 def test_idempotency(self):
  self.start('ready');x=self.payload();first=self.tool('create_project',**x);self.assertEqual(first,self.tool('create_project',**x));self.assertEqual(self.tool('create_project',**{**x,'plan':'changed'})['error']['code'],'IDEMPOTENCY_CONFLICT')
 def test_status_unavailable(self):
  self.start('status-unavailable');v=self.tool('create_project',**self.payload());s=self.tool('get_project_creation_status',project_id=v['project_id']);self.assertEqual(s['error']['code'],'UNAVAILABLE')
 def test_search_failure_not_zero(self):
  self.start('apps-unavailable');self.assertEqual(self.tool('search_similar_apps',query='test')['error']['code'],'UNAVAILABLE')
if __name__=='__main__':unittest.main()
