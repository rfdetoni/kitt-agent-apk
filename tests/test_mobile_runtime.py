import os
import subprocess
import sys
import tempfile
import unittest

class MobileRuntimeTest(unittest.TestCase):
    def test_mobile_runtime_builds_with_disabled_children(self):
        # A fresh subprocess isolates HOME, router config and globals.
        code = """
import json, os
from pathlib import Path
from kitt.core.runtime_config import RuntimeConfig
from kitt.core.runtime import KittRuntime
root = Path(os.environ['HOME']) / 'workspace'
root.mkdir()
profile = dict(backend='openai', protocol='openai-chatgpt-plan',
               model='synthetic', base_url='https://api.openai.com',
               supports_tools=False, context_window=8192, max_output_tokens=1200)
(root / '.kitt-router.json').write_text(json.dumps({
    'profiles': {'mobile': profile},
    'routing': {task: 'mobile' for task in ('context-gather','summarize','code-generation','code-edit','validate-diff')}
}))
config = RuntimeConfig(daemon_enabled=False, daemon_auto_start=False,
    scheduler_enabled=False, wake_scheduler_enabled=False,
    executable_skills_enabled=False, retained_agents_enabled=False,
    peer_agent_messages_enabled=False, provider_failover_enabled=False,
    dream_enabled=False, max_children=0, max_subagents_per_turn=0,
    max_index_files=1000, max_index_bytes=16*1024*1024)
runtime = KittRuntime.build(str(root), config=config)
try:
    assert not runtime.children.enabled
    assert runtime.children.max_children == 0
    assert runtime.processor.router.resolve_profile_for_task('code-generation')[1].protocol == 'openai-chatgpt-plan'
finally:
    runtime.close()
"""
        with tempfile.TemporaryDirectory() as home:
            env = dict(os.environ, HOME=home)
            result = subprocess.run([sys.executable, "-c", code], env=env,
                                    capture_output=True, text=True, timeout=60)
            self.assertEqual(result.returncode, 0, result.stderr[-6000:])
