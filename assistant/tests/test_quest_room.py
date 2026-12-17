import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("room", Path(__file__).resolve().parents[1] / "scripts/check-quest-room.py")
room = importlib.util.module_from_spec(spec)
spec.loader.exec_module(room)

RUN = """check=armed
xr_focus=false
xr_focus=true
panel_ready
avatar_listeners_ready
selection=Chat
selection=Work
selection=Chat
check=tabs_verified"""


class RoomTests(unittest.TestCase):
    def test_current_room_alternates_and_restores(self):
        for lines in (RUN, RUN.replace("Work", "tmp").replace("Chat", "Work").replace("tmp", "Chat")):
            result = room.evidence("private\n" + lines)
            self.assertTrue(all(result.values()))
            self.assertNotIn("Chat", str(result))
            self.assertNotIn("private", str(result))

    def test_stale_partial_and_interrupted_checks(self):
        for lines in (RUN.split("\n", 1)[1], RUN + "\n" + RUN):
            with self.assertRaises(room.Blocked):
                room.evidence(lines)
        for line in RUN.splitlines()[2:]:
            self.assertFalse(all(room.evidence(RUN.replace(line, "", 1)).values()))
        for change in ("xr_focus=false\nselection=Work", "selection=Work\nselection=Chat", "selection=Chat"):
            self.assertFalse(all(room.evidence(RUN.replace("selection=Work", change)).values()))
        self.assertFalse(all(room.evidence(RUN + "\nxr_focus=false").values()))
        self.assertFalse(all(room.evidence("panel_ready\n" + RUN.replace("panel_ready", "")).values()))

    def test_private_scene_requires_single_selected_tab_and_owner(self):
        def tab(name, x, selected):
            return (f'resource-id="dev.quest.assistant:id/room_{name}"\n'
                    f'package="dev.quest.assistant"\n clickable="true"\n enabled="true"\n'
                    f'selected="{selected}"\nbounds="[{x},10][{x+10},30]"\n')
        layout = ('display id="9"\n' + tab("chat", 10, "true") + tab("work", 40, "false") +
                  tab("toggle", 70, "false") + 'resource-id="dev.quest.assistant:id/room_options"\n'
                  'package="dev.quest.assistant"\n')
        display, buttons, selected, options = room.scene_controls(layout)
        self.assertEqual((9, "chat", True), (display, selected, options))
        self.assertEqual((40, 10, 50, 30), buttons["work"])
        for invalid in (layout * 2, layout.replace('id="9"', 'id="0"'),
                        layout.replace('selected="false"', 'selected="true"', 1),
                        layout.replace('package="dev.quest.assistant"', 'package="other"', 1),
                        layout.replace('enabled="true"', 'enabled="false"', 1),
                        layout.replace('selected="true"', 'selected="false"')):
            with self.assertRaises(room.Blocked):
                room.scene_controls(invalid)

    def test_only_the_attached_surface_can_take_focus(self):
        app = room.SceneTabs("never-run", "private")
        app.app_pid, app.app_uid = "111", "10015"
        buttons = {"chat": (10, 10, 30, 40), "work": (50, 10, 80, 40), "toggle": (100, 10, 130, 40)}
        meta = {
            "cmd": "RECORD_AUDIO: allow", "am": "0", "pidof": "111", "input_method": "",
            "window": "mCurrentFocus=Window{ffaa u0 dev.quest.assistant/scene}",
            "activity": "mResumedActivity: dev.quest.assistant/.RoomActivity",
            "input": ("name='ffaa dev.quest.assistant', displayId=9, inputConfig=0x0, alpha=1.00, "
                      "frame=[0,0][300,400], globalScale=1.000000, ownerPid=111, ownerUid=10015,"),
        }
        def stub(*args):
            return meta[args[1] if args[0] == "dumpsys" else args[0]]
        app.shell = stub
        self.assertEqual("ffaa", app.scope(9, buttons))
        for key, value in (("cmd", "RECORD_AUDIO: running"), ("pidof", "222"),
                           ("window", meta["window"].replace("ffaa", "ffbb")),
                           ("input", meta["input"].replace("ownerPid=111", "ownerPid=222")),
                           ("input", meta["input"]+"\n"+meta["input"])):
            old = meta[key]
            meta[key] = value
            with self.assertRaises(room.Blocked):
                app.scope(9, buttons)
            meta[key] = old

    def test_no_dispatch_on_old_version(self):
        job = room.Room("never-run", "private")
        with self.assertRaisesRegex(room.Blocked, "room-check-build-required"):
            job.run("0.12.89", "a" * 64, {})
