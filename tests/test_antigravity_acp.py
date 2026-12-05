import json
import os
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path

from host.antigravity_acp import Relay


FAKE = """
import json, sys
for line in sys.stdin:
    req = json.loads(line)
    method = req.get('method')
    if method == 'initialize':
        result = {'protocolVersion': 1}
    elif method == 'session/new':
        result = {'sessionId': 'test', 'cwd': req['params']['cwd'], 'mcp': req['params']['mcpServers']}
    elif method == 'session/prompt':
        print(json.dumps({'jsonrpc':'2.0','method':'session/update','params':{'update':{'sessionUpdate':'agent_message_chunk','content':{'type':'text','text':'ok'}}}}), flush=True)
        result = {'stopReason':'end_turn'}
    else:
        continue
    print(json.dumps({'jsonrpc':'2.0','id':req['id'],'result':result}), flush=True)
"""


class RelayTest(unittest.TestCase):
    def test_authenticated_acp_roundtrip(self):
        with tempfile.TemporaryDirectory() as root:
            token = 'a' * 40
            with Relay(('127.0.0.1', 0), token, [sys.executable, '-u', '-c', FAKE], Path(root)) as server:
                thread = threading.Thread(target=server.serve_forever, daemon=True)
                thread.start()
                base = f'http://127.0.0.1:{server.server_port}'
                def call(method, path, data=None, auth=token):
                    request = urllib.request.Request(base + path, method=method,
                        data=json.dumps(data).encode() if data is not None else None,
                        headers={'Authorization':'Bearer '+auth, 'Content-Type':'application/json'})
                    with urllib.request.urlopen(request, timeout=5) as response:
                        return json.load(response)
                try:
                    with self.assertRaises(urllib.error.HTTPError) as rejected:
                        call('POST', '/acp/session', {}, 'wrong')
                    self.assertEqual(rejected.exception.code, 401)
                    opened = call('POST', '/acp/session', {})
                    path = '/acp/session/' + opened['id']
                    with self.assertRaises(urllib.error.HTTPError) as busy:
                        call('POST', '/acp/session', {})
                    self.assertEqual(busy.exception.code, 409)
                    def exchange(method, params, id):
                        call('POST', path, {'jsonrpc':'2.0','method':method,'params':params,'id':id})
                        frames = []
                        for _ in range(10):
                            frames.extend(call('GET', path)['frames'])
                            if any(f.get('id') == id for f in frames):
                                return frames
                        self.fail('ACP response missing')
                    self.assertEqual(exchange('initialize', {}, 1)[-1]['result']['protocolVersion'], 1)
                    result = exchange('session/new', {'cwd':'/other','mcpServers':[{'name':'bad'}]}, 2)[-1]['result']
                    self.assertEqual(result['cwd'], root)
                    self.assertEqual(result['mcp'], [])
                    with self.assertRaises(urllib.error.HTTPError) as foreign:
                        call('POST', path, {'jsonrpc':'2.0','method':'session/prompt','id':9,
                                            'params':{'sessionId':'foreign','prompt':[{'type':'text','text':'hi'}]}})
                    self.assertEqual(foreign.exception.code, 400)
                    frames = exchange('session/prompt', {'sessionId':'test','prompt':[{'type':'text','text':'hi'}]}, 3)
                    self.assertEqual(frames[0]['params']['update']['content']['text'], 'ok')
                    self.assertEqual(frames[-1]['result']['stopReason'], 'end_turn')
                    self.assertTrue(call('DELETE', path)['ok'])
                finally:
                    server.shutdown()
                    thread.join(timeout=5)
