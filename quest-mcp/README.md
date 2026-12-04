# Quest MCP — connectivity sandbox v0.1

This is phase one of the official ChatGPT-to-Quest bridge. It is intentionally public and contains **no real headset access, personal data, credentials, or device actions**. The shared synthetic counter tests whether an account can invoke a correctly labelled MCP write tool. Anybody who knows the endpoint could change that counter; do not rely on it as private data.

## Deploy from Workers & Pages

- Create application → GitHub / Import repository → quest-capability-lab (grant access to this repository only).
- Worker name: quest-mcp
- Production branch: main
- Root directory: quest-mcp
- Build command: npm test
- Deploy command: npx wrangler deploy
- Keep Workers Free. The test counter uses a SQLite-backed Durable Object, supported on Free.
- If asked to register a workers.dev subdomain, choose any available non-sensitive name. No custom domain required.

Visit the deployed Worker root or /health. The JSON must report phase public-connectivity-sandbox, headsetConnected:false and deviceToolsEnabled:false.

Connect the exact workers.dev HTTPS URL ending in /mcp via ChatGPT Plugins → Add custom MCP server, authentication None. This is safe only because the sandbox has no private resources or real device operations. Name it Quest MCP Test.

1. Ask for get_bridge_status and read_test_counter.
2. Explicitly ask to increment the synthetic counter once using increment_test_counter, then read it back.
3. Check that a real tool call was made, not merely a textual prediction. The counter is shared; other calls can affect it.
4. If only the read tools are visible/allowed, retain the native inference tool execution route for real writes.

## Production security gate

Do not add any headset data or actions to this public endpoint. Before real device integration, replace it with authenticated OAuth 2.1 MCP, independent device authentication/pairing, short-lived commands, local session permission and per-action consent, a visible connection indicator, and a disconnect/stop mechanism. No screenshot or remote-control functionality is included in this deployment.

No Cloudflare deployment, MCP connection, or Quest runtime has been verified at source-commit time. The Node tests exercise only the isolated counter implementation, not actual Cloudflare persistence or MCP interoperability.
