// This storage is intentionally isolated from all future device state.
// Never store credentials, messages, screenshots, or device identifiers here.
export class TestState {
  constructor(ctx) { this.storage = ctx.storage; }
  async fetch(request) {
    const path = new URL(request.url).pathname;
    if (path === "/read" && request.method === "GET") {
      const count = (await this.storage.get("syntheticCounter")) ?? 0;
      return Response.json({ count, testOnly: true });
    }
    if (path === "/increment" && request.method === "POST") {
      const count = await this.storage.transaction(async (txn) => {
        const previous = (await txn.get("syntheticCounter")) ?? 0;
        if (previous >= 1000000) throw new Error("Test counter limit reached");
        await txn.put("syntheticCounter", previous + 1);
        return previous + 1;
      });
      return Response.json({ count, testOnly: true });
    }
    return new Response("Not found", { status: 404 });
  }
}
