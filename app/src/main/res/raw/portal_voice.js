// Installed at document start on the configured Home Assistant origin only.
(() => {
    let tap, turn;
    function context(panel) {
        if (window !== window.top || document.visibilityState !== "visible" ||
            location.pathname.split("/")[1] !== "smartqasa-dash") return;
        const hass = document.querySelector("home-assistant")?.hass;
        const app = hass?.auth?.external?.config;
        if (!panel?.isConnected || panel.panel?.url_path !== "smartqasa-dash" ||
            !hass?.user?.id || hass.connected !== true || hass.connection?.connected !== true ||
            panel.hass?.connection !== hass.connection || panel.hass?.user?.id !== hass.user.id ||
            app?.smartqasaView !== true || app.smartqasaPortalVoice !== true) return;
        try {
            const status = window.smartqasaDashSaverV1?.status?.();
            if (status?.version === 1 && status.connected === true && status.active === false)
                return hass.user.id;
        } catch (_) {}
    }
    addEventListener("click", e => {
        tap = undefined;
        if (!e.isTrusted) return;
        const path = e.composedPath();
        if (!path.some(node => node.localName === "button" &&
            node.hasAttribute("data-portal-voice-start") && !node.disabled)) return;
        const panel = path.find(node => node.localName === "smartqasa-dash");
        const user = context(panel);
        if (user) tap = {user, panel, url: location.href, time: performance.now()};
    }, true);
    const reset = () => { tap = turn = undefined; };
    addEventListener("pagehide", reset);
    // A transient Android mic prompt can hide this document before recording starts.
    // The Activity closes the turn on actual backgrounding. Never reuse an unspent tap.
    addEventListener("visibilitychange", () => { if (document.hidden) tap = undefined; });
    const current = id => Boolean(turn && turn.id === id &&
        turn.url === location.href && turn.user === context(turn.panel));

    // No microphone or other native methods are exposed to the page.
    Object.defineProperty(window, "__viewPortalVoiceCheck", {value: (id, start) => {
        if (!start) return current(id);
        const proof = tap;
        tap = undefined;
        if (!proof || performance.now() - proof.time > 1200 || proof.url !== location.href ||
            proof.user !== context(proof.panel)) return false;
        turn = {id, user: proof.user, panel: proof.panel, url: proof.url};
        return true;
    }});
    return detail => {
        if (!current(detail.id)) return;
        if (detail.state === "ended" || detail.state === "error") turn = undefined;
        window.dispatchEvent(new CustomEvent("smartqasa-portal-voice-v1", {detail}));
    };
})()
