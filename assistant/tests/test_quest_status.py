import importlib.util
from pathlib import Path
import unittest


script = Path(__file__).resolve().parents[1] / "scripts" / "check-quest-status.py"
spec = importlib.util.spec_from_file_location("status", script)
status = importlib.util.module_from_spec(spec)
spec.loader.exec_module(status)


class StatusChecks(unittest.TestCase):
    def test_active_network_only(self):
        reference = ("Active default network: 55\n"
                     "network{58} Transports: WIFI Capabilities: INTERNET&VALIDATED\n"
                     "network{55} Transports: WIFI Capabilities: INTERNET&NOT_VPN\n")
        self.assertIn("unconfirmed", status.network_reply(reference))
        self.assertIn("sign-in", status.network_reply(reference.replace("NOT_VPN", "CAPTIVE_PORTAL")))
        self.assertEqual("Online over Wi-Fi.", status.network_reply(reference.replace("NOT_VPN", "VALIDATED")))
        for state in (reference.replace("WIFI", "VPN"), reference.replace("55}", "54}"), reference * 2):
            with self.assertRaises(status.Blocked):
                status.network_reply(state)

    def test_storage_units(self):
        self.assertEqual({"10 MB free."}, status.storage_replies(10_000))
        self.assertEqual({"10.0 GB free."}, status.storage_replies(9_765_625))
        self.assertEqual({"10.0 GB free.", "10.1 GB free."}, status.storage_replies(9_814_453))

    def test_brightness_and_charging(self):
        sample = status.Status("unused", "private")
        sample.shell = lambda *args: {"screen_brightness_mode": "0", "screen_brightness": "92",
                                      "battery": "status: 2"}[args[-1]]
        self.assertEqual({"Brightness is 36 percent."}, sample.brightness())
        self.assertEqual({"The headset is charging."}, sample.charging())
        sample.shell = lambda *args: "1"
        self.assertEqual({"Automatic brightness is on."}, sample.brightness())
