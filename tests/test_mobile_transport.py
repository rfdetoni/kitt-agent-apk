import json
import queue
import unittest
from mobile_bridge import Bridge


class MobileTransportTests(unittest.TestCase):
    def bridge(self):
        bridge = Bridge.__new__(Bridge)
        bridge.events = queue.Queue()
        return bridge

    def test_order_and_batch_limit(self):
        bridge = self.bridge()
        frames = [json.dumps({"id": i, "text": "olá"}) for i in range(70)]
        for frame in frames:
            bridge.events.put(frame)
        self.assertEqual(json.loads(bridge.poll_batch()), frames[:64])
        self.assertEqual(json.loads(bridge.poll_batch()), frames[64:])

    def test_large_batch_soft_byte_limit(self):
        bridge = self.bridge()
        frames = ["x" * (512 * 1024), "next"]
        for frame in frames:
            bridge.events.put(frame)
        self.assertEqual(json.loads(bridge.poll_batch()), frames[:1])
        self.assertEqual(json.loads(bridge.poll_batch()), frames[1:])

    def test_idle_returns_empty_batch(self):
        bridge = self.bridge()
        self.assertEqual(json.loads(bridge.poll_batch()), [])
