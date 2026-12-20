"""Offline checks for the optional Home Assistant examples. Requires PyYAML and Jinja2."""
from datetime import datetime, timezone
from pathlib import Path

from jinja2 import StrictUndefined
from jinja2.nativetypes import NativeEnvironment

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


controls = read("view-settings.yaml")
assert controls["blueprint"]["input"]["view_device"]["selector"] == selector
fields = controls["fields"]
choices = {item["value"] for item in fields["setting"]["selector"]["select"]["options"]}
audio = {"media", "alarm", "notification", "system", "ring", "call", "dtmf", "assistant", "accessibility"}
display = {"screen_on", "screen_off", "screensaver"}
switches = {"awake_on": ("keep_awake", 1), "awake_off": ("keep_awake", 0),
            "recovery_on": ("browser_recovery", 1), "recovery_off": ("browser_recovery", 0)}
assert choices == audio | display | switches.keys() | {"brightness", "saver_minutes", "find_phone", "stop_ring"}
clock = datetime(2026, 1, 1, tzinfo=timezone.utc)
env = NativeEnvironment(undefined=StrictUndefined)
env.globals.update(now=lambda: clock, as_timestamp=datetime.timestamp)


def render(setting, **args):
    values = {"setting": setting, **args}

    def evaluate(expression):
        return env.from_string(expression.strip()).render(**values)

    variables, branches = controls["sequence"]
    for name, expression in variables["variables"].items():
        values[name] = evaluate(expression)
    for branch in branches["choose"]:
        if not evaluate(branch["conditions"]):
            continue
        item, = branch["sequence"]
        assert item["device_id"] == ("input", "view_device")
        assert item["domain"] == "mobile_app" and item["type"] == "notify"
        message = evaluate(item["message"])
        if message != "view_maintenance":
            assert "data" not in item
            return message, {}
        data = {key: evaluate(value) for key, value in item["data"].items()}
        assert data.pop("request_id") == "view_20260101000000000000"
        assert data.pop("issued_at") == int(clock.timestamp())
        return data.pop("command"), data
    assert branches["default"][0]["error"] is True
    return None


for channel in audio:
    assert render(channel, level=40) == ("volume", {"value": 40, "channel": channel})
for control in display:
    assert render(control) == (control, {})
for control, (command, flag) in switches.items():
    assert render(control) == (command, {"value": flag})
for delay in (0, 1, 2, 5, 10, 15, 30, 60):
    assert render("saver_minutes", level=delay) == ("saver_minutes", {"value": delay})
for level in (0, 1, 100):
    assert render("brightness", level=level) == ("brightness", {"value": level})
assert render("find_phone") == ("view_find_phone", {})
assert render("stop_ring") == ("view_stop_ring", {})
assert render("saver_minutes", level=3) is None
assert render("reboot", level=100) is None
for choice in ("media", "brightness", "saver_minutes"):
    assert render(choice) is None
    for invalid in (-1, 101, True, 1.5, "1", None):
        assert render(choice, level=invalid) is None

for row in read("device-controls.yaml")["cards"]:
    for button in row["cards"]:
        tap = button["tap_action"]
        assert tap["action"] == "perform-action" and tap["perform_action"] == "script.view_tablet"
        assert render(**tap["data"]) is not None
        if tap["data"]["setting"] in {"find_phone", "alarm"}:
            assert tap["confirmation"]["text"]
print("All 20 device settings, invalid input handling and dashboard examples agree")
