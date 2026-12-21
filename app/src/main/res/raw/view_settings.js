// HA 20261125.7. This runs inside one authenticated external-app document.
// The stock message opens View's PIN gate. Nothing here authorizes access.
(() => {
  if (window !== window.top) return;
  const id = "sidebar-external-config";
  const label = "View settings";
  let created, tooltip, pending = false;
  const observe = new MutationObserver(schedule);
  function schedule() {
    if (!pending) {
      pending = true;
      queueMicrotask(sync);
    }
  }
  function watch(root, subtree = false) {
    if (root) observe.observe(root, {childList: true, subtree, characterData: subtree});
    return root;
  }
  function removeExtra() {
    created?.remove();
    tooltip?.remove();
    created = tooltip = undefined;
  }
  function sync() {
    pending = false;
    observe.disconnect();
    try {
      // Follow only the known shell and its three shadow boundaries. Never search
      // user cards, panel contents, frames, or modify the HA navigation policy.
      const shell = watch(document.body)?.querySelector("home-assistant");
      const main = watch(shell?.shadowRoot, true)?.querySelector("home-assistant-main");
      const sidebar = watch(main?.shadowRoot, true)?.querySelector("ha-drawer > ha-sidebar");
      const root = watch(sidebar?.shadowRoot, true);
      const hass = sidebar?.hass;
      const app = hass?.auth?.external;
      const fixed = root?.querySelector('slot[name="fixed-navigation"]');
      const notifications = fixed?.querySelector("ha-list-item-button#sidebar-notifications");
      if (!notifications || !hass.user || app?.config?.smartqasaView !== true ||
          app.config.hasSettingsScreen !== true || typeof app.fireMessage !== "function") {
        removeExtra();
        return;
      }
      const stock = [...fixed.querySelectorAll("#" + id)].find(node => node !== created);
      if (stock) {
        removeExtra();
        const title = stock.querySelector('span.item-text[slot="headline"]');
        if (stock.localName !== "ha-list-item-button" || !title || stock.hasAttribute("href")) return;
        // Preserve the original node, Lit markers, event listener and tab behavior.
        const rename = node => {
          if (!node) return;
          const text = [...node.childNodes].find(n => n.nodeType === 3 && n.data.trim());
          if (text && text.data !== label) text.data = label;
        };
        rename(title);
        rename(fixed.querySelector('ha-tooltip[for="' + id + '"]'));
        if (stock.getAttribute("aria-label") !== label) stock.setAttribute("aria-label", label);
        return;
      }
      const settings = fixed.querySelector('ha-list-item-button#sidebar-config[href="/config"]');
      if (!hass.user.is_admin || !settings || settings.parentNode !== notifications.parentNode ||
          !customElements.get("ha-list-item-button")) {
        removeExtra();
        return;
      }
      if (!created || created.parentNode !== settings.parentNode) {
        removeExtra();
        const item = document.createElement("ha-list-item-button");
        item.id = id;
        item.setAttribute("aria-label", label);
        const icon = document.createElement("ha-icon");
        icon.slot = "start";
        icon.icon = "mdi:cellphone-cog";
        const title = document.createElement("span");
        title.slot = "headline";
        title.className = "item-text";
        title.textContent = label;
        item.append(icon, title);
        item.addEventListener("click", event => {
          event.preventDefault();
          const current = sidebar.hass;
          if (item.isConnected && current?.user?.is_admin &&
              current.auth?.external?.config?.smartqasaView === true)
            current.auth.external.fireMessage({type: "config_screen/show"});
        });
        settings.before(item);
        created = item;
      }
      if (sidebar.alwaysExpand) {
        tooltip?.remove();
        tooltip = undefined;
      } else if (!tooltip?.isConnected) {
        tooltip = document.createElement("ha-tooltip");
        tooltip.setAttribute("for", id);
        tooltip.setAttribute("placement", "right");
        tooltip.textContent = label;
        created.after(tooltip);
      }
    } catch {
      removeExtra();
      observe.disconnect();
    }
  }
  window.addEventListener("pagehide", () => { observe.disconnect(); removeExtra(); }, {once: true});
  customElements.whenDefined("ha-sidebar").then(schedule);
})();
