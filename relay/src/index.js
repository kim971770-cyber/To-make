import { DurableObject } from "cloudflare:workers";
import { INSTRUCTIONS, TOOLS } from "./tools.js";

const VERSIONS = ["2025-11-25", "2025-06-18", "2025-03-26"];
const CALL_TIMEOUT_MS = 55_000;
/** How long a phone that dropped out may take to come back with its answer. */
const RETURN_MS = 12_000;
const KEY = /^[A-Za-z0-9_-]{43}$/; // 256 random bits, made on the phone
const ROOM = /^[0-9a-f]{64}$/;

const json = (body, status = 200) => Response.json(body, { status, headers: { "cache-control": "no-store" } });
const failure = (text) => ({ content: [{ type: "text", text }], isError: true });

async function sha256(text) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

export default {
  async fetch(request, env) {
    const path = new URL(request.url).pathname;

    if (path === "/") return new Response("phone-eye relay is running\n");

    // The phone proves who it is with its key. Claude's address holds only the
    // key's hash, so that address cannot be used to pose as the phone.
    if (path === "/phone") {
      const key = (request.headers.get("authorization") ?? "").replace(/^Bearer /, "");
      if (!KEY.test(key)) return new Response("bad key", { status: 401 });
      if (request.headers.get("upgrade") !== "websocket") return new Response("expected websocket", { status: 426 });
      return env.ROOM.get(env.ROOM.idFromName(await sha256(key))).fetch(request);
    }

    const room = path.match(/^\/mcp\/([^/]+)$/)?.[1];
    if (!room || !ROOM.test(room)) return new Response("not found", { status: 404 });
    if (request.method !== "POST") return new Response(null, { status: 405, headers: { allow: "POST" } });

    let message;
    try {
      message = await request.json();
    } catch {
      return json({ jsonrpc: "2.0", id: null, error: { code: -32700, message: "parse error" } }, 400);
    }
    if (Array.isArray(message) || typeof message?.method !== "string") {
      // A reply or a batch: neither is ever expected here.
      if (message?.id !== undefined && !Array.isArray(message)) return new Response(null, { status: 202 });
      return json({ jsonrpc: "2.0", id: null, error: { code: -32600, message: "invalid request" } }, 400);
    }
    if (message.id === undefined) return new Response(null, { status: 202 });

    const reply = (result) => json({ jsonrpc: "2.0", id: message.id, result });
    const refuse = (code, text) => json({ jsonrpc: "2.0", id: message.id, error: { code, message: text } });

    switch (message.method) {
      case "initialize": {
        const asked = message.params?.protocolVersion;
        return reply({
          protocolVersion: VERSIONS.includes(asked) ? asked : VERSIONS[0],
          capabilities: { tools: {} },
          serverInfo: { name: "phone-eye", title: "Phone Eye", version: "1.0.0" },
          instructions: INSTRUCTIONS,
        });
      }
      case "ping":
        return reply({});
      case "tools/list":
        return reply({ tools: TOOLS });
      case "tools/call": {
        const tool = message.params?.name;
        if (!TOOLS.some((t) => t.name === tool)) return refuse(-32602, `unknown tool: ${tool}`);
        const args = message.params.arguments ?? {};
        return reply(await env.ROOM.get(env.ROOM.idFromName(room)).call(tool, args));
      }
      default:
        return refuse(-32601, `unknown method: ${message.method}`);
    }
  },
};


/** One per phone: holds its socket and matches replies to waiting calls. */
export class PhoneRoom extends DurableObject {
  waiting = new Map();

  async fetch() {
    const [client, server] = Object.values(new WebSocketPair());
    for (const old of this.ctx.getWebSockets()) old.close(4000, "replaced by a newer connection");
    this.ctx.acceptWebSocket(server);
    server.serializeAttachment({ since: Date.now() });
    return new Response(null, { status: 101, webSocket: client });
  }

  phone() {
    const open = this.ctx.getWebSockets().filter((ws) => ws.readyState === WebSocket.OPEN);
    return open.sort((a, b) => b.deserializeAttachment().since - a.deserializeAttachment().since)[0];
  }

  async call(tool, args) {
    const phone = this.phone();
    if (!phone) return failure("폰이 연결되어 있지 않습니다. 폰에서 Phone Eye 앱을 열어 연결을 켜 달라고 사용자에게 말하세요.");
    const id = crypto.randomUUID();
    return new Promise((resolve) => {
      const timer = setTimeout(() => this.finish(id, failure("폰이 제때 응답하지 않았습니다. 동작이 실행됐을 수도 있으니 look으로 먼저 확인하세요.")), CALL_TIMEOUT_MS);
      this.waiting.set(id, { resolve, timer, phone, until: Date.now() + CALL_TIMEOUT_MS });
      try {
        phone.send(JSON.stringify({ id, tool, args }));
      } catch {
        this.finish(id, failure("폰과의 연결이 끊겼습니다."));
      }
    });
  }

  finish(id, result) {
    const call = this.waiting.get(id);
    if (!call) return;
    clearTimeout(call.timer);
    this.waiting.delete(id);
    call.resolve(result);
  }

  webSocketMessage(ws, data) {
    let message;
    try {
      message = JSON.parse(data);
    } catch {
      return;
    }
    if (typeof message?.id === "string" && Array.isArray(message.content)) {
      this.finish(message.id, { content: message.content, isError: message.isError === true });
    }
  }

  webSocketClose(ws, code) {
    this.drop(ws);
    try { ws.close(code === 1005 || code === 1006 ? 1000 : code); } catch { /* already closed */ }
  }

  webSocketError(ws) {
    this.drop(ws);
  }

  drop(ws) {
    for (const [id, call] of this.waiting) {
      if (call.phone !== ws) continue;
      call.phone = null;
      clearTimeout(call.timer);
      call.timer = setTimeout(() => this.finish(id, failure("동작 중에 폰과의 연결이 끊겼습니다. 다시 연결되면 look으로 먼저 확인하세요.")), Math.min(RETURN_MS, call.until - Date.now()));
    }
  }
}
