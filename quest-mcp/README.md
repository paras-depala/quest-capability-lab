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


## Phase two — private MCP pilot (Quest Assistant v0.3)

Keep the original public /mcp test separate. The actual device endpoint is /device-mcp and fails closed unless all three independent Cloudflare runtime secrets are configured. This is a single-owner prototype, not a public or multi-user identity provider.

1. Verify the latest Worker deployment succeeded. Visit https://quest-mcp.evilmuffinface.workers.dev/setup in the headset browser. The page generates three independent 256-bit keys locally (43 base64url characters); no key is sent by the page. Save them privately in a password manager.
2. In Cloudflare Workers & Pages → quest-mcp → Settings → Variables and Secrets, add each as a **Secret**, not a plain variable or build-time variable: OWNER_KEY, DEVICE_KEY, OAUTH_CLIENT_SECRET. Do not store any in GitHub or ChatGPT messages. Deploy the runtime secret changes.
3. In ChatGPT create a NEW custom MCP plugin: Quest Assistant Private, endpoint https://quest-mcp.evilmuffinface.workers.dev/device-mcp, authentication OAuth, static client ID quest-assistant-chatgpt and client secret OAUTH_CLIENT_SECRET. Use static credentials, not DCR or CIMD. The authorization server publishes RFC 9207 issuer support and allows only the stable ChatGPT redirect URI https://chatgpt.com/connector_platform_oauth_redirect. The exact resource must be /device-mcp. If ChatGPT shows a different callback or doesn't send resource, stop and inspect the connection setup; do not relax redirect or token validation. Enter OWNER_KEY only at the official worker's /oauth/authorize consent page. OAuth uses one-time PKCE S256 authorization codes, opaque hashed tokens, 1-hour access tokens, optional rotating refresh tokens (7 days if offline_access granted), revocation and secret rotation. Only one linked owner token set is supported. Rotate secrets to invalidate existing grants.
4. Install the signed Quest Assistant v0.12.6 or newer APK. Keep the panel visible alongside ChatGPT. Press Quest bridge: Off and enter DEVICE_KEY, then Connect. New sessions can stay connected for up to one hour after the Worker and headset app have been updated. Leaving the panel or disconnecting ends the session, and the server lease expires within 20 seconds without polling. The one-hour session length is independent of the ten-minute OAuth browser consent window and individual command deadlines. The APK keeps the device key in memory for the active session.
5. In ChatGPT select Quest Assistant Private and call get_headset_status. Then request_headset_message with "Hello from ChatGPT". It returns a pending ID; approve on the Quest panel. Ask get_command_result using the ID and check executed. Test a denial and disconnect; the next action must fail or report offline. Only after this works test request_select_avatar or request_open_website.

All device commands require a separate local approval, are allowlisted, time limited, and claimed atomically once. The command result says whether the native action executed, not whether an external site loaded. Messages should be synthetic; pending values are temporarily stored in the private Durable Object and removed on expiry or completion. The server is single owner, has no screen access or device-wide controls, and has not had a security audit. Public /mcp remains synthetic and cannot access private state. No money operations. Cloudflare deployment, OAuth compatibility and Quest runtime need actual verification. For broader deployment use a mature identity provider and security review rather than extending this minimal single-owner auth server.

### Troubleshooting private_bridge_not_configured (0.3.1)

Open the existing /device-mcp URL directly in a browser. While configuration is invalid, GET returns fixed per-binding statuses (missing, not_string_binding, invalid_format, valid), whether the three valid keys are distinct, and whether the Durable Object binding is present. It never returns secret material. A valid configuration retains the existing OAuth 401 invalid_token response. POST and other protected routes continue to fail closed.

Wrangler keep_vars is enabled to preserve dashboard-managed runtime variables across deployments; store credentials only as encrypted Worker runtime Secrets, never plaintext variables or build secrets. Check that the production deployment receiving 100% of requests contains all three correct names. Cloudflare's dashboard edits require Deploy. Do not regenerate good keys merely to diagnose missing bindings. 

### OAuth form origin compatibility (0.3.2)

The consent HTML now uses strict-origin rather than no-referrer: Chromium may otherwise send an opaque Origin on a normal HTML form POST. The consent endpoint still requires the exact Worker origin, the owner key and a valid one-time transaction; cross-origin, missing or opaque origins remain rejected. The authorization redirect retains no-referrer. If invalid_origin remains, the response identifies oauth_authorize_post or mcp_transport and a fixed category (missing, opaque, unexpected); no actual headers or secret values are returned. Retry the complete OAuth connection on the new deployment.

### OAuth transaction handling (0.3.3)

Concurrent authorization requests no longer overwrite one another: the bridge maintains up to 64 short-lived pending requests and 64 single-use grants, keyed by their hashed identifiers. Existing unexpired singleton state migrates on access. Browser consent is valid for ten minutes, authorization codes for two minutes, and all owner key, origin, PKCE, client secret, state, resource and redirect checks are unchanged. The server still supports a single active linked owner token set; separate successful links replace that set. After valid owner consent, transaction failures report only fixed diagnostic categories, never transaction IDs, OAuth state, token values, or keys. At capacity new requests are rejected until existing entries expire rather than invalidating active attempts. Start a fresh ChatGPT connection after the deployment. 

### Authorization protocol 0.3.4

The owner consent page now carries an authenticated AES-GCM encrypted authorization request instead of requiring a previously stored pending transaction. Authorization GET is read-only, and forms survive Worker restarts or separate browser/Worker instances. The form is bound to the exact client, redirect, resource, PKCE challenge, requested scopes, original state, secret epoch and ten-minute expiration. The owner key and exact Origin remain required. POST creates a single-use two-minute authorization code and a replay receipt atomically in the Durable Object. Duplicate submissions return the same still-valid code or a clear already-exchanged page; expired or consumed codes cannot be reissued. Before redirecting, the Worker verifies the grant in a second Durable Object request. A persistence failure is surfaced as grant_not_readable instead of returning an unusable code. Old authorization pages must be discarded. No changes to runtime secret names, APK or plugin settings. This is still a single-owner prototype; security review and live OAuth validation are required.

### Owner key input diagnosis (0.3.5)

The consent form no longer silently limits pasted text to 43 characters. Password autofill and automatic capitalization are discouraged, surrounding whitespace is trimmed only from submitted owner keys, and the server distinguishes owner_key_invalid_format from owner_key_mismatch. All keys must still match the original exact 43-character configured runtime value, and every other authorization check remains unchanged. Neither response displays any credential, and there is no standalone credential-check endpoint. If mismatch persists, use one browser to generate a new OWNER_KEY, deploy just that key as a production runtime Secret, and copy that same value into a fresh consent form. Do not change DEVICE_KEY or OAUTH_CLIENT_SECRET. Rotation invalidates earlier grants and access tokens.

### Explicit OAuth browser handoff (0.3.6)

The normal Authorize button now displays a no-store, no-referrer confirmation page with a same-tab Continue to ChatGPT link, only after owner verification, encrypted request validation, grant issuance and independent storage verification. The callback is identical to the RFC 9207 redirect previously issued with HTTP 303, including the original state, issuer and single-use PKCE-bound code. An alternative Authorize and redirect automatically button retains the previous flow; clients omitting handoff retain HTTP 303. No keys or tokens are included in the confirmation page (the callback link necessarily contains the short-lived authorization code and state). Never copy the callback URL into chat or logs. This diagnostic change does not prove that ChatGPT completes the token exchange. Use the confirmation link promptly, keep the originating ChatGPT tab open, and check the live log for POST /oauth/token. If the POST never arrives after opening the callback, inspect ChatGPT connection state/browser behavior; no changes to the APK or client credentials are required.
