# CONNECTO Chrome Tab Bridge Extension

This Manifest V3 extension shares **only open Chrome tab titles, URLs, window IDs, and active state** with your local CONNECTO Windows Server when you explicitly enable **Enable Chrome Tab Information** in both CONNECTO Windows GUI and the extension popup.

### Privacy Guarantees
- Does **NOT** read Chrome SQLite history databases, saved passwords, cookies, form inputs, or webpage DOM contents.
- Excludes Incognito tabs by default unless explicitly enabled by the user.
- Sends updates strictly to loopback `127.0.0.1` authenticated with your local per-install bridge token (`X-Connecto-Bridge-Token`).

### Installation (Google Chrome / Edge)
1. Open `chrome://extensions` in Chrome.
2. Enable **Developer mode** (top right).
3. Click **Load unpacked** and select this `windows/chrome_extension` folder.
4. Open the **CONNECTO Chrome Tab Bridge** popup, paste the **Local Bridge Token** shown in CONNECTO Windows GUI (`Activity & Chrome` tab), enable the toggle, and click **Save & Sync Now**.
