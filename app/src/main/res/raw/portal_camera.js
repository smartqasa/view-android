// Document-start closure on the approved tablet home only. No WebView microphone grant,
// URL handler, native service call, ambient audio events or persistent audio storage.
(() => {
    let popup, tap, call, touch;
    const bridge = window.externalAppV2;
    const visible = el => {
        const rect = el?.getBoundingClientRect();
        return el?.isConnected && rect?.width > 0 && rect.height > 0 && rect.bottom > 0 &&
            rect.right > 0 && rect.top < innerHeight && rect.left < innerWidth &&
            getComputedStyle(el).visibility === "visible";
    };
    function panelIn(root) {
        if (!root) return;
        const panel = root.querySelector("smartqasa-portal");
        if (panel) return panel;
        for (const node of root.querySelectorAll("*")) {
            if (!node.shadowRoot) continue;
            const nested = panelIn(node.shadowRoot);
            if (nested) return nested;
        }
    }
    function trusted(proof, talking) {
        if (!proof || window !== window.top || document.visibilityState !== "visible" ||
            location.href !== proof.url || location.pathname.split("/")[1] !== "smartqasa-portal" ||
            performance.now() >= proof.expires) return false;
        const hass = document.querySelector("home-assistant")?.hass;
        const config = hass?.auth?.external?.config;
        const panel = proof.panel;
        if (!hass?.user?.id || hass.user.id !== proof.user || hass.connected !== true ||
            hass.connection?.connected !== true || hass.connection !== proof.connection ||
            panel?.panel?.url_path !== "smartqasa-portal" || panel.hass?.connection !== hass.connection ||
            panel.hass?.user?.id !== hass.user.id || !visible(panel) ||
            config?.smartqasaView !== true || config.smartqasaViewKiosk !== true ||
            config.smartqasaViewCamera !== true || (talking && config.smartqasaViewCameraTalk !== true))
            return false;
        try {
            const state = window.smartqasaPortalSaverV1?.status?.();
            return state?.version === 1 && state.connected === true &&
                (state.active === false || (!talking && proof.wake && state.active === true));
        } catch (_) { return false; }
    }
    function post(session, action) {
        const {id, camera, token} = session;
        bridge.postMessage(JSON.stringify({type:"portalCameraTalk", payload:{id, camera, token, action}}));
    }
    function end(session, notify = true) {
        if (!session || call !== session) return;
        call = undefined;
        clearTimeout(session.timeout);
        if (notify) try { post(session, "stop"); } catch (_) {}
        session.track.stop();
        session.track.dispatchEvent(new Event("ended"));
        session.audio.close().catch(() => {});
        session.reject(new Error("Talk unavailable"));
    }
    const reset = () => { tap = touch = popup = undefined; end(call); };
    addEventListener("pagehide", reset);
    addEventListener("popstate", reset);
    document.addEventListener("visibilitychange", () => {
        tap = touch = undefined;
        if (document.hidden && call?.started) end(call);
    });
    Object.defineProperty(window, "__viewPortalCameraPopup", {value: (detail, issued) => {
        const age = Math.floor(Date.now() / 1000) - issued;
        if (!Number.isInteger(issued) || age > 30 || age < -2 || window !== window.top) return false;
        const host = document.querySelector("home-assistant");
        const panel = panelIn(host?.shadowRoot);
        const next = {panel, url:location.href, user:host?.hass?.user?.id, connection:host?.hass?.connection,
            camera:detail.camera, wake:detail.wake, id:detail.request_id,
            duration:detail.duration * 1000, expires:performance.now() + detail.duration * 1000};
        if (!trusted(next, false)) return false;
        if (!popup || !trusted(popup, false) || popup.panel !== panel || popup.camera !== next.camera) reset();
        touch = tap = undefined;
        popup = next;
        // Only a newly opened alert is acknowledged synchronously by Portal.
        // A renewed alert updates the request ID without ringing again.
        const event = new CustomEvent("smartqasa-view-camera-v1", {detail:Object.freeze(detail), cancelable:true});
        return window.dispatchEvent(event) ? true : "opened";
    }});
    const nonce = () => Array.from(crypto.getRandomValues(new Uint8Array(16)),
        byte => byte.toString(16).padStart(2, "0")).join("");
    // Only a real interaction in the current Portal popup restarts its configured
    // interval. Never use a timer, audio activity, a bridge message or hover to do so.
    function interacted(event) {
        if (!popup || !event.isTrusted || (event.type === "pointermove" && !event.buttons)) return;
        const path = event.composedPath();
        const dialog = path.find(el => el.localName === "dialog" && el.open &&
            el.classList.contains("camera-alert") && el.dataset.portalCameraId === popup.id);
        if (!dialog || !path.includes(popup.panel) || !visible(dialog) || !trusted(popup, true)) return;
        if (path[0] === dialog && "clientX" in event) {
            const rect = dialog.getBoundingClientRect();
            if (event.clientX < rect.left || event.clientX > rect.right ||
                event.clientY < rect.top || event.clientY > rect.bottom) return;
        }
        const now = performance.now();
        popup.expires = now + popup.duration;
        // Coalesce a drag while the renderer round trip is pending.
        if (touch?.popup === popup && now - touch.time < 250) {
            touch.time = now;
            return;
        }
        touch = {popup, dialog, token:nonce(), time:now};
        try { post({id:popup.id, camera:popup.camera, token:touch.token}, "touch"); }
        catch (_) { touch = undefined; }
    }
    for (const type of ["pointerdown", "pointermove", "pointerup", "keydown", "click"])
        addEventListener(type, interacted, true);
    Object.defineProperty(window, "__viewPortalCameraTouch", {value: command => {
        const proof = touch;
        if (!proof || proof.token !== command.token || proof.popup !== popup ||
            popup.id !== command.id || popup.camera !== command.camera) return false;
        touch = undefined;
        return performance.now() - proof.time <= 1000 && proof.dialog.open && visible(proof.dialog) &&
            proof.dialog.dataset.portalCameraId === popup.id && trusted(popup, true);
    }});
    addEventListener("click", event => {
        tap = undefined;
        if (!event.isTrusted || !trusted(popup, true)) return;
        const path = event.composedPath();
        const button = path.find(node => node.localName === "button" &&
            node.getAttribute("data-portal-camera-talk") === popup.id);
        if (button && !button.disabled && visible(button) && path.includes(popup.panel))
            tap = {popup, time:performance.now()};
    }, true);
    function current(session) {
        if (!session || session !== call || !trusted(popup, true) || popup.camera !== session.camera ||
            session.panel !== popup.panel || session.track.readyState !== "live") return false;
        const buttons = popup.panel.shadowRoot.querySelectorAll("button[data-portal-camera-talk]");
        return Array.from(buttons).some(button =>
            [session.id, popup.id].includes(button.dataset.portalCameraTalk) && visible(button));
    }
    Object.defineProperty(window, "__viewPortalCameraCheck", {value: (command, start) => {
        if (!current(call) || call.token !== command.token || call.id !== command.id ||
            call.camera !== command.camera) return false;
        if (start) {
            if (call.claimed || performance.now() - call.time > 1500) return false;
            call.claimed = true;
        }
        return call.claimed;
    }});
    Object.defineProperty(window, "smartqasaViewCameraTalkV1", {value:Object.freeze({
        async start(id, camera) {
            const proof = tap;
            tap = undefined;
            if (call || !proof || performance.now() - proof.time > 1000 || proof.popup !== popup ||
                !trusted(popup, true) || popup.camera !== camera || popup.id !== id)
                throw new Error("Talk requires a tap in the current camera");
            const token = nonce();
            const audio = new AudioContext();
            const destination = audio.createMediaStreamDestination();
            const [track] = destination.stream.getAudioTracks();
            return new Promise((resolve, reject) => {
                const session = call = {id, camera, token, panel:popup.panel, time:proof.time,
                    audio, destination, track, resolve, reject, next:0};
                session.timeout = setTimeout(() => end(session), 65000);
                audio.resume().catch(() => end(session));
                try { post(session, "start"); } catch (_) { end(session); }
            });
        },
        stop(id) { if (call?.id === id) end(call); }
    })});
    // Only the document-specific WebMessage reply sees PCM. Expose a single uplink track.
    return message => {
        const session = call;
        if (!session || message.token !== session.token) return;
        if (!message.pcm) return end(session, false);
        if (!session.claimed || !current(session)) return end(session);
        try {
            const {audio, destination} = session;
            const bytes = atob(message.pcm);
            const buffer = audio.createBuffer(1, bytes.length / 2, 16000);
            const samples = buffer.getChannelData(0);
            for (let i = 0; i < samples.length; i++) {
                const value = bytes.charCodeAt(2 * i) | (bytes.charCodeAt(2 * i + 1) << 8);
                samples[i] = (value << 16 >> 16) / 32768;
            }
            if (session.next > audio.currentTime + 0.25) return;
            const source = audio.createBufferSource();
            source.buffer = buffer;
            source.connect(destination);
            if (session.next < audio.currentTime) session.next = audio.currentTime + 0.06;
            source.start(session.next);
            session.next += buffer.duration;
            if (!session.started) {
                session.started = true;
                clearTimeout(session.timeout);
                session.resolve(session.track);
            }
        } catch (_) { end(session); }
    };
})()
