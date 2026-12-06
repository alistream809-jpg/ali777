// MOTION AI backend (Cloudflare Worker).
// Holds all provider API keys, verifies Firebase ID tokens, enforces per-user daily credits.

const J = { "content-type": "application/json; charset=utf-8" };
const CORS = {
  "access-control-allow-origin": "*",
  "access-control-allow-headers": "authorization, content-type",
  "access-control-allow-methods": "GET, POST, OPTIONS",
};

const PROVIDERS = {
  gemini: {
    label: "Google Gemini", keyVar: "GEMINI_API_KEY", vision: true, imageEdit: true,
    model: (e) => e.GEMINI_MODEL || "gemini-2.5-flash",
    free: "Free tier with a Google AI Studio key (rate limited per model/project).",
  },
  groq: {
    label: "Groq", keyVar: "GROQ_API_KEY", vision: true, imageEdit: false,
    model: (e) => e.GROQ_MODEL || "meta-llama/llama-4-scout-17b-16e-instruct",
    free: "Free tier with daily/minute limits (see response headers).",
  },
  huggingface: {
    label: "Hugging Face", keyVar: "HF_API_KEY", vision: true, imageEdit: false,
    model: (e) => e.HF_MODEL || "Qwen/Qwen2.5-VL-7B-Instruct",
    free: "Monthly free inference credits; availability depends on the model.",
  },
  openrouter: {
    label: "OpenRouter", keyVar: "OPENROUTER_API_KEY", vision: true, imageEdit: false,
    model: (e) => e.OPENROUTER_MODEL || "meta-llama/llama-3.2-11b-vision-instruct:free",
    free: "':free' models only; strict request limits.",
  },
  cloudflare: {
    label: "Cloudflare Workers AI", keyVar: null, vision: true, imageEdit: true,
    model: (e) => e.CF_MODEL || "@cf/meta/llama-4-scout-17b-16e-instruct",
    free: "Daily free neuron allowance on Workers AI.",
  },
};
const AUTO_ORDER_VISION = ["gemini", "groq", "openrouter", "cloudflare", "huggingface"];
const AUTO_ORDER_TEXT = ["groq", "gemini", "cloudflare", "openrouter", "huggingface"];

class ProviderError extends Error {
  constructor(code, message, limits) { super(message); this.code = code; this.limits = limits; }
}
class HttpError extends Error {
  constructor(status, code, message) { super(message); this.status = status; this.code = code; }
}

const json = (obj, status = 200) => new Response(JSON.stringify(obj), { status, headers: { ...J, ...CORS } });
const configured = (env, id) => { const p = PROVIDERS[id]; return p.keyVar ? !!env[p.keyVar] : !!env.AI; };

// ---------- Firebase ID token verification ----------
let jwksCache = { at: 0, keys: null };
const JWKS_URL = "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
const b64uToBytes = (s) => {
  s = s.replace(/-/g, "+").replace(/_/g, "/"); while (s.length % 4) s += "=";
  const bin = atob(s); const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
};
const b64uJson = (s) => JSON.parse(new TextDecoder().decode(b64uToBytes(s)));

async function getJwks() {
  if (jwksCache.keys && Date.now() - jwksCache.at < 3600_000) return jwksCache.keys;
  const r = await fetch(JWKS_URL);
  if (!r.ok) throw new HttpError(503, "auth_unavailable", "Cannot fetch Firebase signing keys.");
  jwksCache = { at: Date.now(), keys: (await r.json()).keys };
  return jwksCache.keys;
}

export async function verifyFirebaseToken(token, env) {
  const pid = env.FIREBASE_PROJECT_ID;
  if (!pid || pid.startsWith("REPLACE")) throw new HttpError(500, "not_configured", "FIREBASE_PROJECT_ID is not configured on the backend.");
  const parts = (token || "").split(".");
  if (parts.length !== 3) throw new HttpError(401, "auth", "Invalid token.");
  let header, payload;
  try { header = b64uJson(parts[0]); payload = b64uJson(parts[1]); } catch { throw new HttpError(401, "auth", "Invalid token."); }
  if (header.alg !== "RS256") throw new HttpError(401, "auth", "Invalid token algorithm.");
  const now = Math.floor(Date.now() / 1000);
  if (payload.exp <= now) throw new HttpError(401, "auth", "Token expired.");
  if (payload.aud !== pid || payload.iss !== `https://securetoken.google.com/${pid}`) throw new HttpError(401, "auth", "Token is for a different project.");
  if (!payload.sub) throw new HttpError(401, "auth", "Token has no subject.");
  const jwk = (await getJwks()).find((k) => k.kid === header.kid);
  if (!jwk) throw new HttpError(401, "auth", "Unknown signing key.");
  const key = await crypto.subtle.importKey("jwk", jwk, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["verify"]);
  const ok = await crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, b64uToBytes(parts[2]), new TextEncoder().encode(`${parts[0]}.${parts[1]}`));
  if (!ok) throw new HttpError(401, "auth", "Bad token signature.");
  return payload.sub;
}
export function _resetJwksCache() { jwksCache = { at: 0, keys: null }; }

// ---------- Usage / credits ----------
const dayKey = (d = new Date()) => d.toISOString().slice(0, 10);
const limitOf = (env) => parseInt(env.DAILY_CREDITS || "40", 10);
async function usedToday(env, uid, day = dayKey()) {
  if (!env.USAGE) return 0;
  const v = await env.USAGE.get(`u:${uid}:${day}`);
  return v ? parseInt(v, 10) || 0 : 0;
}
async function usageInfo(env, uid, cost = 0) {
  const used = await usedToday(env, uid); const dailyLimit = limitOf(env);
  return { dailyLimit, used, remaining: Math.max(0, dailyLimit - used), cost };
}
async function charge(env, uid, cost) {
  if (!env.USAGE) return;
  const used = (await usedToday(env, uid)) + cost;
  // Best effort: KV is eventually consistent, so concurrent requests can slightly overshoot.
  await env.USAGE.put(`u:${uid}:${dayKey()}`, String(used), { expirationTtl: 60 * 60 * 24 * 40 });
}
async function requireCredits(env, uid, cost) {
  const info = await usageInfo(env, uid, cost);
  if (info.remaining < cost)
    throw new HttpError(429, "quota", `Daily MOTION AI credits used up (${info.used}/${info.dailyLimit}). They reset at 00:00 UTC. This is the app's own limit, separate from provider quotas.`);
  return info;
}

// ---------- Provider calls ----------
async function fetchT(url, init, ms = 45000) {
  const ac = new AbortController(); const t = setTimeout(() => ac.abort(), ms);
  try { return await fetch(url, { ...init, signal: ac.signal }); }
  catch (e) { throw new ProviderError("unavailable", e.name === "AbortError" ? "Provider timed out." : `Network error: ${e.message}`); }
  finally { clearTimeout(t); }
}
function classify(status, body) {
  const msg = (body || "").slice(0, 300);
  if (status === 429) return new ProviderError("rate_limited", `Provider rate limit reached. ${msg}`);
  if (status === 401 || status === 403) return new ProviderError("auth", `Provider rejected the API key. ${msg}`);
  if (status === 404) return new ProviderError("model_unavailable", `Model not available. ${msg}`);
  if (status >= 500) return new ProviderError("unavailable", `Provider is temporarily unavailable (${status}).`);
  return new ProviderError("error", `Provider error ${status}. ${msg}`);
}
function limitHeaders(h) {
  const parts = [];
  for (const [k, label] of [["x-ratelimit-remaining-requests", "requests"], ["x-ratelimit-remaining-tokens", "tokens"]]) {
    const v = h.get(k); if (v) parts.push(`${v} ${label} left`);
  }
  return parts.length ? parts.join(", ") : null;
}

async function callGemini(env, model, system, messages) {
  const contents = messages.map((m) => ({
    role: m.role === "assistant" ? "model" : "user",
    parts: [{ text: m.content || " " }, ...(m.images || []).map((b) => ({ inlineData: { mimeType: "image/jpeg", data: b } }))],
  }));
  const gemini3 = /^gemini-3/.test(model) || model === "gemini-flash-latest";
  const r = await fetchT(`https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent`, {
    method: "POST",
    headers: { "content-type": "application/json", "x-goog-api-key": env.GEMINI_API_KEY },
    body: JSON.stringify({ systemInstruction: { parts: [{ text: system }] }, contents, generationConfig: gemini3
      // Gemini 3.x thinks by default (slow). Minimal thinking keeps replies fast; keep default temperature.
      ? { maxOutputTokens: 4096, thinkingConfig: { thinkingLevel: "MINIMAL" } }
      : { temperature: 0.4, maxOutputTokens: 2048 } }),
  }, 90000);
  if (!r.ok) throw classify(r.status, await r.text());
  const d = await r.json();
  const text = (d.candidates?.[0]?.content?.parts || []).filter((p) => !p.thought).map((p) => p.text || "").join("");
  if (!text) throw new ProviderError("error", "Gemini returned an empty answer (possibly blocked by safety filters).");
  return { text, limits: null };
}

async function callOpenAICompat(url, key, model, system, messages, extra = {}) {
  const msgs = [{ role: "system", content: system }, ...messages.map((m) =>
    m.images?.length
      ? { role: m.role, content: [{ type: "text", text: m.content || " " }, ...m.images.map((b) => ({ type: "image_url", image_url: { url: `data:image/jpeg;base64,${b}` } }))] }
      : { role: m.role, content: m.content || " " })];
  const r = await fetchT(url, {
    method: "POST",
    headers: { authorization: `Bearer ${key}`, "content-type": "application/json", ...extra },
    body: JSON.stringify({ model, messages: msgs, max_tokens: 2048, temperature: 0.4 }),
  });
  if (!r.ok) throw classify(r.status, await r.text());
  const d = await r.json();
  const text = d.choices?.[0]?.message?.content;
  if (!text) throw new ProviderError("error", "Provider returned an empty answer.");
  return { text: typeof text === "string" ? text : JSON.stringify(text), limits: limitHeaders(r.headers) };
}

async function callCloudflare(env, model, system, messages) {
  const msgs = [{ role: "system", content: system }, ...messages.map((m) =>
    m.images?.length
      ? { role: m.role, content: [{ type: "text", text: m.content || " " }, ...m.images.map((b) => ({ type: "image_url", image_url: { url: `data:image/jpeg;base64,${b}` } }))] }
      : { role: m.role, content: m.content || " " })];
  let res;
  try { res = await env.AI.run(model, { messages: msgs, max_tokens: 2048, temperature: 0.4 }); }
  catch (e) {
    const s = String(e.message || e);
    if (/429|rate|limit|quota/i.test(s)) throw new ProviderError("rate_limited", `Workers AI limit reached. ${s.slice(0, 200)}`);
    throw new ProviderError("error", `Workers AI error: ${s.slice(0, 250)}`);
  }
  const text = res?.response ?? res?.choices?.[0]?.message?.content ?? res?.result?.response;
  if (!text) throw new ProviderError("error", "Workers AI returned an empty answer.");
  return { text: typeof text === "string" ? text : JSON.stringify(text), limits: null };
}

async function callProvider(env, id, { system, messages }) {
  const p = PROVIDERS[id]; const model = p.model(env);
  switch (id) {
    case "gemini": return { ...(await callGemini(env, model, system, messages)), model };
    case "groq": return { ...(await callOpenAICompat("https://api.groq.com/openai/v1/chat/completions", env.GROQ_API_KEY, model, system, messages)), model };
    case "huggingface": return { ...(await callOpenAICompat("https://router.huggingface.co/v1/chat/completions", env.HF_API_KEY, model, system, messages)), model };
    case "openrouter": return { ...(await callOpenAICompat("https://openrouter.ai/api/v1/chat/completions", env.OPENROUTER_API_KEY, model, system, messages, { "X-Title": "MOTION AI" })), model };
    case "cloudflare": return { ...(await callCloudflare(env, model, system, messages)), model };
  }
  throw new HttpError(400, "bad_request", "Unknown provider.");
}

async function markLimited(env, id) { if (env.USAGE) await env.USAGE.put(`rl:${id}`, "1", { expirationTtl: 60 }); }
async function isLimited(env, id) { return env.USAGE ? !!(await env.USAGE.get(`rl:${id}`)) : false; }

// ---------- Handlers ----------
async function handleChat(env, uid, body) {
  const messages = Array.isArray(body.messages) ? body.messages.slice(-24) : [];
  if (!messages.length || typeof body.system !== "string") throw new HttpError(400, "bad_request", "messages and system are required.");
  const hasImages = messages.some((m) => m.images?.length);
  const cost = hasImages ? 2 : 1;
  await requireCredits(env, uid, cost);

  const want = body.provider || "auto";
  let order;
  if (want === "auto") {
    order = (hasImages ? AUTO_ORDER_VISION : AUTO_ORDER_TEXT).filter((id) => configured(env, id));
    const free = []; for (const id of order) if (!(await isLimited(env, id))) free.push(id);
    order = free.length ? free : order;
    if (!order.length) throw new HttpError(503, "not_configured", "No AI provider is configured on the backend.");
  } else {
    if (!PROVIDERS[want]) throw new HttpError(400, "bad_request", "Unknown provider.");
    if (!configured(env, want)) throw new HttpError(503, "not_configured", `${PROVIDERS[want].label} is not configured on the backend.`);
    order = [want];
  }
  const tried = []; let lastErr = null;
  for (const id of order) {
    try {
      const out = await callProvider(env, id, { system: body.system, messages });
      await charge(env, uid, cost);
      return json({ text: out.text, provider: id, providerLabel: PROVIDERS[id].label, model: out.model, providerLimits: out.limits, tried, usage: await usageInfo(env, uid, cost) });
    } catch (e) {
      if (!(e instanceof ProviderError)) throw e;
      lastErr = e; tried.push(`${id}:${e.code}`);
      if (e.code === "rate_limited") await markLimited(env, id);
    }
  }
  const status = lastErr.code === "rate_limited" ? 429 : lastErr.code === "auth" || lastErr.code === "model_unavailable" ? 502 : 503;
  throw new HttpError(status, lastErr.code === "rate_limited" ? "provider_rate_limited" : lastErr.code, `${lastErr.message}${tried.length > 1 ? ` (tried: ${tried.join(", ")})` : ""}`);
}

async function toB64(buf) {
  const u8 = buf instanceof Uint8Array ? buf : new Uint8Array(buf);
  let s = ""; for (let i = 0; i < u8.length; i += 0x8000) s += String.fromCharCode.apply(null, u8.subarray(i, i + 0x8000));
  return btoa(s);
}

async function imageEditGemini(env, prompt, imageB64) {
  const model = env.GEMINI_IMAGE_MODEL || "gemini-2.5-flash-image";
  const r = await fetchT(`https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent`, {
    method: "POST",
    headers: { "content-type": "application/json", "x-goog-api-key": env.GEMINI_API_KEY },
    body: JSON.stringify({ contents: [{ parts: [{ text: prompt }, { inlineData: { mimeType: "image/jpeg", data: imageB64 } }] }], generationConfig: { responseModalities: ["TEXT", "IMAGE"] } }),
  }, 90000);
  if (!r.ok) throw classify(r.status, await r.text());
  const d = await r.json(); const parts = d.candidates?.[0]?.content?.parts || [];
  const img = parts.find((p) => p.inlineData?.data || p.inline_data?.data);
  if (!img) throw new ProviderError("error", "Gemini did not return an image (image generation may be unavailable on this key/region).");
  const data = img.inlineData || img.inline_data;
  return { imageBase64: data.data, mime: data.mimeType || data.mime_type || "image/png", text: parts.map((p) => p.text || "").join("").trim(), model };
}

async function imageEditCloudflare(env, prompt, imageB64) {
  const model = "@cf/runwayml/stable-diffusion-v1-5-img2img";
  let res;
  try { res = await env.AI.run(model, { prompt, image_b64: imageB64, strength: 0.55, guidance: 7.5, num_steps: 20 }); }
  catch (e) { throw new ProviderError(/429|limit|quota/i.test(String(e)) ? "rate_limited" : "error", `Workers AI image error: ${String(e.message || e).slice(0, 200)}`); }
  const buf = res instanceof ReadableStream ? await new Response(res).arrayBuffer() : res;
  if (!buf || buf.byteLength === 0) throw new ProviderError("error", "Workers AI returned no image.");
  return { imageBase64: await toB64(buf), mime: "image/png", text: "Restyled with Stable Diffusion img2img (it re-interprets the whole image; it cannot do precise local edits).", model };
}

async function handleImageEdit(env, uid, body) {
  if (!body.prompt || !body.imageBase64) throw new HttpError(400, "bad_request", "prompt and imageBase64 are required.");
  const cost = 5; await requireCredits(env, uid, cost);
  const want = body.provider || "auto";
  const order = (want === "auto" ? ["gemini", "cloudflare"] : [want]).filter((id) => PROVIDERS[id]?.imageEdit && configured(env, id));
  if (!order.length) throw new HttpError(503, "not_configured", "No image-editing provider is configured on the backend.");
  let lastErr; const tried = [];
  for (const id of order) {
    try {
      const out = id === "gemini" ? await imageEditGemini(env, body.prompt, body.imageBase64) : await imageEditCloudflare(env, body.prompt, body.imageBase64);
      await charge(env, uid, cost);
      return json({ ...out, provider: id, providerLabel: PROVIDERS[id].label, usage: await usageInfo(env, uid, cost) });
    } catch (e) { if (!(e instanceof ProviderError)) throw e; lastErr = e; tried.push(`${id}:${e.code}`); }
  }
  throw new HttpError(lastErr.code === "rate_limited" ? 429 : 502, lastErr.code, `${lastErr.message} (tried: ${tried.join(", ")})`);
}

async function pingProvider(env, id) {
  const p = PROVIDERS[id]; const base = { id, label: p.label, model: p.model(env), vision: p.vision, imageEdit: p.imageEdit, video: "sampled frames", free: p.free };
  if (!configured(env, id)) return { ...base, configured: false, state: "not_configured", detail: "No API key on the backend." };
  const t0 = Date.now();
  try {
    const out = await callProvider(env, id, { system: "Reply with the single word OK.", messages: [{ role: "user", content: "ping" }] });
    return { ...base, configured: true, state: "ok", latencyMs: Date.now() - t0, remaining: out.limits };
  } catch (e) {
    if (!(e instanceof ProviderError)) return { ...base, configured: true, state: "error", detail: String(e.message || e) };
    return { ...base, configured: true, state: e.code === "rate_limited" ? "rate_limited" : "error", latencyMs: Date.now() - t0, detail: e.message };
  }
}

async function handleStatus(env) {
  const cached = env.USAGE ? await env.USAGE.get("status:cache") : null;
  if (cached) return json({ providers: JSON.parse(cached), cached: true });
  const providers = await Promise.all(Object.keys(PROVIDERS).map((id) => pingProvider(env, id)));
  if (env.USAGE) await env.USAGE.put("status:cache", JSON.stringify(providers), { expirationTtl: 60 });
  return json({ providers, cached: false });
}

async function handleUsage(env, uid) {
  const info = await usageInfo(env, uid); const history = [];
  for (let i = 0; i < 7; i++) {
    const d = new Date(Date.now() - i * 86400_000); const day = dayKey(d);
    history.push({ day, used: await usedToday(env, uid, day) });
  }
  return json({ ...info, history });
}

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS });
    const url = new URL(request.url);
    try {
      if (url.pathname === "/health") return json({ ok: true, providers: Object.fromEntries(Object.keys(PROVIDERS).map((id) => [id, configured(env, id)])) });
      const auth = request.headers.get("authorization") || "";
      if (!auth.startsWith("Bearer ")) throw new HttpError(401, "auth", "Missing credentials.");
      const uid = await verifyFirebaseToken(auth.slice(7), env);
      if (request.method === "GET" && url.pathname === "/v1/status") return await handleStatus(env);
      if (request.method === "GET" && url.pathname === "/v1/usage") return await handleUsage(env, uid);
      if (request.method === "POST" && url.pathname === "/v1/chat") return await handleChat(env, uid, await request.json());
      if (request.method === "POST" && url.pathname === "/v1/image-edit") return await handleImageEdit(env, uid, await request.json());
      throw new HttpError(404, "not_found", "Unknown endpoint.");
    } catch (e) {
      if (e instanceof HttpError) return json({ error: e.message, code: e.code }, e.status);
      return json({ error: `Internal error: ${e.message || e}`, code: "internal" }, 500);
    }
  },
};
