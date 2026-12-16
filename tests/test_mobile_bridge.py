"""Desktop smoke of the pinned Agent's embedded ACP bootstrap (no LLM call)."""
import asyncio
import json
import os
from pathlib import Path
import queue
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "app/src/main/python"))
from mobile_bridge import Bridge, Input


class MobileBridgeTests(unittest.TestCase):
    def test_pinned_runtime_starts_read_only_bridge_and_closes_on_eof(self):
        original_cwd = Path.cwd()
        with tempfile.TemporaryDirectory() as temporary, patch.dict(
            os.environ, {"KITT_HOME": str(Path(temporary) / "state")}
        ):
            bridge = Bridge.__new__(Bridge)
            bridge.input = Input()
            bridge.input.frames.put("")
            bridge.events = queue.Queue(maxsize=2048)
            try:
                asyncio.run(bridge._serve(
                    temporary, "https://example.invalid/v1", "test-model", ""
                ))
                event = json.loads(bridge.events.get_nowait())
                self.assertEqual(event["method"], "mobile/ready")
                self.assertEqual(Path(event["params"]["cwd"]), Path(temporary) / "workspace")
            finally:
                os.chdir(original_cwd)


if __name__ == "__main__":
    unittest.main()
