"""Exercise View's document-start script with a local Home Assistant router."""

import os
from pathlib import Path

from playwright.sync_api import sync_playwright


SCRIPT = Path(__file__).resolve().parents[2] / "main/res/raw/portal_return.js"
PORTAL = "/smartqasa-portal"
OVERVIEW = "/home/overview"


def check(page):
    page.route("**/*", lambda r: r.fulfill(content_type="text/html", body="<home-assistant></home-assistant>"))
    page.clock.install()
    page.add_init_script(path=SCRIPT)

    def load(path="/"):
        page.goto("https://home.example.test" + path)
        page.evaluate("""() => {
          window.route = path => history.replaceState(history.state, "", path);
          window.signal = detail => dispatchEvent(new CustomEvent("connection-status", {detail}));
          window.changes = 0;
          addEventListener("location-changed", () => changes++);
          window.panel = {component_name: "custom", url_path: "smartqasa-portal",
            config: {_panel_custom: {name: "smartqasa-portal"}}};
          window.hass = document.querySelector("home-assistant").hass = {
            user: {id: "tablet"}, connected: true, connection: {connected: true},
            config: {state: "RUNNING"}, panels: {}, userData: {},
            systemData: {default_panel: "smartqasa-portal"},
            auth: {external: {config: {smartqasaView: true, smartqasaViewKiosk: true}}}
          };
          history.replaceState({id: 9}, "", location.href);
        }""")

    def expect(path, changes):
        page.clock.run_for(1100)
        assert page.url == "https://home.example.test" + path, page.url
        assert page.evaluate("[changes,history.state.id]") == [changes, 9]

    # The default settings and panel list can arrive in either order.
    load()
    page.evaluate("route('/home/overview'); hass.userData = undefined")
    expect(OVERVIEW, 0)
    page.evaluate("hass.panels[panel.url_path] = panel")
    expect(OVERVIEW, 0)
    page.evaluate("hass.userData = {}")
    expect(PORTAL, 1)
    page.evaluate("route('/home/overview')")
    expect(OVERVIEW, 1)

    # A reconnect can be faster than the native WebView watchdog. 'connected'
    # fires while the old Portal element still appears ready.
    saved = PORTAL + "/veranda?tab=lights#scene"
    load(saved)
    page.evaluate("""hass.panels[panel.url_path] = panel;
      window.smartqasaPortalSaverV1 = {status: () => ({connected:true})}""")
    page.clock.run_for(5000)
    page.evaluate("""signal('disconnected'); signal('connected');
      route('/home/overview'); hass.config.state = 'STARTING'""")
    expect(OVERVIEW, 0)
    page.evaluate("hass.config.state = 'RUNNING'")
    expect(saved, 1)

    for case in ["custom", "personal", "phone", "wrong", "private", "input", "signout", "timeout"]:
        load("/lovelace/music" if case == "custom" else "/")
        page.evaluate("route('/home/overview')")
        if case == "personal":
            page.evaluate("hass.userData.default_panel = 'home'")
        elif case == "phone":
            page.evaluate("hass.auth.external.config.smartqasaViewKiosk = false")
        elif case == "wrong":
            page.evaluate("panel.config._panel_custom.name = 'unrelated'")
        elif case == "private":
            page.evaluate("panel.require_admin = true")
        elif case == "input":
            page.mouse.click(25, 25)
        elif case == "signout":
            page.evaluate("signal('auth-invalid')")
        elif case == "timeout":
            page.clock.run_for(92000)
        page.evaluate("hass.panels[panel.url_path] = panel")
        expect(OVERVIEW, 0)


if __name__ == "__main__":
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(executable_path=os.getenv("CHROME"))
        try:
            check(browser.new_page())
            print("Portal return checks passed")
        finally:
            browser.close()
