# Project Context: Two-Tier Local LLM & MCP Plugin Mobile App

## 1. Project Overview & Goals
- **Goal:** Build a personal, local-first multimodal AI chatbot app (text, image, audio, video) with a **zero-setup, Mihon/Tachiyomi-style plugin system** powered by **Model Context Protocol (MCP)**.
- **UX Philosophy:** Users should never have to run Termux, Python scripts, or localhost servers to add capabilities (e.g., web search, RAG, OCR). Users add a repo URL, tap **Install**, and the tool automatically appears in the LLM's tool-calling loop.
- **Target Platforms:** **Android-first** (Kotlin + Jetpack Compose), with shared domain architecture ready for **iOS** via Kotlin Multiplatform (KMP) since the developer has an Android phone, iPhone, and MacBook.

---

## 2. Core Architecture: Unified MCP Router + Two-Tier Plugins

The local LLM/multimodal engine never interacts with plugins directly. It speaks stateless **JSON-RPC 2.0** to a single **Unified MCP Tool Router**.

```text
[ Local LLM / Multimodal Engine (llama.cpp / sd.cpp / Audio) ]
                           │
                           ▼
              [ Unified MCP Tool Router ]
              (Discovery, Schema Cache, Auth)
                           │
          ┌────────────────┴────────────────┐
          ▼                                 ▼
[ Tier 1: In-App Sandbox ]       [ Tier 2: Dedicated Sub-Apps ]
 (QuickJS via quickjs-kt)         (Android Bound Service / AIDL)
  • Web Search (DDG HTML)          • Local RAG / Vector DB
  • REST APIs / Scrapers           • Heavy OCR / PDF / Media
  • Zero OS install prompts        • Loaded via Repo URL
```

---

## 3. Protocol Standard: Stateless MCP (`2026-07-28`)

Use the stateless MCP specification (no persistent sessions, no `initialize`/`initialized` handshake, no `Mcp-Session-Id` header):

* **`server/discover`:** Called once on plugin install to read capabilities and supported versions.
* **`tools/list`:** Returns tool JSON schemas. Cache these locally (respecting `ttlMs` / `cacheScope`) to build system prompts without spinning up runtimes.
* **`tools/call`:** Invoked on demand with per-request metadata (`io.modelcontextprotocol/protocolVersion`, `clientCapabilities`).

---

## 4. Extension Registry (`index.json`)

Users add a repository URL in the Extension Store UI. The app fetches `index.json` covering both tiers:

```json
{
  "repoName": "Community MCP Extensions",
  "repoVersion": 1,
  "extensions": [
    {
      "id": "ext.search.duckduckgo",
      "name": "DuckDuckGo Search",
      "version": "1.0.0",
      "tier": "TIER_1_JS",
      "downloadUrl": "https://example.com/plugins/ddg-search-1.0.0.js",
      "sha256": "...",
      "permissions": ["network:http"],
      "description": "HTML search scraper for live web context."
    },
    {
      "id": "ext.rag.sqlite",
      "name": "Local SQLite RAG",
      "version": "1.0.0",
      "tier": "TIER_2_APK",
      "packageName": "com.yourapp.ext.rag",
      "downloadUrl": "https://example.com/apks/local-rag-1.0.0.apk",
      "sha256": "...",
      "permissions": ["storage:read", "native:compute"],
      "description": "Embedding generation and cosine similarity search."
    }
  ]
}
```

---

## 5. Tier 1 Specification: In-App QuickJS Runtime

Used for ~80% of tools (web search, Wikipedia, weather, RSS, JSON APIs). Zero OS install prompts and cross-platform compatible.

* **Engine:** `io.github.dokar3:quickjs-kt-android` (Kotlin Multiplatform-friendly, coroutines, ES modules, timeouts).
* **Capability-Gated Host Bridge:**
  * `host.httpFetch(url, options)`: Backed by Ktor/OkHttp; enforces `network:http` permission check against the plugin manifest.
  * `host.storage.get(key)` / `set(key, value)`: Isolated per-plugin key-value store.
* **Lifecycle:** Lazy spin-up on `tools/call`, enforce coroutine timeout (~15s), dispose after idle periods to preserve RAM for local LLM inference.
* **Plugin JS Contract:** Export a single async `handleRpc(request)` function handling `server/discover`, `tools/list`, and `tools/call`.

---

## 6. Tier 2 Specification: Dedicated Sub-Apps (Android Bound Services)

Reserved for heavy native libraries, background permissions, or heavy compute (e.g., pure-SQLite vector DB + `bge-small` embeddings, OCR/PDF processing). Uses **AIDL Bound Services** for process isolation (preferred over `DexClassLoader`).

* **Extension Manifest Discovery:**
```xml
<service android:name=".McpExtensionService" android:exported="true">
    <intent-filter>
        <action android:name="com.yourapp.mcp.EXTENSION_SERVICE" />
    </intent-filter>
</service>
```

* **Host Manifest:** Declare `<queries>` for `com.yourapp.mcp.EXTENSION_SERVICE` for Android 11+ visibility via `PackageManager.queryIntentServices()`.
* **AIDL Contract (`IMcpExtension.aidl`):**
```java
package com.yourapp.mcp;
interface IMcpExtension {
    String handleJsonRpc(String jsonRequest);
}
```

* **Install Flow:** Download APK to cache → verify `sha256` → launch `Intent.ACTION_VIEW` with `application/vnd.android.package-archive`.

---

## 7. Tech Stack & MVP Roadmap

* **UI & Core App:** Kotlin + Jetpack Compose (Android) with KMP-ready domain module for the MCP Router, `index.json` parser, and schema registry.
* **Tier 1 Sandbox:** `quickjs-kt`.
* **Local Inference:** Native `llama.cpp`, `whisper.cpp`, and `stable-diffusion.cpp` bindings.
* **Local DB:** Room / SQLite (chat history, cached tool schemas, repo URLs).

### Build Milestones

1. **Week 1:** Implement the **Unified MCP Tool Router** interface + one hardcoded mock tool wired into the local LLM tool-calling loop.
2. **Week 2:** Integrate **`quickjs-kt`** and run a DuckDuckGo HTML search plugin as a local Tier 1 `.js` asset.
3. **Week 3:** Build the **Extension Store UI** to fetch `index.json` from a GitHub raw URL and dynamically download/cache Tier 1 `.js` bundles.
4. **Week 4:** Build the **Tier 2 AIDL Bridge** and wrap a SQLite RAG / embedding module into a standalone companion APK.
