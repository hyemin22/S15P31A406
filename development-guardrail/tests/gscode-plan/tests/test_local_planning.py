"""Local browser planning session: MCP tools (open_planning_ui / get_planning_result) + detached loopback planning daemon.

Runs mock/apps-sdk-server.mjs over stdio (needs the already-installed node_modules) and talks HTTP to 127.0.0.1 only.
Every test uses its own GSCODE_PLANNING_STATE_DIR, so the user's real planning daemon is never touched; tearDownModule
stops every daemon the tests started (through the stop command only) and checks that their processes and ports are gone.
"""
import ctypes, http.client, json, os, pathlib, re, shutil, socket, subprocess, sys, tempfile, threading, time, unittest
from urllib.parse import urlsplit

ROOT = pathlib.Path(__file__).resolve().parents[1]
SERVER = ROOT / 'mock/apps-sdk-server.mjs'
CONTROL = ROOT / 'mock/planning-control.mjs'
DAEMON = ROOT / 'mock/planning-daemon.mjs'
LOG = ROOT / '.gscode-debug/mcp-apps.log'

VALID = dict(selected_features=['trend', 'departments', 'kpi'], similar_app_decision='new', similar_reviewed=True,
             preview_confirmed=True, design_choice='recommend', design_notes='', data_kind='internal',
             file_usage='planning_only', data_operation='read_only', requested_scope='own_department',
             project_name='sales-performance-dashboard', policy_confirmed=True, plan_review_confirmed=True, mock=True)

STATE_DIRS = []     # every state dir created here; cleaned up in tearDownModule
DAEMON_PIDS = set()  # every daemon pid seen; all must be gone at the end


def new_state_dir():
    d = tempfile.mkdtemp(prefix='gscode-planning-test-')
    STATE_DIRS.append(d)
    return d


def planning_env(state, **env):
    return {**os.environ, 'GSCODE_PLANNING_OPEN_BROWSER': '0', 'GSCODE_DIAG_SOURCE': 'test', 'GSCODE_PLANNING_STATE_DIR': state, **env}


def control(cmd, state, **env):
    r = subprocess.run(['node', str(CONTROL), cmd], capture_output=True, text=True, encoding='utf-8', env=planning_env(state, **env), timeout=30)
    if r.returncode: raise RuntimeError(r.stderr)
    return json.loads(r.stdout)


def server_info(state):
    f = pathlib.Path(state) / 'server.json'
    if not f.exists(): return None
    info = json.loads(f.read_text('utf-8'))
    DAEMON_PIDS.add(info['pid'])
    return info


if sys.platform == 'win32':
    _k32 = ctypes.WinDLL('kernel32', use_last_error=True)

    def pid_alive(pid):
        h = _k32.OpenProcess(0x1000, False, pid)  # PROCESS_QUERY_LIMITED_INFORMATION; never terminates anything
        if not h: return ctypes.get_last_error() == 5  # access denied: exists but not ours
        try:
            code = ctypes.c_ulong()
            return bool(_k32.GetExitCodeProcess(h, ctypes.byref(code))) and code.value == 259  # STILL_ACTIVE
        finally:
            _k32.CloseHandle(h)
else:
    def pid_alive(pid):
        try: os.kill(pid, 0)
        except ProcessLookupError: return False
        except PermissionError: return True
        return True


def port_open(port):
    try: socket.create_connection(('127.0.0.1', port), timeout=1).close()
    except OSError: return False
    return True


def wait_until(fn, timeout=8.0):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if fn(): return True
        time.sleep(0.05)
    return fn()


def stop_daemon(state):
    """Stops the state dir's daemon via the stop command and asserts its process, port and state files are gone."""
    info = server_info(state)
    r = control('stop', state)
    if info:
        if not r.get('stopped'): raise AssertionError(f'stop failed: {r}')
        if not wait_until(lambda: not pid_alive(info['pid'])): raise AssertionError(f"daemon pid {info['pid']} still alive")
        if port_open(info['port']): raise AssertionError(f"port {info['port']} still open")
    for name in ('server.json', 'server.lock'):
        if (pathlib.Path(state) / name).exists(): raise AssertionError(f'{name} left behind')
    return r


def tearDownModule():
    leftovers = []
    for d in STATE_DIRS:
        try:
            if server_info(d): stop_daemon(d)
        except Exception as e:
            leftovers.append(f'{d}: {e}')
        shutil.rmtree(d, ignore_errors=True)
    alive = [p for p in DAEMON_PIDS if pid_alive(p)]
    if leftovers or alive: raise AssertionError(f'test daemons not cleaned up: {leftovers} alive={alive}')


class McpProcess:
    def __init__(self, state, **env):
        self.p = subprocess.Popen(['node', str(SERVER)], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                  text=True, encoding='utf-8', env=planning_env(state, **env))
        self.next_id = 0
        self.rpc('initialize', {'protocolVersion': '2025-03-26', 'capabilities': {}, 'clientInfo': {'name': 'local-planning-test', 'version': '0'}})
        self.send({'jsonrpc': '2.0', 'method': 'notifications/initialized'})

    def send(self, msg):
        self.p.stdin.write(json.dumps(msg, ensure_ascii=False) + '\n'); self.p.stdin.flush()

    def rpc(self, method, params=None):
        self.next_id += 1
        self.send({'jsonrpc': '2.0', 'id': self.next_id, 'method': method, 'params': params or {}})
        while True:
            line = self.p.stdout.readline()
            if not line: raise RuntimeError('MCP server exited')
            msg = json.loads(line)
            if msg.get('id') == self.next_id:
                if 'error' in msg: raise RuntimeError(msg['error'])
                return msg['result']

    def tool(self, name, **args):
        r = self.rpc('tools/call', {'name': name, 'arguments': args})
        return json.loads(r['content'][0]['text'])

    def open_session(self):
        return parse_session(self.tool('open_planning_ui'))

    def close(self):
        if self.p.poll() is None:
            self.p.stdin.close()
            try: self.p.wait(timeout=5)
            except subprocess.TimeoutExpired: self.p.kill(); self.p.wait()
        self.p.stdout.close()


def parse_session(s):
    u = urlsplit(s['url'])
    s['origin'] = f'{u.scheme}://{u.netloc}'
    s['path'] = u.path
    s['token'] = dict(p.split('=', 1) for p in u.fragment.split('&'))['token']
    return s


def request(s, method, path, body=None, headers=None, host=None, raw=None):
    u = urlsplit(s['origin'])
    c = http.client.HTTPConnection(u.hostname, u.port, timeout=5)
    try:
        c.putrequest(method, path, skip_host=True, skip_accept_encoding=True)
        c.putheader('Host', host or u.netloc)
        data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
        for k, v in (headers or {}).items(): c.putheader(k, v)
        if data is not None: c.putheader('Content-Length', str(len(data)))
        c.endheaders(data)
        r = c.getresponse()
        text = r.read().decode('utf-8')
        return r.status, dict(r.getheaders()), text
    finally:
        c.close()


def submit(s, decisions, token=None, session_id=None, **headers):
    h = {'Origin': s['origin'], 'Content-Type': 'application/json', 'Authorization': 'Bearer ' + (token or s['token']), **headers}
    h = {k: v for k, v in h.items() if v is not None}
    status, hdrs, text = request(s, 'POST', f"/api/sessions/{session_id or s['session_id']}/submit", {'decisions': decisions}, h)
    return status, json.loads(text)


class LocalPlanningTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.state = new_state_dir()
        cls.mcp = McpProcess(cls.state)

    @classmethod
    def tearDownClass(cls):
        cls.mcp.close()
        stop_daemon(cls.state)

    def test_tools_and_mcp_apps_path_kept(self):
        tools = {t['name']: t for t in self.mcp.rpc('tools/list')['tools']}
        self.assertEqual(tools['open_planning_ui']['_meta']['ui']['resourceUri'], 'ui://gscode/planning/index.html')
        for name in ('get_planning_result', 'submit_planning_decisions'): self.assertIn(name, tools)
        self.assertNotIn('create_project', tools)

    def test_session_creation(self):
        a, b = self.mcp.open_session(), self.mcp.open_session()
        for s in (a, b):
            self.assertRegex(s['session_id'], r'^ps_[0-9a-f]{32}$')
            self.assertRegex(s['token'], r'^[A-Za-z0-9_-]{43}$')
            self.assertTrue(s['origin'].startswith('http://127.0.0.1:'))
            self.assertEqual(s['path'], f"/s/{s['session_id']}/")
            self.assertFalse(s['browser_open_attempted'])
            self.assertIsInstance(s['server_reused'], bool)
            self.assertFalse(s['project_created'])
            self.assertIn('선택 완료', s['instructions'])
        self.assertNotEqual(a['session_id'], b['session_id'])
        self.assertNotEqual(a['token'], b['token'])
        self.assertEqual(self.mcp.tool('get_planning_result', session_id=a['session_id'])['status'], 'pending')

    def test_ui_served_with_existing_html_and_csp(self):
        s = self.mcp.open_session()
        status, h, html = request(s, 'GET', s['path'])
        self.assertEqual(status, 200)
        for term in ('required-star', '필수', 'data-feature', 'previewConfirmed', 'function validate()', './local-bridge.js'):
            with self.subTest(term=term): self.assertIn(term, html)
        self.assertNotIn('mcp-bridge.js', html)
        self.assertNotIn(s['token'], html)
        nonce = re.search(r"script-src 'nonce-([^']+)'", h['Content-Security-Policy']).group(1)
        self.assertEqual(html.count(f'nonce="{nonce}"'), 2)
        self.assertIn("frame-ancestors 'none'", h['Content-Security-Policy'])
        self.assertEqual(h['X-Content-Type-Options'], 'nosniff')
        self.assertEqual(h['Referrer-Policy'], 'no-referrer')
        self.assertEqual(h['Cache-Control'], 'no-store')
        self.assertNotIn('Access-Control-Allow-Origin', h)
        self.assertEqual(request(s, 'GET', s['path'] + 'local-bridge.js')[0], 200)
        status, h, _ = request(s, 'GET', s['path'].rstrip('/'))
        self.assertEqual((status, h['Location']), (308, s['path']))
        self.assertEqual(request(s, 'GET', '/s/ps_' + '0' * 32 + '/')[0], 404)
        self.assertEqual(request(s, 'GET', '/s/../../package.json')[0], 404)
        self.assertEqual(request(s, 'GET', s['path'] + '../mcp-bridge.js')[0], 404)

    def test_required_fields_validated_on_server(self):
        s = self.mcp.open_session()
        cases = {
            'similar_reviewed': {'similar_reviewed': False},
            'similar_app_decision': {'similar_app_decision': 'reuse'},
            'preview_confirmed': {'preview_confirmed': False},
            'design_choice': {'design_choice': 'custom', 'design_notes': '막대그래프로'},
            'requested_scope': {'requested_scope': 'undecided'},
            'project_name': {'project_name': '   '},
            'policy_confirmed': {'policy_confirmed': False},
            'plan_review_confirmed': {'plan_review_confirmed': False},
            'selected_features': {'selected_features': []},
            'data_kind': {'data_kind': 'rds_direct'},
            'mock': {'mock': False},
            'unexpected': {'unexpected': 'x'},
        }
        for field, change in cases.items():
            with self.subTest(field=field):
                status, body = submit(s, {**VALID, **change})
                self.assertEqual(status, 422)
                self.assertEqual(body['error']['code'], 'VALIDATION_ERROR')
                self.assertIn(field, [e['field'] for e in body['errors']])
        missing = dict(VALID); del missing['requested_scope']
        self.assertEqual(submit(s, missing)[0], 422)
        self.assertEqual(submit(s, {**VALID, 'selected_features': ['trend', 'trend']})[0], 422)
        self.assertEqual(submit(s, {**VALID, 'project_name': 'a' * 101})[0], 422)
        self.assertEqual(submit(s, {**VALID, 'project_name': 'a\u0000b'})[0], 422)
        self.assertEqual(submit(s, {**VALID, 'project_name': 'a\nb'})[0], 422)
        self.assertEqual(self.mcp.tool('get_planning_result', session_id=s['session_id'])['status'], 'pending')

    def test_submit_then_result_and_duplicate(self):
        s = self.mcp.open_session()
        self.assertNotIn('decisions', self.mcp.tool('get_planning_result', session_id=s['session_id']))
        status, body = submit(s, {**VALID, 'project_name': '  sales-performance-dashboard  '})
        self.assertEqual(status, 200)
        self.assertTrue(body['accepted'])
        r = self.mcp.tool('get_planning_result', session_id=s['session_id'])
        self.assertEqual(r['status'], 'completed')
        self.assertEqual(r['decisions'], VALID)
        self.assertFalse(r['project_created'])
        self.assertIn('create_project 승인이 아니며', r['next_step'])
        status, _, text = request(s, 'GET', f"/api/sessions/{s['session_id']}/status", headers={'Authorization': 'Bearer ' + s['token']})
        self.assertEqual((status, json.loads(text)['status']), (200, 'completed'))
        # Duplicate submission is rejected and the first result is kept.
        status, body = submit(s, {**VALID, 'project_name': 'changed'})
        self.assertEqual((status, body['error']['code']), (409, 'ALREADY_SUBMITTED'))
        self.assertEqual(self.mcp.tool('get_planning_result', session_id=s['session_id'])['decisions']['project_name'], 'sales-performance-dashboard')

    def test_sessions_isolated(self):
        a, b = self.mcp.open_session(), self.mcp.open_session()
        self.assertEqual(submit(a, VALID, session_id=b['session_id'])[0], 401)  # A's token cannot write B
        self.assertEqual(request(a, 'GET', f"/api/sessions/{b['session_id']}/status", headers={'Authorization': 'Bearer ' + a['token']})[0], 401)
        self.assertEqual(submit(a, {**VALID, 'project_name': 'only-a'})[0], 200)
        rb = self.mcp.tool('get_planning_result', session_id=b['session_id'])
        self.assertEqual(rb['status'], 'pending')
        self.assertNotIn('decisions', rb)
        self.assertEqual(submit(b, {**VALID, 'project_name': 'only-b'})[0], 200)
        self.assertEqual(self.mcp.tool('get_planning_result', session_id=a['session_id'])['decisions']['project_name'], 'only-a')
        self.assertEqual(self.mcp.tool('get_planning_result', session_id=b['session_id'])['decisions']['project_name'], 'only-b')

    def test_authentication_failures(self):
        s = self.mcp.open_session()
        path = f"/api/sessions/{s['session_id']}/submit"
        base = {'Origin': s['origin'], 'Content-Type': 'application/json'}
        for auth in (None, 'Bearer ', 'Bearer ' + 'A' * 43, 'Basic ' + s['token'], s['token'], 'Bearer ' + s['token'] + 'x'):
            with self.subTest(auth=auth):
                h = {**base, **({'Authorization': auth} if auth is not None else {})}
                status, _, text = request(s, 'POST', path, {'decisions': VALID}, h)
                self.assertEqual((status, json.loads(text)['error']['code']), (401, 'UNAUTHENTICATED'))
        self.assertEqual(request(s, 'GET', f"/api/sessions/{s['session_id']}/status")[0], 401)
        self.assertEqual(self.mcp.tool('get_planning_result', session_id=s['session_id'])['status'], 'pending')
        self.assertEqual(self.mcp.tool('get_planning_result', session_id='ps_' + 'f' * 32)['status'], 'not_found')
        self.assertEqual(self.mcp.tool('get_planning_result', session_id='../../etc')['status'], 'not_found')

    def test_origin_host_cors_and_body_limits(self):
        s = self.mcp.open_session()
        path = f"/api/sessions/{s['session_id']}/submit"
        self.assertEqual(submit(s, VALID, Origin='http://evil.example')[0], 403)
        self.assertEqual(submit(s, VALID, Origin='null')[0], 403)
        self.assertEqual(submit(s, VALID, Origin=None)[0], 403)
        self.assertEqual(submit(s, VALID, **{'Sec-Fetch-Site': 'cross-site'})[0], 403)
        port = urlsplit(s['origin']).port
        self.assertEqual(request(s, 'GET', s['path'], host=f'evil.example:{port}')[0], 403)  # DNS rebinding
        status, h, _ = request(s, 'OPTIONS', path, headers={'Origin': 'http://evil.example', 'Access-Control-Request-Method': 'POST'})
        self.assertEqual(status, 403)
        self.assertNotIn('Access-Control-Allow-Origin', h)
        self.assertEqual(submit(s, VALID, **{'Content-Type': 'text/plain'})[0], 415)
        auth = {'Origin': s['origin'], 'Content-Type': 'application/json', 'Authorization': 'Bearer ' + s['token']}
        self.assertEqual(request(s, 'POST', path, headers=auth, raw=b'{not json')[0], 400)
        big = json.dumps({'decisions': {**VALID, 'design_notes': 'x' * 20000}}).encode()
        self.assertEqual(request(s, 'POST', path, headers=auth, raw=big)[0], 413)
        self.assertEqual(self.mcp.tool('get_planning_result', session_id=s['session_id'])['status'], 'pending')

    def test_html_in_values_is_stored_as_data_only(self):
        s = self.mcp.open_session()
        payload = '<img src=x onerror=alert(1)>'
        status, body = submit(s, {**VALID, 'project_name': payload})
        self.assertEqual(status, 200)
        self.assertEqual(self.mcp.tool('get_planning_result', session_id=s['session_id'])['decisions']['project_name'], payload)
        _, h, html = request(s, 'GET', s['path'])
        self.assertNotIn(payload, html)


# Stands in for a Node.js MCP host (like Claude Code): spawns the MCP server as an ordinary child, opens a planning
# session, then exits without closing it. On Windows libuv puts such children in a kill-on-close job object, so the MCP
# server is killed with the host; the planning daemon must still survive.
NODE_HOST = r"""
import { spawn } from 'node:child_process';
import readline from 'node:readline';
const child=spawn(process.execPath,[process.argv[2]],{stdio:['pipe','pipe','ignore']});
const send=(m)=>child.stdin.write(JSON.stringify(m)+'\n');
readline.createInterface({input:child.stdout}).on('line',line=>{
 const m=JSON.parse(line);
 if(m.id===1){send({jsonrpc:'2.0',method:'notifications/initialized'});send({jsonrpc:'2.0',id:2,method:'tools/call',params:{name:'open_planning_ui',arguments:{}}});}
 if(m.id===2)process.stdout.write(JSON.stringify({mcp_pid:child.pid,result:JSON.parse(m.result.content[0].text)})+'\n',()=>process.exit(0));
});
send({jsonrpc:'2.0',id:1,method:'initialize',params:{protocolVersion:'2025-03-26',capabilities:{},clientInfo:{name:'node-host-harness',version:'0'}}});
"""


def status(s, token=None):
    code, _, text = request(s, 'GET', f"/api/sessions/{s['session_id']}/status", headers={'Authorization': 'Bearer ' + (token or s['token'])})
    return code, (json.loads(text) if text else None)


def free_port():
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        return sock.getsockname()[1]


class DaemonLifecycleTest(unittest.TestCase):
    def setUp(self):
        self.state = new_state_dir()
        self.procs = []

    def tearDown(self):
        for p in self.procs: p.close()
        stop_daemon(self.state)

    def mcp(self, **env):
        p = McpProcess(self.state, **env)
        self.procs.append(p)
        return p

    def test_ui_and_submit_survive_mcp_exit_and_new_mcp_reads_result(self):
        a = self.mcp()
        s = a.open_session()
        self.assertFalse(s['server_reused'])
        info = server_info(self.state)
        a.close()
        self.assertIsNotNone(a.p.returncode)
        self.assertTrue(pid_alive(info['pid']))
        self.assertEqual(request(s, 'GET', s['path'])[0], 200)
        code, body = status(s)
        self.assertEqual((code, body['status']), (200, 'pending'))
        self.assertEqual(submit(s, VALID)[0], 200)
        b = self.mcp()
        r = b.tool('get_planning_result', session_id=s['session_id'])
        self.assertEqual((r['status'], r['decisions'], r['project_created']), ('completed', VALID, False))
        s2 = b.open_session()
        self.assertTrue(s2['server_reused'])
        self.assertEqual(s2['origin'], s['origin'])
        self.assertEqual(server_info(self.state)['pid'], info['pid'])

    def test_ui_survives_node_host_exit(self):
        host = pathlib.Path(self.state) / 'node-host.mjs'
        host.write_text(NODE_HOST, 'utf-8')
        r = subprocess.run(['node', str(host), str(SERVER)], capture_output=True, text=True, encoding='utf-8',
                           env=planning_env(self.state), timeout=30)
        self.assertEqual(r.returncode, 0, r.stderr)
        out = json.loads(r.stdout)
        s = parse_session(out['result'])
        self.assertTrue(wait_until(lambda: not pid_alive(out['mcp_pid'])), 'MCP server outlived its host')
        info = server_info(self.state)
        time.sleep(0.5)
        self.assertTrue(pid_alive(info['pid']))
        self.assertEqual(request(s, 'GET', s['path'])[0], 200)
        self.assertEqual(submit(s, VALID)[0], 200)
        self.assertEqual(self.mcp().tool('get_planning_result', session_id=s['session_id'])['status'], 'completed')

    def test_duplicate_server_prevented(self):
        a, b = self.mcp(), self.mcp()
        got = {}
        threads = [threading.Thread(target=lambda k, p: got.__setitem__(k, p.open_session()), args=(k, p)) for k, p in (('a', a), ('b', b))]
        for t in threads: t.start()
        for t in threads: t.join(30)
        self.assertEqual(got['a']['origin'], got['b']['origin'])
        info = server_info(self.state)
        # A second daemon started by hand sees the healthy one and exits without replacing it.
        r = subprocess.run(['node', str(DAEMON)], env=planning_env(self.state), timeout=30, capture_output=True)
        self.assertEqual(r.returncode, 0)
        after = server_info(self.state)
        self.assertEqual((after['pid'], after['instance_id'], after['port']), (info['pid'], info['instance_id'], info['port']))
        st = control('start', self.state)
        self.assertEqual((st['reused'], st['pid']), (True, info['pid']))
        self.assertNotIn('admin_token', st)
        self.assertEqual(control('status', self.state)['pid'], info['pid'])
        for s in got.values(): self.assertEqual(request(s, 'GET', s['path'])[0], 200)

    def test_result_survives_server_restart(self):
        a = self.mcp()
        s = a.open_session()
        self.assertEqual(submit(s, VALID)[0], 200)
        old = server_info(self.state)
        self.assertTrue(stop_daemon(self.state)['stopped'])
        self.assertIsNone(server_info(self.state))
        b = self.mcp()
        r = b.tool('get_planning_result', session_id=s['session_id'])  # read straight from the store, no server running
        self.assertEqual((r['status'], r['decisions']), ('completed', VALID))
        s2 = b.open_session()
        self.assertFalse(s2['server_reused'])
        new = server_info(self.state)
        self.assertNotEqual(new['pid'], old['pid'])
        moved = {**s, 'origin': s2['origin']}  # the earlier session is served by the new server too
        self.assertEqual(request(moved, 'GET', s['path'])[0], 200)
        self.assertEqual(status(moved)[1]['status'], 'completed')
        self.assertEqual(submit(moved, VALID)[0], 409)

    def test_session_expires(self):
        a = self.mcp(GSCODE_PLANNING_TTL_MS='800')
        s = a.open_session()
        self.assertEqual(request(s, 'GET', s['path'])[0], 200)
        time.sleep(1.3)
        self.assertEqual(request(s, 'GET', s['path'])[0], 404)
        self.assertEqual(submit(s, VALID)[0], 404)
        self.assertEqual(a.tool('get_planning_result', session_id=s['session_id'])['status'], 'expired')

    def test_result_retention_then_deletion(self):
        a = self.mcp(GSCODE_PLANNING_RESULT_TTL_MS='1000', GSCODE_PLANNING_TOMBSTONE_MS='1000')
        s = a.open_session()
        self.assertEqual(submit(s, VALID)[0], 200)
        self.assertEqual(a.tool('get_planning_result', session_id=s['session_id'])['status'], 'completed')
        f = pathlib.Path(self.state) / 'sessions' / f"{s['session_id']}.json"
        time.sleep(1.3)
        self.assertEqual(a.tool('get_planning_result', session_id=s['session_id'])['status'], 'expired')
        tomb = json.loads(f.read_text('utf-8'))
        self.assertEqual(tomb['status'], 'expired')
        for key in ('decisions', 'token_sha256'): self.assertNotIn(key, tomb)
        self.assertEqual(request(s, 'GET', s['path'])[0], 404)
        time.sleep(1.2)
        self.assertEqual(a.tool('get_planning_result', session_id=s['session_id'])['status'], 'not_found')
        self.assertFalse(f.exists())

    def test_idle_shutdown_after_submit(self):
        a = self.mcp(GSCODE_PLANNING_IDLE_MS='1000')
        s = a.open_session()
        info = server_info(self.state)
        a.close()
        time.sleep(2.5)  # past the idle time, but a pending session keeps the server up
        self.assertTrue(pid_alive(info['pid']))
        self.assertEqual(submit(s, VALID)[0], 200)
        self.assertTrue(wait_until(lambda: not pid_alive(info['pid']), 10), 'daemon did not exit when idle')
        self.assertFalse(port_open(info['port']))
        for name in ('server.json', 'server.lock'): self.assertFalse((pathlib.Path(self.state) / name).exists())
        self.assertEqual(self.mcp().tool('get_planning_result', session_id=s['session_id'])['status'], 'completed')

    def test_control_endpoints_refuse_browsers_and_bad_tokens(self):
        s = self.mcp().open_session()
        info = server_info(self.state)
        shut = lambda **h: request(s, 'POST', '/admin/shutdown', headers=h)[0]
        self.assertEqual(shut(), 401)
        self.assertEqual(shut(Authorization='Bearer ' + 'A' * 43), 401)
        self.assertEqual(shut(Authorization='Bearer ' + s['token']), 401)  # a session token is not the admin token
        self.assertEqual(shut(Authorization='Bearer ' + info['admin_token'], Origin=s['origin']), 403)
        self.assertEqual(shut(Authorization='Bearer ' + info['admin_token'], **{'Sec-Fetch-Site': 'same-origin'}), 403)
        self.assertEqual(request(s, 'GET', '/healthz', headers={'Origin': 'http://evil.example'})[0], 403)
        self.assertEqual(request(s, 'GET', '/healthz')[0], 200)
        time.sleep(0.3)
        self.assertTrue(pid_alive(info['pid']))
        self.assertEqual(request(s, 'GET', s['path'])[0], 200)

    def test_stop_never_signals_unrelated_process(self):
        other = subprocess.Popen(['node', '-e', 'setInterval(()=>{},1000)'])
        try:
            state = new_state_dir()
            fake = {'v': 1, 'service': 'gscode-planning', 'pid': other.pid, 'port': free_port(), 'instance_id': '0' * 32, 'admin_token': 'x' * 43}
            (pathlib.Path(state) / 'server.json').write_text(json.dumps(fake), 'utf-8')
            r = control('stop', state)
            self.assertFalse(r['stopped'])
            self.assertIn('left untouched', r['reason'])
            time.sleep(0.3)
            self.assertIsNone(other.poll())
            self.assertFalse((pathlib.Path(state) / 'server.json').exists())
            self.assertEqual(control('stop', state)['reason'], 'not running')
        finally:
            other.kill(); other.wait()

    def test_state_files_private_and_secrets_not_logged(self):
        a = self.mcp()
        s = a.open_session()
        self.assertEqual(submit(s, VALID)[0], 200)
        info = server_info(self.state)
        files = [p for p in pathlib.Path(self.state).rglob('*') if p.is_file()]
        self.assertEqual({p.name for p in files}, {'server.json', 'server.lock', f"{s['session_id']}.json"})
        for p in files: self.assertNotIn(s['token'], p.read_text('utf-8'))
        rec = json.loads((pathlib.Path(self.state) / 'sessions' / f"{s['session_id']}.json").read_text('utf-8'))
        self.assertRegex(rec['token_sha256'], r'^[0-9a-f]{64}$')
        log = LOG.read_text('utf-8')
        self.assertIn(s['session_id'], log)
        for secret in (s['token'], info['admin_token'], rec['token_sha256']): self.assertNotIn(secret, log)
        if sys.platform != 'win32':
            self.assertEqual(os.stat(self.state).st_mode & 0o777, 0o700)
            for p in files: self.assertEqual(p.stat().st_mode & 0o777, 0o600)

    def test_binds_loopback_only(self):
        port = urlsplit(self.mcp().open_session()['origin']).port
        addrs = {i[4][0] for i in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET)} - {'127.0.0.1'}
        for addr in addrs:
            with self.subTest(addr=addr), self.assertRaises(OSError):
                socket.create_connection((addr, port), timeout=2).close()


if __name__ == '__main__':
    unittest.main()
