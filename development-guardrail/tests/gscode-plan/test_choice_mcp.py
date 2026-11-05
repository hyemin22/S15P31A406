"""Windows stdio MCP contract tests; no business service or user configuration changes."""
import json
from pathlib import Path
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[3]
PLUGIN = ROOT / 'development-guardrail/plugins/gscode'
OPTIONS = [{'id': 'dept-1', 'label': '회계팀'}, {'id': 'dept-2', 'label': '운영팀'}]


def request(method, params=None, request_id=1):
    return {'jsonrpc': '2.0', 'id': request_id, 'method': method, 'params': params or {}}


def run_probe(messages, capability=None):
    init = request('initialize', {'protocolVersion': '2025-11-25', 'capabilities': capability if capability is not None else {'elicitation': {'form': {}}}})
    data = '\n'.join(json.dumps(m, ensure_ascii=False) for m in [init, *messages]) + '\n'
    proc = subprocess.run(['powershell.exe', '-NoLogo', '-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File', str(PLUGIN / 'mcp/choice-server.ps1')], input=data, text=True, encoding='utf-8', capture_output=True, timeout=15)
    assert proc.returncode == 0, proc.stderr
    assert not proc.stderr, proc.stderr
    return [json.loads(line) for line in proc.stdout.splitlines()]


def call(options=OPTIONS, request_id=2):
    return request('tools/call', {'name': 'select_multiple', 'arguments': {'question': '사용할 부서를 선택해 주세요.', 'options': options}}, request_id)


def answer(values=None, action='accept'):
    return {'jsonrpc': '2.0', 'id': 'choice-1', 'result': {'action': action, 'content': {'selections': values}}}


class ChoiceMcpTests(unittest.TestCase):
    def test_multiple_values_map_to_original_ids(self):
        output = run_probe([call(), answer(['회계팀', '운영팀'])])
        self.assertEqual(output[1]['method'], 'elicitation/create')
        self.assertEqual(output[-1]['result']['structuredContent']['selectedIds'], ['dept-1', 'dept-2'])
        self.assertEqual(output[-1]['result']['structuredContent']['status'], 'accepted')

    def test_one_selected_value_stays_array(self):
        result = run_probe([call(), answer(['운영팀'])])[-1]['result']['structuredContent']
        self.assertEqual(result['selectedIds'], ['dept-2'])

    def test_cancel_and_decline_do_not_select(self):
        for action in ['cancel', 'decline']:
            result = run_probe([call(), answer(action=action)])[-1]['result']['structuredContent']
            self.assertEqual(result, {'status': action, 'message': '', 'selectedIds': []})

    def test_missing_or_url_only_capability(self):
        for capability in [{}, {'elicitation': {'url': {}}}]:
            result = run_probe([call()], capability)
            self.assertEqual(len(result), 2)
            self.assertEqual(result[-1]['result']['structuredContent']['status'], 'unsupported')

    def test_legacy_capability(self):
        self.assertEqual(run_probe([call()], {'elicitation': {}})[-1]['method'], 'elicitation/create')

    def test_invalid_host_responses(self):
        for values in [[], '회계팀', ['없음'], ['회계팀', '회계팀'], [42]]:
            result = run_probe([call(), answer(values)])[-1]['result']['structuredContent']
            self.assertEqual(result['status'], 'invalid')
            self.assertEqual(result['selectedIds'], [])

    def test_duplicate_candidates_rejected_without_form(self):
        output = run_probe([call([OPTIONS[0], OPTIONS[0]])])
        self.assertEqual(len(output), 2)
        self.assertEqual(output[-1]['result']['structuredContent']['status'], 'invalid')

    def test_busy_cancellation_and_recovery(self):
        output = run_probe([call(), call(request_id=3), request('notifications/cancelled', {'requestId': 2}, None), call(request_id=4)])
        self.assertEqual(output[2]['result']['structuredContent']['status'], 'busy')
        self.assertEqual(output[-1]['id'], 'choice-2')

    def test_host_error(self):
        output = run_probe([call(), {'jsonrpc': '2.0', 'id': 'choice-1', 'error': {'code': -1, 'message': 'unsupported schema'}}])
        self.assertEqual(output[-1]['result']['structuredContent']['status'], 'error')

    def test_manifests_and_tool_discovery(self):
        for name, variable in [('mcp.json', '${PLUGIN_ROOT}'), ('.mcp.json', '${CLAUDE_PLUGIN_ROOT}')]:
            entry = json.loads((PLUGIN / name).read_text(encoding='utf-8'))['mcpServers']['gscode-choice']
            self.assertEqual(entry['args'][-1], variable + '/mcp/choice-server.ps1')
            self.assertEqual(entry['command'], 'powershell.exe')
        tool = run_probe([request('tools/list', request_id=2)])[-1]['result']['tools'][0]
        self.assertEqual(tool['name'], 'select_multiple')
        self.assertTrue(tool['annotations']['readOnlyHint'])


if __name__ == '__main__':
    unittest.main()
