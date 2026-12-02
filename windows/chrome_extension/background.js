const DEFAULT_CFG = {
  enabled: false,
  includeIncognito: false,
  bridgeUrl: "http://127.0.0.1:8768/local/chrome_tabs",
  bridgeToken: ""
};

async function getConfig() {
  const stored = await chrome.storage.local.get(DEFAULT_CFG);
  return { ...DEFAULT_CFG, ...stored };
}

async function pushTabsNow() {
  const cfg = await getConfig();
  if (!cfg.enabled || !cfg.bridgeToken) {
    return;
  }
  try {
    const rawTabs = await chrome.tabs.query({});
    const filtered = rawTabs
      .filter((t) => cfg.includeIncognito || !t.incognito)
      .map((t) => ({
        tabId: t.id || 0,
        windowId: t.windowId || 0,
        title: (t.title || "Untitled").slice(0, 160),
        url: (t.url || "").slice(0, 512),
        active: Boolean(t.active),
        pinned: Boolean(t.pinned),
        audible: Boolean(t.audible),
        incognito: Boolean(t.incognito)
      }));

    const payload = {
      extension_version: chrome.runtime.getManifest().version,
      tabs: filtered
    };

    await fetch(cfg.bridgeUrl, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Connecto-Bridge-Token": cfg.bridgeToken
      },
      body: JSON.stringify(payload)
    });
  } catch (_err) {
    // CONNECTO server may be stopped; ignore silently without leaking data
  }
}

let pushTimer = null;
function schedulePush() {
  if (pushTimer) clearTimeout(pushTimer);
  pushTimer = setTimeout(() => {
    pushTimer = null;
    pushTabsNow();
  }, 400);
}

chrome.runtime.onInstalled.addListener(() => schedulePush());
chrome.runtime.onStartup.addListener(() => schedulePush());
chrome.tabs.onCreated.addListener(() => schedulePush());
chrome.tabs.onRemoved.addListener(() => schedulePush());
chrome.tabs.onUpdated.addListener((_tabId, changeInfo) => {
  if (changeInfo.title || changeInfo.url || changeInfo.status === "complete") {
    schedulePush();
  }
});
chrome.tabs.onActivated.addListener(() => schedulePush());
chrome.storage.onChanged.addListener(() => schedulePush());
