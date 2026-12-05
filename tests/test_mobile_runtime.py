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
from kitt.core.autonomy_store import AutonomyStore
root = Path(os.environ['HOME']) / 'workspace'
root.mkdir()
profile = dict(backend='openai', protocol='openai-chatgpt-plan',
               model='synthetic', base_url='https://api.openai.com',
               supports_tools=True, context_window=8192, max_output_tokens=1200)
(root / '.kitt-router.json').write_text(json.dumps({
    'profiles': {'mobile': profile},
    'routing': {task: 'mobile' for task in ('context-gather','summarize','code-generation','code-edit','validate-diff')}
}))
AutonomyStore(str(root)).set_preset('supervised')
config = RuntimeConfig(workspace_file_tools_only=True, economy_mode=True, architect_enabled=False, daemon_enabled=False, daemon_auto_start=False,
    scheduler_enabled=False, wake_scheduler_enabled=False,
    executable_skills_enabled=False, retained_agents_enabled=False,
    peer_agent_messages_enabled=False, provider_failover_enabled=False,
    dream_enabled=False, max_children=0, max_subagents_per_turn=0,
    max_index_files=1000, max_index_bytes=16*1024*1024)
runtime = KittRuntime.build(str(root), config=config)
try:
    assert runtime.compaction.summarizer is None
    assert not runtime.processor.enable_context_summary
    assert runtime.registry.repository_index.query_graph({'action':'stats'})['action'] == 'stats'
    from kitt.runtime.virtual_catalog import query_catalog
    from kitt.security.workspace_file_surface import OPERATIONS
    result = query_catalog(runtime.registry, {'action':'list'}, capabilities=set(), operations=OPERATIONS)
    assert result['invocations'] == 0
    assert any(x['path']=='kitt://tools/builtin/vfs.catalog' for x in result['entries'])
    assert not runtime.children.enabled
    assert runtime.children.max_children == 0
    assert runtime.registry.policy.evaluate_tool('write_file', {'path':'index.html','content':'ok'}) == 'ASK'
    assert runtime.registry.policy.evaluate_tool('run_command', {'argv':['ls']}) == 'DENY'
    assert not runtime.registry.execute_tool('kitt_runtime', {'operation':'process.run','arguments':{'argv':['ls']}}).success
    assert runtime.processor.router.resolve_profile_for_task('code-generation')[1].protocol == 'openai-chatgpt-plan'
finally:
    runtime.close()
"""
        with tempfile.TemporaryDirectory() as home:
            env = dict(os.environ, HOME=home)
            result = subprocess.run([sys.executable, "-c", code], env=env,
                                    capture_output=True, text=True, timeout=60)
            self.assertEqual(result.returncode, 0, result.stderr[-6000:])
