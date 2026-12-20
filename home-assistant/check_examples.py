"""Offline checks for the optional Home Assistant examples. Requires PyYAML and Jinja2."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re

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

updates = read("view-updates.yaml")
assert updates["blueprint"]["input"]["view_device"]["selector"] == selector
allowed = {"check_update", "update_view", "channel_stable", "channel_beta", "overnight_on", "overnight_off"}
assert {o["value"] for o in updates["fields"]["command"]["selector"]["select"]["options"]} == allowed
guard, action = updates["sequence"]
assert action["domain"] == "mobile_app" and action["type"] == "notify"
assert action["device_id"] == ("input", "view_device") and action["message"] == "view_maintenance"
invalid = env.from_string(guard["if"][0]["value_template"])
assert invalid.render() and invalid.render(command="install_url") and guard["then"][0]["error"]
for command in allowed:
    assert not invalid.render(command=command)
    data = {k: env.from_string(v).render(command=command) for k, v in action["data"].items()}
    assert data == {"command": command, "issued_at": int(clock.timestamp()),
                    "request_id": "view_20260101000000000000"}

fleet = read("view-fleet.yaml")
devices = fleet["blueprint"]["input"]["tablets"]["selector"]["entity"]
assert devices["multiple"] and devices["filter"] == [{"domain": "script"}]
loop = fleet["sequence"][0]["repeat"]
assert loop["for_each"] == ("input", "tablets")
invoke, pause = loop["sequence"]
assert invoke["action"] == "script.turn_on" and invoke["continue_on_error"]
assert invoke["data"]["variables"] == {"command": "update_view"} and pause["delay"]["seconds"] > 0
for script_id in ("script.hall", "script.kitchen"):
    assert env.from_string(invoke["target"]["entity_id"]).render(repeat={"item": script_id}) == script_id
entities, row = read("update-buttons.yaml")["cards"]
assert len(entities["entities"]) == 8
check, one, group = [button["tap_action"] for button in row["cards"]]
assert check["data"]["command"] == "check_update" and one["data"]["command"] == "update_view"
assert one["confirmation"] and group["confirmation"] and group["perform_action"] == "script.view_all_tablets"
print("Six View update actions, tablet selection, fleet requests and dashboard buttons agree")

index = json.loads((Path(__file__).resolve().parents[1] / "updates/channels.json").read_text(encoding="utf-8"))
assert set(index) == {"schema", "stable", "beta"} and index["schema"] == 1
codes = set()
version = r"(?:0|[1-9][0-9]{0,5})"
for channel in ("stable", "beta"):
    item = index[channel]
    if item is None:
        continue
    assert set(item) == {"name", "code", "bytes", "sha256"}
    suffix = r"-beta\.[1-9][0-9]{0,5}" if channel == "beta" else ""
    assert re.fullmatch(r"\.".join([version] * 3) + suffix, item["name"])
    assert type(item["code"]) is int and 0 < item["code"] <= 2_100_000_000
    assert item["code"] not in codes
    codes.add(item["code"])
    assert type(item["bytes"]) is int and 0 < item["bytes"] <= 104_857_600
    assert re.fullmatch("[0-9a-f]{64}", item["sha256"])
print("Release channel names, version codes, size and digest format verified")
