"""Run with Python and Playwright Chromium. All pages and responses are local fixtures."""

import os
from pathlib import Path
import re

from playwright.sync_api import sync_playwright


SOURCE = Path(__file__).resolve().parents[2] / "main/kotlin/com/smartqasa/view/mobile/DashboardCapture.kt"
FIXTURE = """() => {
  delete document.visibilityState;
  document.body.innerHTML = '<home-assistant></home-assistant>';
  history.replaceState({}, '', '/smartqasa-portal');
  const host = document.querySelector('home-assistant');
  const panel = document.createElement('smartqasa-portal');
  host.attachShadow({mode:'open'}).append(panel);
  const body = panel.attachShadow({mode:'open'});
  body.innerHTML = '<h1>Kitchen</h1>';
  panel.style.display = 'block';
  panel.panel = {url_path: 'smartqasa-portal'};
  const config = {smartqasaView:true, smartqasaViewKiosk:true};
  host.hass = {connected:true, user:{id:'tablet'}, connection:{connected:true},
               auth:{external:{config}}};
  panel.hass = {...host.hass};
  const state = {version:1, connected:true, supported:true, active:false};
  window.smartqasaPortalSaverV1 = {status: () => state};
  window.fixture = {host, panel, body, state, config};
}"""


def check(page):
    # Use the exact expression passed to WebView, including the complete shadow-root traversal.
    source = SOURCE.read_text(encoding="utf-8")
    script = re.search(r'const val CHECK = """(.*?)"""', source, re.S).group(1)
    page.route("**/*", lambda route: route.fulfill(content_type="text/html", body="<!doctype html><body>"))
    page.goto("https://home.example.test/smartqasa-portal")

    def probe(change="", expected=False, label=""):
        page.evaluate(FIXTURE)
        page.evaluate("() => {const {host,panel,body,state,config} = window.fixture; " + change + "}")
        actual = page.evaluate(script)
        assert actual is expected, (label or change, actual, expected)

    probe(expected=True, label="Pro")
    probe("state.supported = false", True, "Community")
    probe("history.replaceState({}, '', '/smartqasa-portal/kitchen?test=1#lights')", True)
    for change in (
        "history.replaceState({}, '', '/smartqasa-portal-extra')",
        "history.replaceState({}, '', '/another/smartqasa-portal')",
        "Object.defineProperty(document, 'visibilityState', {value:'hidden', configurable:true})",
        "host.hass.user = null",
        "host.hass.connected = false",
        "host.hass.connection.connected = false",
        "config.smartqasaView = false",
        "config.smartqasaViewKiosk = false",
        "state.version = 2",
        "state.connected = false",
        "state.active = true",
        "delete state.active",
        "delete window.smartqasaPortalSaverV1",
        "window.smartqasaPortalSaverV1.status = () => { throw Error('offline') }",
        "panel.style.visibility = 'hidden'",
        "panel.remove()",
        "panel.panel.url_path = 'other'",
        "panel.hass.connection = {}",
        "panel.hass.user = {id:'other'}",
        "host.shadowRoot.innerHTML = '<hui-root>stale</hui-root>'",
    ):
        probe(change)
    for markup in (
        "<dialog open>PIN</dialog>", "<div role=dialog>Settings</div>", "<div role=menu>Options</div>",
        "<ha-drawer open>Sidebar</ha-drawer>", "<input type=password>", "<textarea></textarea>",
        "<iframe></iframe>", "<span contenteditable=true>Private</span>",
    ):
        probe(f"body.innerHTML = '{markup}'")
    probe("body.innerHTML = '<input type=range><input type=checkbox>'", True)
    stock = "host.shadowRoot.innerHTML = '<hui-root>Home</hui-root>'; delete host.hass.auth;"
    probe(stock + "history.replaceState({}, '', '/lovelace/home')", True)
    probe(stock + "history.replaceState({}, '', '/profile/security')")
    page.evaluate("document.body.innerHTML = '<iframe src=/smartqasa-portal></iframe>'")
    child = page.frames[-1]
    child.wait_for_url("https://home.example.test/smartqasa-portal")
    child.evaluate(FIXTURE)
    assert child.evaluate(script) is False


if __name__ == "__main__":
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(executable_path=os.getenv("CHROME"))
        try:
            check(browser.new_page())
            print("Dashboard capture renderer checks passed")
        finally:
            browser.close()
