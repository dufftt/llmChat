// Tier 1 MCP Plugin: Wikipedia Summary
// Protocol: Stateless MCP (2026-07-28)
// Required permissions: ["network:http"]

const PLUGIN_NAME = "Wikipedia Summary";
const PLUGIN_VERSION = "1.0.0";
const TOOL_NAME = "wiki_summary";
const PROTOCOL_VERSION = "2026-07-28";
const CACHE_TTL_MS = 10 * 60 * 1000;

function okResponse(id, result) {
  return { jsonrpc: "2.0", id, result };
}

function errorResponse(id, code, message) {
  return { jsonrpc: "2.0", id, error: { code, message } };
}

async function handleWikiSummary(id, args) {
  const topic = typeof args.topic === "string" ? args.topic.trim() : "";
  if (!topic) {
    return errorResponse(id, -32602, "Parameter 'topic' is required");
  }

  const cacheKey = "wiki:" + topic.toLowerCase();
  try {
    const cachedRaw = await host.storage.get(cacheKey);
    if (cachedRaw) {
      const cached = JSON.parse(cachedRaw);
      if (cached && Date.now() - cached.savedAt < CACHE_TTL_MS && cached.payload) {
        return okResponse(id, {
          content: [
            {
              type: "text",
              text: JSON.stringify({ ...cached.payload, cached: true }),
            },
          ],
          isError: false,
        });
      }
    }
  } catch (_) {
    // Ignore stale/corrupt entries.
  }

  const slug = encodeURIComponent(topic.replace(/\s+/g, "_"));
  const url = "https://en.wikipedia.org/api/rest_v1/page/summary/" + slug;
  const response = await host.httpFetch(url, {
    method: "GET",
    headers: {
      "Accept": "application/json",
      "User-Agent": "LocalLlmChatMCP/1.0 (personal mobile app)",
    },
    timeoutMs: 10000,
  });

  if (response.status === 404) {
    return errorResponse(id, -32004, "No Wikipedia article found for '" + topic + "'");
  }
  if (!response.ok) {
    return errorResponse(id, -32000, "Wikipedia API returned HTTP " + response.status);
  }

  const data = JSON.parse(response.body || "{}");
  const payload = {
    title: data.title || topic,
    description: data.description || "",
    extract: data.extract || "",
    url: (data.content_urls && data.content_urls.desktop && data.content_urls.desktop.page) || url,
    cached: false,
  };

  await host.storage.set(
    cacheKey,
    JSON.stringify({ savedAt: Date.now(), payload })
  );

  return okResponse(id, {
    content: [{ type: "text", text: JSON.stringify(payload) }],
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
          description: "Fetch a concise summary and link for a topic from Wikipedia.",
          requiredPermissions: ["network:http"],
          inputSchema: {
            type: "object",
            properties: {
              topic: {
                type: "string",
                description: "Article title or topic, e.g. Kotlin (programming language)",
              },
            },
            required: ["topic"],
          },
        },
      ],
      ttlMs: 3600000,
      cacheScope: "public",
    });
  }

  if (method === "tools/call") {
    if (params.name !== TOOL_NAME) {
      return errorResponse(id, -32002, "Unknown tool: " + params.name);
    }
    return handleWikiSummary(id, params.arguments || {});
  }

  return errorResponse(id, -32601, "Unsupported method: " + method);
}
