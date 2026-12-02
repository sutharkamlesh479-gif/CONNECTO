const DEFAULT_CFG = {
  enabled: false,
  includeIncognito: false,
  bridgeUrl: "http://127.0.0.1:8768/local/chrome_tabs",
  bridgeToken: ""
};

document.addEventListener("DOMContentLoaded", async () => {
  const cfg = { ...DEFAULT_CFG, ...(await chrome.storage.local.get(DEFAULT_CFG)) };
  document.getElementById("enabled").checked = Boolean(cfg.enabled);
  document.getElementById("incognito").checked = Boolean(cfg.includeIncognito);
  document.getElementById("bridgeUrl").value = cfg.bridgeUrl || DEFAULT_CFG.bridgeUrl;
  document.getElementById("bridgeToken").value = cfg.bridgeToken || "";

  document.getElementById("saveBtn").addEventListener("click", async () => {
    const nextCfg = {
      enabled: document.getElementById("enabled").checked,
      includeIncognito: document.getElementById("incognito").checked,
      bridgeUrl: document.getElementById("bridgeUrl").value.trim() || DEFAULT_CFG.bridgeUrl,
      bridgeToken: document.getElementById("bridgeToken").value.trim()
    };
    await chrome.storage.local.set(nextCfg);
    document.getElementById("status").textContent = nextCfg.enabled
      ? "Saved. Tab metadata sync active."
      : "Saved. Chrome tab sharing paused.";
  });
});
