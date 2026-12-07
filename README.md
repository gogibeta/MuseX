# MuseX

[![Android Release](https://img.shields.io/github/v/release/gogibeta/MuseX?label=MuseX%20APK&color=0a66e4)](https://github.com/gogibeta/MuseX/releases)
[![License](https://img.shields.io/github/license/gogibeta/MuseX)](https://github.com/gogibeta/MuseX/blob/main/LICENSE)

**MuseX** is a privacy-hardened, **100% Bring-Your-Own-Key (BYOK)** personal AI agent for Android and CLI — with zero cloud login walls, zero telemetry, multi-key pooling, automatic failover, on-demand InstaBox Linux sandboxes, JEV/DREX decision routing, free combined web search/fetch, Apify integration, and a native Rust MCP CLI.

---

## Download Signed Android APK

- **Latest Release**: [https://github.com/gogibeta/MuseX/releases](https://github.com/gogibeta/MuseX/releases)
- **Direct arm64-v8a APK**: [https://github.com/gogibeta/MuseX/releases/download/v1.0.10-musex/MuseX-arm64.apk](https://github.com/gogibeta/MuseX/releases/download/v1.0.10-musex/MuseX-arm64.apk)

Every release is signed with the same permanent release keystore, so new versions upgrade **in-place** (`adb install -r MuseX-arm64.apk` or tapping the APK on your phone) without uninstalling or losing your keys and chats.

---

## Key Features

- **100% BYOK & Privacy-First**: No cloud account required, no onboarding login wall, no analytics/telemetry, and all regional lock-ins stripped out.
- **Multi-Key Pool per Provider**:
  - Add multiple API keys for a single provider (including bulk paste via newline, comma, or semicolon).
  - Automatic live validation during adding — invalid keys are automatically detected and removed.
  - Concurrent chats distribute across distinct healthy keys so parallel chats stay fast and avoid rate limits, with automatic intra-provider key failover.
- **Optional Cross-Provider Auto-Failover**:
  - Toggleable switch in **Settings → Models** to automatically fail over to another healthy configured provider if the active provider errors or times out.
- **InstaBox (`instabox.sh`) Cloud Computer**:
  - Paste your InstaBox API key (`ibk_...`) under **Settings → Computers**.
  - Includes a built-in skill that automatically wakes existing sandboxes or provisions a fresh `agent-browser` Linux VM on demand — even if you haven't created a sandbox yet.
- **JEV / DREX Decision Engine**:
  - Selectable **JEV** or **DREX** decision engine under **Settings → Integrations** with pre-filled default base URLs (fully customizable) and live connection testing.
- **Combined Free Web Search & Fetch + Apify**:
  - Combined free Monid (`maxCost: 0`) + keyless DuckDuckGo/HTTP search and page fetching, plus optional Apify actor and dataset integration.
- **Native Rust MCP CLI (`minis-mcp-cli-rs`)**:
  - Cross-compiled static `aarch64-unknown-linux-musl` Rust binary bundled inside the APK for lower RAM usage and faster startup on Android.

---

## Building & Development

- **Source & Issues**: [https://github.com/gogibeta/MuseX](https://github.com/gogibeta/MuseX) · [https://github.com/gogibeta/MuseX/issues](https://github.com/gogibeta/MuseX/issues)
- **CI Workflow**: Pushes to `main` automatically compile the Rust `aarch64` MCP CLI, build and sign the R8-minified `arm64-v8a` release APK, run unit tests, and publish `MuseX-arm64.apk` to [GitHub Releases](https://github.com/gogibeta/MuseX/releases).

## License

GPL-3.0-or-later — see [LICENSE](https://github.com/gogibeta/MuseX/blob/main/LICENSE).
