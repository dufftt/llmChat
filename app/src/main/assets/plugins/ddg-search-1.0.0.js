// Tier 1 MCP Plugin: DuckDuckGo HTML Search
// Protocol: Stateless MCP (2026-07-28)
// Required permissions: ["network:http"]

const PLUGIN_ID = "ext.search.duckduckgo";
const PLUGIN_NAME = "DuckDuckGo Search";
const PLUGIN_VERSION = "1.0.0";
const TOOL_NAME = "web_search";
const PROTOCOL_VERSION = "2026-07-28";
const CACHE_TTL_MS = 5 * 60 * 1000;

function decodeHtmlEntities(input) {
  if (!input) return "";
  return input
    .replace(/&amp;/g, "&")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&quot;/g, '"')
    .replace(/&#39;|&#x27;|&apos;/gi, "'")
    .replace(/&nbsp;/g, " ")
    .replace(/&#(\d+);/g, (_, dec) => String.fromCharCode(Number(dec)))
    .replace(/&#x([0-9a-f]+);/gi, (_, hex) => String.fromCharCode(parseInt(hex, 16)));
}

function stripTags(html) {
  if (!html) return "";
  return decodeHtmlEntities(html.replace(/<[^>]*>/g, " "))
    .replace(/\s+/g, " ")
    .trim();
}

function unwrapDuckDuckGoUrl(rawHref) {
  const decoded = decodeHtmlEntities(rawHref || "");
  const match = decoded.match(/[?&]uddg=([^&]+)/);
  if (match && match[1]) {
    try {
      return decodeURIComponent(match[1]);
    } catch (_) {
      return decoded;
    }
  }
  if (decoded.startsWith("//")) {
    return "https:" + decoded;
  }
  return decoded;
}

function parseDdgHtml(html, maxResults) {
  const results = [];
  const titleRegex = /<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>([\s\S]*?)<\/a>/gi;
  const snippetRegex = /<(?:a|div)[^>]*class="[^"]*result__snippet[^"]*"[^>]*>([\s\S]*?)<\/(?:a|div)>/gi;

  const titles = [];
  let match;
  while ((match = titleRegex.exec(html)) !== null) {
    titles.push({
      url: unwrapDuckDuckGoUrl(match[1]),
      title: stripTags(match[2]),
      index: match.index,
    });
  }

  const snippets = [];
  while ((match = snippetRegex.exec(html)) !== null) {
    snippets.push({
      text: stripTags(match[1]),
      index: match.index,
    });
  }

  for (let i = 0; i < titles.length && results.length < maxResults; i++) {
    const item = titles[i];
    if (!item.title || !item.url) continue;
    const nextTitleIdx = i + 1 < titles.length ? titles[i + 1].index : Number.MAX_SAFE_INTEGER;
    const matchingSnippet = snippets.find((s) => s.index > item.index && s.index < nextTitleIdx);
    results.push({
      title: item.title,
      url: item.url,
      snippet: matchingSnippet ? matchingSnippet.text : "",
    });
  }

  return results;
}

function okResponse(id, result) {
  return { jsonrpc: "2.0", id, result };
}

function errorResponse(id, code, message) {
  return { jsonrpc: "2.0", id, error: { code, message } };
}

async function handleWebSearch(id, args) {
  const query = typeof args.query === "string" ? args.query.trim() : "";
  if (!query) {
    return errorResponse(id, -32602, "Parameter 'query' is required");
  }

  const rawMax = Number(args.maxResults);
  const maxResults = Number.isFinite(rawMax)
    ? Math.max(1, Math.min(8, Math.floor(rawMax)))
    : 5;

  const cacheKey = "ddg:" + query.toLowerCase() + ":" + maxResults;
  try {
    const cachedRaw = await host.storage.get(cacheKey);
    if (cachedRaw) {
      const cached = JSON.parse(cachedRaw);
      if (cached && Date.now() - cached.savedAt < CACHE_TTL_MS && Array.isArray(cached.results)) {
        return okResponse(id, {
          content: [
            {
              type: "text",
              text: JSON.stringify({
                query,
                cached: true,
                results: cached.results,
              }),
            },
          ],
          isError: false,
        });
      }
    }
  } catch (_) {
    // Ignore corrupt cache entries and fetch fresh results.
  }

  const targetUrl = "https://html.duckduckgo.com/html/?q=" + encodeURIComponent(query);
  const response = await host.httpFetch(targetUrl, {
    method: "GET",
    headers: {
      "User-Agent": "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Mobile Safari/537.36",
      "Accept-Language": "en-US,en;q=0.9",
    },
    timeoutMs: 12000,
  });

  if (!response.ok) {
    return errorResponse(id, -32000, "DuckDuckGo returned HTTP " + response.status);
  }

  const results = parseDdgHtml(response.body || "", maxResults);
  if (results.length > 0) {
    await host.storage.set(
      cacheKey,
      JSON.stringify({ savedAt: Date.now(), results })
    );
  }

  return okResponse(id, {
    content: [
      {
        type: "text",
        text: JSON.stringify({
          query,
          cached: false,
          results,
        }),
      },
    ],
    isError: false,
  });
}

export async function handleRpc(request) {
  const id = request && request.id ? String(request.id) : "";
  const method = request && request.method ? String(request.method) : "";
  const params = (request && request.params) || {};

  if (method === "server/discover") {
    return okResponse(id, {
      serverInfo: {
        name: PLUGIN_NAME,
        version: PLUGIN_VERSION,
      },
      supportedProtocolVersions: [PROTOCOL_VERSION],
      requiredPermissions: ["network:http"],
      capabilities: {
        tools: { listChanged: false },
      },
    });
  }

  if (method === "tools/list") {
    return okResponse(id, {
      tools: [
        {
          name: TOOL_NAME,
          description: "Search the web via DuckDuckGo HTML and return top titles, URLs, and snippets.",
          requiredPermissions: ["network:http"],
          inputSchema: {
            type: "object",
            properties: {
              query: {
                type: "string",
                description: "Search query text",
              },
              maxResults: {
                type: "integer",
                description: "Maximum number of results to return (1-8, default 5)",
              },
            },
            required: ["query"],
          },
        },
      ],
      ttlMs: 3600000,
      cacheScope: "public",
    });
  }

  if (method === "tools/call") {
    const toolName = params.name;
    if (toolName !== TOOL_NAME) {
      return errorResponse(id, -32002, "Unknown tool: " + toolName);
    }
    return handleWebSearch(id, params.arguments || {});
  }

  return errorResponse(id, -32601, "Unsupported method: " + method);
}
