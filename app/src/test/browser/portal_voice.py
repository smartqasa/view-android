"""Exercise the View document-start script in Chromium on a synthetic Portal only."""

import os
from pathlib import Path
import re

from playwright.sync_api import sync_playwright


MAIN = Path(__file__).resolve().parents[2] / "main"
URL = "https://fixture.invalid/smartqasa-portal/kitchen"
TOKEN = "a012" * 8
FIXTURE = """() => {
  const host = document.querySelector('home-assistant');
  const panel = document.createElement('smartqasa-portal');
  host.attachShadow({mode:'open'}).append(panel);
  const body = panel.attachShadow({mode:'open'});
  body.innerHTML = '<button data-portal-voice-start><span>Talk</span></button><button>Other</button>';
  const config = {smartqasaView:true, smartqasaPortalVoice:true};
  host.hass = {connected:true, user:{id:'first'}, connection:{connected:true}, auth:{external:{config}}};
  panel.hass = {...host.hass};
  panel.panel = {url_path:'smartqasa-portal'};
  const state = {version:1, connected:true, supported:true, active:false};
  window.smartqasaPortalSaverV1 = {status: () => state};
  window.events = [];
  addEventListener('smartqasa-portal-voice-v1', e => window.events.push(e.detail));
  window.fixture = {host, panel, body, state, config};
}"""


def check(page):
    source = (MAIN / "kotlin/com/smartqasa/view/connection/FrontendAuth.kt").read_text(encoding="utf-8")
    bridge = re.search(r'private fun script\(.*?\) = """(.*?)"""', source, re.S).group(1)
    for name, file in (("voice", "portal_voice"), ("sidebar", "view_settings"), ("camera", "portal_camera")):
        bridge = bridge.replace("$" + name, (MAIN / f"res/raw/{file}.js").read_text(encoding="utf-8").strip())
    page.route("**/*", lambda route: route.fulfill(content_type="text/html", body=(
        "<!doctype html><meta name=viewport content='width=device-width'><home-assistant></home-assistant>"
        "<button data-portal-voice-start>Outside</button>"
    )))
    page.add_init_script("window.externalAppV2 = {};\n" + bridge)

    def load():
        page.goto(URL)
        page.evaluate(FIXTURE)

    def proof(start=True, follow_up=False):
        return page.evaluate("args => window.__viewPortalVoiceCheck(...args)", [TOKEN, start, follow_up])

    def reply(state, token=TOKEN):
        page.evaluate("""detail => window.externalAppV2.onmessage({
            data: JSON.stringify({portalVoice:detail})})""", {"id": token, "state": state})

    def tap():
        page.get_by_text("Talk", exact=True).tap()

    load()
    assert not proof()
    page.evaluate("fixture.body.querySelector('button').click()")
    assert not proof()
    for label in ("Other", "Outside"):
        page.get_by_text(label, exact=True).tap()
        assert not proof()
    for kiosk in (False, True):
        page.evaluate("k => fixture.config.smartqasaViewKiosk = k", kiosk)
        tap()
        assert proof()
        assert not proof()
        assert proof(False)
        reply("transcript", "b" * 32)
        reply("listening")
        reply("ended")
        reply("transcript")
        assert not proof(False)
    assert page.evaluate("events.map(e => e.state)") == ["listening", "ended"] * 2

    load()
    tap()
    assert not proof(follow_up=True)
    page.evaluate("fixture.config.smartqasaPortalVoiceFollowUp = true")
    assert not proof(follow_up=True)
    tap()
    assert proof(follow_up=True)
    states = ["listening", "processing", "transcript", "follow_up", "listening", "speech", "ended"]
    for state in states:
        assert proof(False)
        reply(state)
    assert page.evaluate("events.map(e => e.state)") == states
    assert not proof(False)

    for change in (
        "host.hass.user = null",
        "host.hass.connection.connected = false",
        "host.hass.connected = false",
        "panel.hass.user = {id:'someone else'}",
        "panel.hass.connection = {connected:true}",
        "panel.hass.connection = host.hass.connection = {connected:true}",
        "panel.remove()",
        "config.smartqasaPortalVoice = false",
        "config.smartqasaPortalVoiceFollowUp = false",
        "state.active = true",
        "delete state.active",
        "state.connected = false",
        "history.replaceState({}, '', '/smartqasa-portal-other')",
        "history.replaceState({}, '', '/smartqasa-portal/living')",
        "Object.defineProperty(document, 'visibilityState', {value:'hidden'})",
    ):
        load()
        page.evaluate("fixture.config.smartqasaPortalVoiceFollowUp = true")
        tap()
        assert proof(follow_up=True)
        page.evaluate("() => {const {host,panel,state,config} = fixture; " + change + "}")
        assert not proof(False), change
        reply("transcript")
        assert page.evaluate("events.length") == 0, change


if __name__ == "__main__":
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(executable_path=os.getenv("CHROME"))
        try:
            check(browser.new_page(has_touch=True))
            print("Portal voice renderer checks passed")
        finally:
            browser.close()
