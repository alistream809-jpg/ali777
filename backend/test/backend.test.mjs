// Offline logic test: real RSA-signed Firebase-style tokens, mocked network/KV/AI binding.
import worker, { _resetJwksCache } from "../src/index.mjs";
import assert from "node:assert/strict";
import { webcrypto } from "node:crypto";

const enc = (o) => Buffer.from(typeof o === "string" ? o : JSON.stringify(o)).toString("base64url");
const kp = await webcrypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"]);
const jwk = { ...(await webcrypto.subtle.exportKey("jwk", kp.publicKey)), kid: "k1", alg: "RS256", use: "sig" };
async function token(over = {}, pid = "proj") {
  const h = enc({ alg: "RS256", kid: "k1", typ: "JWT" });
  const p = enc({ aud: pid, iss: `https://securetoken.google.com/${pid}`, sub: "user1", exp: Math.floor(Date.now() / 1000) + 600, ...over });
  const sig = Buffer.from(await webcrypto.subtle.sign("RSASSA-PKCS1-v1_5", kp.privateKey, Buffer.from(`${h}.${p}`))).toString("base64url");
  return `${h}.${p}.${sig}`;
}
const kvStore = new Map();
const KV = { get: async (k) => kvStore.get(k) ?? null, put: async (k, v) => void kvStore.set(k, v) };
const calls = [];
let groqMode = "ok";
globalThis.fetch = async (url, init) => {
  url = String(url); calls.push(url);
  if (url.includes("securetoken")) return new Response(JSON.stringify({ keys: [jwk] }));
  if (url.includes("groq.com")) {
    if (groqMode === "429") return new Response("slow down", { status: 429 });
    return new Response(JSON.stringify({ choices: [{ message: { content: '{"reply":"hi","action":"chat"}' } }] }), { headers: { "x-ratelimit-remaining-requests": "99" } });
  }
  if (url.includes("generativelanguage")) {
    if (url.includes("image")) return new Response(JSON.stringify({ candidates: [{ content: { parts: [{ inlineData: { mimeType: "image/png", data: "QUJD" } }] } }] }));
    return new Response(JSON.stringify({ candidates: [{ content: { parts: [{ text: "gemini says hi" }] } }] }));
  }
  return new Response("nope", { status: 500 });
};
const env = { FIREBASE_PROJECT_ID: "proj", DAILY_CREDITS: "4", GROQ_API_KEY: "g", GEMINI_API_KEY: "m", USAGE: KV, AI: { run: async () => ({ response: "cf hi" }) } };
const req = async (path, { method = "GET", body, tok } = {}) => {
  const t = tok === undefined ? await token() : tok;
  const r = await worker.fetch(new Request("https://x" + path, { method, headers: { ...(t ? { authorization: `Bearer ${t}` } : {}), "content-type": "application/json" }, body: body ? JSON.stringify(body) : undefined }), env);
  return { status: r.status, body: await r.json() };
};
const chat = (extra = {}) => ({ provider: "auto", system: "s", messages: [{ role: "user", content: "hello" }], ...extra });

// auth
assert.equal((await req("/v1/usage", { tok: "" })).status, 401);
assert.equal((await req("/v1/usage", { tok: "a.b.c" })).status, 401);
assert.equal((await req("/v1/usage", { tok: await token({ exp: 1 }) })).status, 401);
assert.equal((await req("/v1/usage", { tok: await token({}, "other") })).status, 401);
const bad = (await token()).slice(0, -4) + "AAAA";
assert.equal((await req("/v1/usage", { tok: bad })).status, 401);
console.log("auth ok");

// chat: auto text -> groq first, cost 1
let r = await req("/v1/chat", { method: "POST", body: chat() });
assert.equal(r.status, 200); assert.equal(r.body.provider, "groq"); assert.equal(r.body.usage.used, 1); assert.equal(r.body.providerLimits, "99 requests left");
// explicit provider
r = await req("/v1/chat", { method: "POST", body: chat({ provider: "gemini" }) });
assert.equal(r.body.text, "gemini says hi"); assert.equal(r.body.usage.used, 2);
// vision costs 2, auto picks gemini
r = await req("/v1/chat", { method: "POST", body: chat({ messages: [{ role: "user", content: "x", images: ["QQ=="] }] }) });
assert.equal(r.body.provider, "gemini"); assert.equal(r.body.usage.used, 4);
// quota exhausted
r = await req("/v1/chat", { method: "POST", body: chat() });
assert.equal(r.status, 429); assert.equal(r.body.code, "quota");
// unconfigured explicit provider (fresh credits so the quota check does not hide it)
kvStore.clear();
r = await req("/v1/chat", { method: "POST", body: chat({ provider: "openrouter" }) });
assert.equal(r.status, 503); assert.equal(r.body.code, "not_configured");
console.log("chat+quota ok");

// fallback on 429 (new day budget)
kvStore.clear(); groqMode = "429";
r = await req("/v1/chat", { method: "POST", body: chat() });
assert.equal(r.status, 200); assert.equal(r.body.provider, "gemini"); assert.deepEqual(r.body.tried, ["groq:rate_limited"]);
assert.ok(kvStore.get("rl:groq"));
// explicit groq while limited -> clear error, not charged
const before = kvStore.get([...kvStore.keys()].find((k) => k.startsWith("u:")));
r = await req("/v1/chat", { method: "POST", body: chat({ provider: "groq" }) });
assert.equal(r.status, 429); assert.equal(r.body.code, "provider_rate_limited");
assert.equal(kvStore.get([...kvStore.keys()].find((k) => k.startsWith("u:"))), before);
console.log("fallback ok");

// image edit (costs 5 credits, so raise the daily limit for this part)
kvStore.clear(); env.DAILY_CREDITS = "10";
r = await req("/v1/image-edit", { method: "POST", body: { prompt: "make cinematic", imageBase64: "QQ==" } });
assert.equal(r.status, 200); assert.equal(r.body.provider, "gemini"); assert.equal(r.body.imageBase64, "QUJD"); assert.equal(r.body.usage.used, 5);
console.log("image ok");

// status
kvStore.clear(); groqMode = "ok";
r = await req("/v1/status");
const byId = Object.fromEntries(r.body.providers.map((p) => [p.id, p]));
assert.equal(byId.groq.state, "ok"); assert.equal(byId.openrouter.state, "not_configured"); assert.equal(byId.huggingface.configured, false); assert.equal(byId.cloudflare.state, "ok");
r = await req("/v1/usage"); assert.equal(r.body.history.length, 7);
console.log("status+usage ok");
console.log("ALL BACKEND TESTS PASSED");
