// Called by View in the main frame. Never expose a native method or persist the reading.
function (origin, percent, plugged) {
  if (window !== window.top || location.origin !== origin) return;
  const event = "smartqasa-view-power-v1";
  const clear = () => {
    if (window.smartqasaViewPowerV1 == null) return;
    window.smartqasaViewPowerV1 = null;
    window.dispatchEvent(new Event(event));
  };
  const onDash = () => location.pathname.split("/")[1] === "smartqasa-dash";
  const hass = document.querySelector("home-assistant")?.hass;
  const app = hass?.auth?.external?.config;
  if (percent == null || !onDash() || document.visibilityState !== "visible" ||
      !hass?.user || !hass.connected || hass.connection?.connected === false ||
      app?.smartqasaView !== true || app.smartqasaViewKiosk !== true) return clear();
  try {
    const state = window.smartqasaDashSaverV1?.status?.();
    if (state?.version !== 1 || state.connected !== true) return clear();
  } catch (_) {
    return clear();
  }
  const prior = window.smartqasaViewPowerV1;
  if (prior?.percent === percent && prior.plugged === plugged) return;
  if (prior == null) {
    // Android re-publishes when the signed-in panel is ready again. Detach
    // listeners on every withdrawal, including SPA navigation and page freeze.
    const listeners = new AbortController();
    const options = { signal: listeners.signal };
    const route = () => { if (!onDash()) clear(); };
    window.addEventListener("pagehide", clear, options);
    document.addEventListener("visibilitychange", () => {
      if (document.visibilityState !== "visible") clear();
    }, options);
    window.addEventListener("location-changed", route, options);
    window.addEventListener("popstate", route, options);
    window.navigation?.addEventListener("currententrychange", route, options);
    hass.connection?.addEventListener?.("disconnected", clear);
    window.addEventListener(event, () => {
      if (window.smartqasaViewPowerV1 != null) return;
      listeners.abort();
      hass.connection?.removeEventListener?.("disconnected", clear);
    }, options);
  }
  window.smartqasaViewPowerV1 = Object.freeze({ percent, plugged });
  window.dispatchEvent(new Event(event));
}
