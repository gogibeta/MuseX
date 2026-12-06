# nanoMuse — Private BYOK Edition

**A privacy-hardened, 100% Bring-Your-Own-Key (BYOK) personal AI agent for Android and self-hosted runtimes.**

This redesigned fork of `nanoMuse` strips out all China-region services, default Cloudflare / `nanoMuse Cloud` login flows, and all telemetry/tracking (`ClientEvents`, `OwnTurns` uploads, `ProfileSync`, `Nudges`, update phone-homes), and replaces them with a fast, multi-key, user-controlled stack:

- **100% BYOK & Zero Tracking** — No cloud login wall, no `cloud.nanomuse.cn` relay, no event or chat-turn telemetry, no China-only providers, connectors, locales, or channels. Everything stays on your device and talks directly to the APIs you configure.
- **Multi-Key Pool per Provider (Concurrent & Failover)** — Add multiple API keys to any single provider:
  - **Bulk Paste** — Paste 2 or 50 keys at once (newline, comma, semicolon, or space separated).
  - **Auto-Validation & Invalid Key Removal** — Concurrently probes every pasted key during adding and automatically drops invalid (`401`/`403`) keys before saving.
  - **Concurrent N-Chat Load Balancing** — Least-busy + atomic round-robin scheduling spreads `N` simultaneous chats across distinct keys (Chat 1 → Key 1, Chat 2 → Key 2, …) for maximum speed and zero bottlenecks.
  - **Instant Intra-Provider Key Failover** — Rate-limited (`429`) or failing keys automatically enter cooldown while the request retries immediately on the next healthy key.
- **Optional Cross-Provider Automatic Failover** — Toggleable switch in **Settings → Integrations & Failover**: when enabled, if all keys on your default provider fail, requests automatically fail over to your next configured healthy provider.
- **InstaBox (`instabox.sh`) Cloud Computer Integration** — Replaces the old cloud hub relay. Just paste your InstaBox API key (`ibk_...`) in **Settings → Computer (InstaBox)**:
  - **Zero-Setup Auto-Provisioning** — Even if you haven't created any sandbox yet, the built-in `instabox-computer` skill and `nanomuse-pc` handler automatically provision and boot an `agent-browser` Linux VM on InstaBox on your first command.
  - Automatically wakes suspended machines, runs shell commands, lists directories, and transfers files (`nanomuse-pc status|create|start|stop|run|ls|get|put`).
- **JEV & DREX Decision Engine** — Select **JEV (TypeSafe)** or **DREX (Nace)** (or **Off**) in **Settings → Integrations & Failover**, with pre-filled default base URLs (`https://api.typesafe.ai` for JEV, `https://console.nace.ai` for DREX) that you can override with any custom gateway URL (e.g., `https://100milionseek.top`), live `/v1/models` discovery, and the `nanomuse-decide` CLI tool.
- **Combined Free Web Search & Fetch (Monid + DuckDuckGo) + Apify** — Ported from [gogibeta/rakazo](https://github.com/gogibeta/rakazo):
  - **Keyless DuckDuckGo + HTTP Fetch** works out of the box with zero API keys.
  - **Free Monid (`maxCost: 0`)** combines Monid's free TinyFish `/free/search` and `/free/fetch` Markdown endpoints with DuckDuckGo search merging and automatic keyless HTTP fallback.
  - **Apify Integration** — Paste your Apify API token (`apify_api_...`) to list/search actors, run any actor synchronously (`username/actor`), and read datasets via `nanomuse-apify` and the built-in `web-apify-decisions` skill.

---

## Download & Install (Android APK)

Pre-built `arm64-v8a` APKs are built automatically via GitHub Actions on every push to `main`:

- **Seamless In-Place Updates**: Every release APK is signed with the same permanent release keystore (`nanomuse-byok`) and auto-incremented `versionCode`, so you can install new releases directly over the previous APK without uninstalling or losing your keys/chats.
- **Low-RAM Native Rust MCP CLI**: Ships a static `aarch64-unknown-linux-musl` Rust binary (`minis-mcp-cli-rs`) for MCP server calls (<3 MB RAM, <5ms startup, no Python3/httpx install required) alongside R8-minified release builds.
- **Latest Release / APK**: [GitHub Releases](https://github.com/gogibeta/nanoMuse/releases)
- **CI Debug APKs**: [GitHub Actions → Android workflow](https://github.com/gogibeta/nanoMuse/actions/workflows/android.yml)

Requirements: Android 8.0+ (`minSdk 26`), `arm64-v8a` device.

---

## Quick Setup Guide (In-App)

1. **Add Your Model Provider(s) (BYOK)**
   - On first launch, tap **Add your own API key** (no cloud sign-in required).
   - Pick any global provider (OpenAI, Anthropic, Google Gemini, OpenRouter, xAI, Groq, Mistral, Ollama, or any Custom OpenAI-compatible endpoint).
   - Open the provider's detail page → **Multi-Key Pool** to bulk-paste multiple keys and tap **Validate & Add Keys** to automatically remove invalid keys and enable concurrent multi-key rotation.
2. **Configure Computer (InstaBox)**
   - Go to **Settings → Computer (InstaBox)**.
   - Paste your `ibk_...` InstaBox API key and tap **Save & Verify**.
   - Leave **Auto-provision sandbox** enabled so the agent automatically creates a Linux sandbox if none exists yet.
3. **Configure Integrations & Failover**
   - Go to **Settings → Integrations & Failover**.
   - Toggle **Automatic Provider Failover** on or off.
   - Select **JEV** or **DREX** (optional), customize the Base URL if desired, and tap **Test & Load Models**.
   - Add an optional **Monid API key** (for Free Monid + DuckDuckGo combined search/fetch) and/or **Apify API Token** (`apify_api_...`).

---

## Agent CLI Tools & Built-in Skills

The Android agent automatically installs two new built-in skills on startup:

| Skill | CLI Tool(s) | Capabilities |
|---|---|---|
| `instabox-computer` | `nanomuse-pc` | Auto-provision & wake InstaBox sandboxes, `run`, `ls`, `get`, `put`, `start`, `stop`, `status` |
| `web-apify-decisions` | `nanomuse-web`, `nanomuse-apify`, `nanomuse-decide` | Combined Free Monid + DuckDuckGo search/fetch, Apify actor listing/execution/datasets, JEV/DREX SystemOne decisions |

---

## Building the APK Yourself

```bash
git clone --recurse-submodules https://github.com/gogibeta/nanoMuse.git
cd nanoMuse

# 1. Build native dependencies (PRoot, Alpine rootfs, rclone.aar)
# Requires JDK 21, Go 1.26+, Android SDK (compileSdk 36, build-tools 35.0.0, cmake 3.22.1, NDK 27.2.12479018)
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.2.12479018"
bash scripts/android/build-natives.sh

# 2. Build Debug APK
cd android/src/android
./gradlew :app:assembleDebug
# Output: android/src/android/app/build/outputs/apk/debug/app-debug.apk
```

---

## Architecture Changes vs. Upstream

| Area | Upstream `nano-muse/nanoMuse` | This Redesign (`gogibeta/nanoMuse`) |
|---|---|---|
| Auth & Onboarding | Default `cloud.nanomuse.cn` login | **100% BYOK only**, direct to API key setup |
| Telemetry & Sync | `ClientEvents`, `OwnTurns`, `ProfileSync`, `Nudges` | **Permanently disabled** (strict no-ops, zero uploads) |
| China Content | Bailian/Zhipu/Volcengine/SiliconFlow, Feishu/DingTalk/WeCom, `values-zh` | **Completely removed** |
| API Keys | Single key per provider | **Multi-Key Pool**: bulk paste, auto invalid-key removal, concurrent N-chat distribution, key failover |
| Provider Failover | Single active provider | **Toggleable Automatic Cross-Provider Failover** |
| Remote Computer | `nanoMuse Cloud` Hub + Desktop app | **InstaBox (`instabox.sh`)** direct API + auto-provisioning built-in skill |
| Web Search / Fetch | Basic search | **Combined Free Monid (`maxCost: 0`) + Keyless DuckDuckGo/HTTP** + **Apify v2** |
| Decision Models | None | **JEV / DREX** selectable with customizable base URLs |

---

## License

GPL-3.0-or-later — see [LICENSE](LICENSE).
