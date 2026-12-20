"""Offline checks for the optional Home Assistant examples. Requires PyYAML."""
from pathlib import Path

import yaml


class Blueprint(yaml.SafeLoader):
    pass


Blueprint.add_constructor("!input", lambda loader, node: ("input", loader.construct_scalar(node)))


def read(file):
    return yaml.load(Path(__file__).with_name(file).read_text(encoding="utf-8"), Loader=Blueprint)


script = read("view-maintenance.yaml")
selector = script["blueprint"]["input"]["view_device"]["selector"]
assert script["blueprint"]["domain"] == "script"
assert selector["device"]["filter"] == [{"integration": "mobile_app"}]
options = script["fields"]["command"]["selector"]["select"]["options"]
commands = ["restart", "clear_cache", "reboot"]
assert [option["value"] for option in options] == commands
notify = script["sequence"][-1]
assert notify["device_id"] == ("input", "view_device")
for item in (notify, read("automation.yaml")["actions"][0]):
    assert item["domain"] == "mobile_app" and item["type"] == "notify"
    assert item["message"] == "view_maintenance"
    assert set(item["data"]) == {"command", "request_id", "issued_at"}
buttons = read("dashboard-buttons.yaml")["cards"]
assert [b["tap_action"]["data"]["command"] for b in buttons] == commands
for button in buttons:
    tap = button["tap_action"]
    assert tap["action"] == "perform-action" and tap["perform_action"] == "script.view_hall"
    assert tap["confirmation"]["text"] and button["hold_action"]["action"] == "none"
print("View blueprint, device action and three dashboard buttons agree")
