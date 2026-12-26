"""Exercise the production Portal document-start script with a synthetic local WebRTC peer."""

import os
from pathlib import Path
import re

from playwright.sync_api import sync_playwright

MAIN = Path(__file__).resolve().parents[2] / "main"
FIXTURE = """() => {
  const host = document.querySelector('home-assistant');
  const panel = document.createElement('smartqasa-portal');
  host.attachShadow({mode:'open'}).append(panel);
  const body = panel.attachShadow({mode:'open'});
  body.innerHTML = '<button>Talk</button>';
  const button = body.querySelector('button');
  panel.style.display = 'block';
  const config = {smartqasaView:true, smartqasaViewKiosk:true,
    smartqasaViewCamera:true, smartqasaViewCameraTalk:true};
  host.hass = {connected:true,user:{id:'tablet'},connection:{connected:true},auth:{external:{config}}};
  panel.hass = {...host.hass};
  panel.panel = {url_path:'smartqasa-portal'};
  const state = {version:1, connected:true, supported:true, active:false};
  window.smartqasaPortalSaverV1 = {status: () => state};
  window.events = [];
  window.details = {request_id:'a'.repeat(32),camera:'camera.front_doorbell',duration:30,
    wake:true, fullscreen:false, lock:'lock.front_door_lock'};
  addEventListener('smartqasa-view-camera-v1', e => {
    events.push(e.detail);
    button.dataset.portalCameraTalk = e.detail.request_id;
  });
  window.show = (changes={}, age=0) =>
    __viewPortalCameraPopup({...details,...changes}, Math.floor(Date.now()/1000) - age);
  button.onclick = () => {
    const detail = events.at(-1);
    smartqasaViewCameraTalkV1.start(detail.request_id, detail.camera).then(track => {
      window.track = track;
      track.onended = () => window.ended = true;
    }, () => window.failed = true);
  };
  window.fixture = {host, panel, body, state, config, button};
}"""


def check(page, url):
    source = (MAIN / "kotlin/com/smartqasa/view/connection/FrontendAuth.kt").read_text(encoding="utf-8")
    script = re.search(r'private fun script\(.*?\) = """(.*?)"""', source, re.S).group(1)
    for name, file in (("voice", "portal_voice"), ("sidebar", "view_settings"), ("camera", "portal_camera")):
        script = script.replace("$" + name, (MAIN / f"res/raw/{file}.js").read_text(encoding="utf-8").strip())
    page.route("**/*", lambda route: route.fulfill(content_type="text/html",
        body="<!doctype html><meta name=viewport content='width=device-width'><home-assistant></home-assistant>"))
    page.add_init_script("""
        window.messages = [];
        window.externalAppV2 = {postMessage: raw => messages.push(JSON.parse(raw).payload)};
    """ + script)

    def load():
        page.goto(url)
        page.evaluate(FIXTURE)

    for change in (
        "state.version = 2", "state.connected = false", "config.smartqasaViewKiosk = false",
        "config.smartqasaViewCamera = false", "config.smartqasaView = false", "host.hass.user = null",
        "host.hass.connection.connected = false", "host.hass.connected = false", "panel.remove()",
        "panel.hass.connection = {}", "panel.hass.user = {id:'other'}", "panel.style.display='none'",
        "history.pushState({},'', '/smartqasa-portal-foreign')", "panel.panel.url_path = 'other'",
        "window.smartqasaPortalSaverV1.status = () => {throw Error('offline')}",
        "Object.defineProperty(document, 'visibilityState', {value:'hidden'})",
    ):
        load()
        page.evaluate("() => {const {host,panel,config,state} = fixture;" + change + "}")
        assert not page.evaluate("show()"), change
        assert page.evaluate("events.length + messages.length") == 0
    load()
    assert not page.evaluate("show({},31)")
    assert not page.evaluate("show({},-10)")
    assert not page.evaluate("fixture.state.active = true; show({wake:false})")
    page.evaluate("addEventListener('smartqasa-view-camera-v1', e => e.preventDefault(), {once:true})")
    assert page.evaluate("show()") == "opened"
    assert page.evaluate("events[0].lock") == "lock.front_door_lock"
    page.evaluate("fixture.state.active = false; fixture.button.click()")
    assert not page.evaluate("messages.length")
    page.evaluate("fixture.config.smartqasaViewCameraTalk = false")
    page.get_by_text("Talk").tap()
    assert not page.evaluate("messages.length")
    page.evaluate("fixture.config.smartqasaViewCameraTalk = true")
    page.get_by_text("Talk").tap()
    assert page.evaluate("messages[0].action") == "start"
    assert not page.evaluate("__viewPortalCameraCheck({...messages[0],token:'unknown'},true)")
    assert page.evaluate("__viewPortalCameraCheck(messages[0],true)")
    assert not page.evaluate("__viewPortalCameraCheck(messages[0],true)")
    # Silence from a simulated microphone. This test never reads a physical input.
    page.evaluate("""() => {
      window.reply = (message) => externalAppV2.onmessage({data:JSON.stringify({portalCamera:message})});
      reply({token:messages[0].token, pcm:btoa(String.fromCharCode(0).repeat(1280))});
    }""")
    page.wait_for_function("window.track?.readyState === 'live'")
    assert page.evaluate("track.kind") == "audio"
    assert page.evaluate("""async () => {
      const peer = new RTCPeerConnection({iceServers:[]});
      peer.addTrack(track);
      const offer = await peer.createOffer();
      peer.close();
      return offer.sdp.includes('m=audio');
    }""")
    assert page.evaluate("show({request_id:'b'.repeat(32)})") is True
    assert page.evaluate("__viewPortalCameraCheck(messages[0],false)")
    page.evaluate("smartqasaViewCameraTalkV1.stop(details.request_id)")
    assert page.evaluate("ended && track.readyState === 'ended' && messages[1].action === 'stop'")
    page.get_by_text("Talk").tap()
    assert page.evaluate("messages[2].id === 'b'.repeat(32) && __viewPortalCameraCheck(messages[2],true)")
    page.evaluate("reply({token:messages[0].token})")
    assert page.evaluate("__viewPortalCameraCheck(messages[2],false)")
    page.evaluate("fixture.host.hass.user = {id:'changed'}")
    assert not page.evaluate("__viewPortalCameraCheck(messages[2],false)")
    # Real popup events restart the configured interval. Hover, the modal backdrop
    # and synthetic input neither prove activity nor keep the popup alive.
    load()
    page.evaluate("""() => {
      window.now = 0;
      performance.now = () => window.now;
      const {body,button} = fixture;
      fixture.panel.style.height = "100vh";
      const dialog = document.createElement('dialog');
      dialog.className = 'camera-alert';
      dialog.dataset.portalCameraId = details.request_id;
      dialog.style.cssText = 'width:360px;height:150px';
      dialog.append(button);
      button.insertAdjacentHTML('afterend','<button>Listen</button>');
      body.append(dialog);
      dialog.showModal();
      show({duration:5});
    }""")
    page.mouse.move(2, 2)
    page.mouse.click(2, 2)
    page.get_by_text("Listen").hover()
    page.evaluate("fixture.body.querySelector('dialog').dispatchEvent(new PointerEvent('pointerdown'))")
    assert not page.evaluate("messages.length")
    page.evaluate("window.now = 4000")
    page.get_by_text("Listen").tap()
    assert page.evaluate("messages.length === 1 && messages[0].action === 'touch'")
    assert not page.evaluate("__viewPortalCameraTouch({...messages[0],token:'fake'})")
    assert page.evaluate("__viewPortalCameraTouch(messages[0])")
    assert not page.evaluate("__viewPortalCameraTouch(messages[0])")
    page.evaluate("window.now = 6500")
    page.get_by_text("Talk").tap()
    assert page.evaluate("messages.at(-1).action === 'start' && __viewPortalCameraCheck(messages.at(-1),true)")
    page.evaluate("window.now = 11501")
    assert not page.evaluate("__viewPortalCameraCheck(messages.at(-1),false)")
    count = page.evaluate("messages.length")
    page.get_by_text("Listen").tap()
    assert page.evaluate("messages.length") == count
    load()
    page.evaluate("document.body.innerHTML = '<iframe src=/smartqasa-portal></iframe>'")
    page.frames[-1].wait_for_load_state()
    assert page.frames[-1].evaluate("typeof window.smartqasaViewCameraTalkV1") == "undefined"


if __name__ == "__main__":
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(executable_path=os.getenv("CHROME"))
        try:
            for origin in ("https://fixture.invalid", "http://192.168.1.7:8123"):
                check(browser.new_page(has_touch=True), origin + "/smartqasa-portal/kitchen")
                print("Portal camera, gesture and WebRTC checks passed", origin)
        finally:
            browser.close()
