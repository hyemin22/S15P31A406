import json, pathlib, subprocess, unittest
ROOT=pathlib.Path(__file__).resolve().parents[1]
class TestMcpApps(unittest.TestCase):
    def test_ui_resource_and_tool(self):
        p=subprocess.Popen(['node',str(ROOT/'mock/apps-server.mjs')],stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True)
        try:
            def rpc(i,method,params=None):
                p.stdin.write(json.dumps({'jsonrpc':'2.0','id':i,'method':method,'params':params or {}})+'\n');p.stdin.flush()
                return json.loads(p.stdout.readline())['result']
            info=rpc(1,'initialize')
            self.assertIn('resources',info['capabilities'])
            tools=rpc(2,'tools/list')['tools']
            t=next(x for x in tools if x['name']=='open_planning_ui')
            self.assertEqual(t['_meta']['ui']['resourceUri'],'ui://gscode/planning/index.html')
            res=rpc(3,'resources/read',{'uri':'ui://gscode/planning/index.html'})['contents'][0]
            self.assertEqual(res['mimeType'],'text/html;profile=mcp-app')
            self.assertIn('required-star',res['text'])
            self.assertIn('필수',res['text'])
            self.assertTrue(json.loads(rpc(4,'tools/call',{'name':'open_planning_ui','arguments':{}})['content'][0]['text'])['mock'])
        finally:
            p.terminate();p.wait(timeout=5)
