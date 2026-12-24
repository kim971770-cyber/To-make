import { test, before, after } from "node:test";
import assert from "node:assert/strict";
import { createHash, randomBytes } from "node:crypto";
import { spawn } from "node:child_process";
import WebSocket from "ws";

const PORT = 8799;
const BASE = `http://127.0.0.1:${PORT}`;
const newKey = () => randomBytes(32).toString("base64url");
const roomOf = (key) => createHash("sha256").update(key).digest("hex");
let server;

before(async () => {
  server = spawn("npx", ["wrangler", "dev", "--port", String(PORT), "--ip", "127.0.0.1"], { detached: true, stdio: "ignore", env: { ...process.env, WRANGLER_SEND_METRICS: "false", CI: "1" } });
  for (let i = 0; i < 120; i++) {
    try { if ((await fetch(BASE)).ok) return; } catch { /* not up yet */ }
    await new Promise((r) => setTimeout(r, 500));
  }
  throw new Error("wrangler dev did not start");
});
after(() => process.kill(-server.pid));

const post = (room, body) => fetch(`${BASE}/mcp/${room}`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) });
const rpc = async (room, method, params) => (await post(room, { jsonrpc: "2.0", id: 1, method, params })).json();
const connect = (key, onCall) => new Promise((resolve, reject) => {
  const ws = new WebSocket(`ws://127.0.0.1:${PORT}/phone`, { headers: { authorization: `Bearer ${key}` } });
  ws.on("open", () => resolve(ws)).on("error", reject);
  ws.on("message", (data) => onCall?.(JSON.parse(data), ws));
});
const echo = (call, ws) => ws.send(JSON.stringify({ id: call.id, content: [{ type: "text", text: `${call.tool}:${JSON.stringify(call.args)}` }] }));

test("handshake, tool list and notifications", async () => {
  const room = roomOf(newKey());
  const init = await rpc(room, "initialize", { protocolVersion: "2025-06-18" });
  assert.equal(init.result.protocolVersion, "2025-06-18");
  assert.equal((await rpc(room, "initialize", { protocolVersion: "1999-01-01" })).result.protocolVersion, "2025-11-25");
  const names = (await rpc(room, "tools/list")).result.tools.map((t) => t.name);
  assert.ok(names.includes("rules_start") && names.includes("replay"));
  assert.equal((await post(room, { jsonrpc: "2.0", method: "notifications/initialized" })).status, 202);
  assert.equal((await fetch(`${BASE}/mcp/${room}`)).status, 405);
});

test("calls reach the right phone and come back", async () => {
  const [a, b] = [newKey(), newKey()];
  const wa = await connect(a, echo);
  const wb = await connect(b, (c, ws) => ws.send(JSON.stringify({ id: c.id, content: [{ type: "text", text: "b" }], isError: true })));
  const [ra, rb] = await Promise.all([
    rpc(roomOf(a), "tools/call", { name: "tap", arguments: { id: 3 } }),
    rpc(roomOf(b), "tools/call", { name: "look" }),
  ]);
  assert.equal(ra.result.content[0].text, 'tap:{"id":3}');
  assert.equal(ra.result.isError, false);
  assert.equal(rb.result.isError, true);
  wa.close(); wb.close();
});

test("a large picture passes through", async () => {
  const key = newKey();
  const data = "A".repeat(900_000);
  const ws = await connect(key, (c, s) => s.send(JSON.stringify({ id: c.id, content: [{ type: "image", mimeType: "image/jpeg", data }] })));
  const r = await rpc(roomOf(key), "tools/call", { name: "look" });
  assert.equal(r.result.content[0].data.length, data.length);
  ws.close();
});

test("offline, disconnect and replacement are reported", async () => {
  const key = newKey();
  const room = roomOf(key);
  assert.equal((await rpc(room, "tools/call", { name: "look" })).result.isError, true);
  await connect(key, (c, ws) => ws.close());
  assert.match((await rpc(room, "tools/call", { name: "look" })).result.content[0].text, /끊겼/);
  const old = await connect(key);
  const closed = new Promise((r) => old.on("close", r));
  const fresh = await connect(key, echo);
  assert.equal(await closed, 4000);
  assert.match((await rpc(room, "tools/call", { name: "look" })).result.content[0].text, /^look/);
  fresh.close();
});

test("wrong keys and addresses are refused", async () => {
  await assert.rejects(connect("short"), /401/);
  await assert.rejects(connect(roomOf(newKey())), /401/);
  assert.equal((await post("nope", {})).status, 404);
  assert.equal((await rpc(roomOf(newKey()), "tools/call", { name: "rm" })).error.code, -32602);
});

test("an answer that comes back over a new connection still arrives", async () => {
  const key = newKey();
  let asked;
  const got = new Promise((r) => { asked = r; });
  const first = await connect(key, (c) => asked(c));
  const reply = rpc(roomOf(key), "tools/call", { name: "look" });
  const call = await got;
  first.terminate();
  await new Promise((r) => setTimeout(r, 500));
  const second = await connect(key);
  echo(call, second);
  assert.equal((await reply).result.content[0].text, "look:{}");
  second.close();
});
