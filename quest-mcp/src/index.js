import { McpServer, createMcpHandler } from "@modelcontextprotocol/server";
import { z } from "zod";
export { TestState } from "./state.js";
export { BridgeState } from "./bridge-state.js";
import { privateFetch } from "./private.js";

const status = Object.freeze({
  service: "quest-mcp",
  version: "0.1.0",
  phase: "public-connectivity-sandbox",
  headsetConnected: false,
  deviceToolsEnabled: false,
  authentication: "none; synthetic test data only"
});
const result = (value) => ({ content: [{ type: "text", text: JSON.stringify(value) }] });

async function counter(env, action) {
  try {
    const stub = env.TEST_STATE.get(env.TEST_STATE.idFromName("public-test-v1"));
    const response = await stub.fetch("https://internal.invalid/" + action, { method: action === "read" ? "GET" : "POST" });
    if (!response.ok) throw new Error("Counter unavailable");
    return result(await response.json());
  } catch {
    return { isError: true, content: [{ type: "text", text: "The isolated test counter is unavailable." }] };
  }
}

export function createServer(env) {
  const server = new McpServer({ name: "Quest MCP Connectivity Test", version: "0.1.0" });
  server.registerTool("get_bridge_status", {
    description: "Check the public test Worker's identity and readiness. No headset is connected. Returns no private data.",
    inputSchema: z.object({}),
    annotations: { readOnlyHint: true, openWorldHint: false }
  }, async () => result(status));
  server.registerTool("read_test_counter", {
    description: "Read a shared synthetic counter in an isolated test sandbox. It contains no device or account information.",
    inputSchema: z.object({}),
    annotations: { readOnlyHint: true, openWorldHint: false }
  }, async () => counter(env, "read"));
  server.registerTool("increment_test_counter", {
    description: "Increment the shared synthetic test counter by one. This is a real write to test-only storage, not a device action. Use only when the user requests a write-capability test.",
    inputSchema: z.object({}),
    annotations: { readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: false }
  }, async () => counter(env, "increment"));
  return server;
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "GET" && ["/", "/health"].includes(url.pathname)) {
      return Response.json(status, { headers: { "Cache-Control": "no-store" } });
    }
    if (url.pathname !== "/mcp") return privateFetch(request,env);
    const origin = request.headers.get("Origin");
    const allowed = new Set([url.origin, "https://chatgpt.com", "https://chat.openai.com"]);
    if (origin !== null && !allowed.has(origin)) return new Response("Forbidden origin", { status: 403 });
    const host = request.headers.get("Host");
    if (host !== null && host.toLowerCase() !== url.host.toLowerCase()) return new Response("Invalid host", { status: 403 });
    // Protocol parsing and legacy compatibility are implemented by the maintained MCP SDK.
    // Only these synthetic test tools exist. No device endpoints, access tokens, or arbitrary fetches.
    const handler = createMcpHandler(() => createServer(env));
    return handler.fetch(request);
  }
};
