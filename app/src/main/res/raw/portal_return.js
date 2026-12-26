// Home Assistant can route to Overview before it receives the custom panels.
// This runs at document start on the configured tablet origin, before HA routes.
(() => {
  if (window !== window.top) return;
  const portal = "smartqasa-portal";
  const onPortal = () => location.pathname.split("/")[1] === portal;
  const fallback = () => /^\/(?:home(?:\/overview)?|lovelace(?:\/(?:0|default_view))?)?\/?$/.test(location.pathname);
  const portalPath = () => location.pathname + location.search + location.hash;
  let pending, timer;

  function cancel() {
    clearTimeout(timer);
    pending = undefined;
  }

  function check() {
    clearTimeout(timer);
    if (!pending) return;
    if (performance.now() >= pending.until || (!onPortal() && !fallback())) return cancel();
    const hass = document.querySelector("home-assistant")?.hass;
    const app = hass?.auth?.external?.config;
    const panel = hass?.panels?.[portal];
    if (!pending.disconnected && hass?.user?.id && hass.connected === true && hass.connection?.connected === true &&
        hass.config?.state === "RUNNING" && app?.smartqasaView === true &&
        app.smartqasaViewKiosk === true && panel?.component_name === "custom" &&
        panel.url_path === portal && panel.config?._panel_custom?.name === portal &&
        (!panel.require_admin || hass.user.is_admin)) {
      if (pending.user && pending.user !== hass.user.id) return cancel();
      if (onPortal()) {
        // HA fires "connected" before refreshing its panel map. The old
        // Portal node can still be present until the router settles.
        if (window.smartqasaPortalSaverV1?.status?.()?.connected) {
          pending.visibleSince ??= performance.now();
          if (performance.now() - pending.visibleSince >= 3000) return cancel();
        }
      } else {
        // A root launch follows HA's actual preference, including personal
        // overrides. Wait for both subscriptions instead of guessing at boot.
        const preferred = hass.userData?.default_panel || hass.systemData?.default_panel;
        if (pending.path || (hass.userData && hass.systemData && preferred === portal)) {
          const path = pending.path || "/" + portal;
          cancel();
          // Notify the HA router exactly once, without reloading the document
          // or leaving a stray Overview entry in Android's Back history.
          history.replaceState(history.state, "", path);
          dispatchEvent(new CustomEvent("location-changed", {detail: {replace: true}}));
          return;
        }
        if (hass.userData && hass.systemData && preferred && preferred !== portal) return cancel();
      }
    }
    timer = setTimeout(check, 500);
  }

  function arm(disconnected = false) {
    cancel();
    pending = {
      disconnected,
      path: onPortal() ? portalPath() : undefined,
      user: document.querySelector("home-assistant")?.hass?.user?.id,
      until: performance.now() + 90000
    };
    timer = setTimeout(check, 500);
  }

  if (onPortal() || location.pathname === "/") arm();
  addEventListener("connection-status", event => {
    if (event.detail === "auth-invalid") cancel();
    if (event.detail === "disconnected" && (onPortal() || fallback())) arm(true);
    if (event.detail === "connected" && pending) {
      pending.disconnected = false;
      check();
    }
  });
  addEventListener("location-changed", () => {
    if (pending && !onPortal() && !fallback()) cancel();
  });
  // Never pull someone out of a page they chose during recovery.
  for (const type of ["pointerdown", "keydown", "click"]) {
    addEventListener(type, e => { if (e.isTrusted) cancel(); }, true);
  }
  addEventListener("popstate", cancel);
  addEventListener("pagehide", cancel);
})();
