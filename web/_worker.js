// 출시 알림 메일 신청을 받는다. Cloudflare Pages에 D1 데이터베이스를 DB라는 이름으로 연결해야 저장된다.
const tries = new Map();
const reply = (ok, status) => Response.json({ok}, {status, headers: {'cache-control': 'no-store'}});

async function signup(req, env) {
  if (req.method !== 'POST') return reply(false, 405);
  const from = req.headers.get('origin');
  if (from && new URL(from).host !== new URL(req.url).host) return reply(false, 403);
  // 같은 곳에서 10분에 5번까지만. 주소는 메모리에만 두고 저장하지 않는다.
  const ip = req.headers.get('cf-connecting-ip') || '', now = Date.now();
  if (tries.size > 5000) tries.clear();
  const recent = (tries.get(ip) || []).filter(t => now - t < 6e5);
  if (recent.length >= 5) return reply(false, 429);
  tries.set(ip, [...recent, now]);

  let body;
  try { body = await req.json(); } catch { return reply(false, 400); }
  const email = String(body?.email ?? '').trim().toLowerCase(), lang = String(body?.lang ?? '');
  if (email.length > 254 || !/^[^\s@<>"',;]+@[^\s@<>"',;]+\.[^\s@<>"',;]{2,}$/.test(email) || body.agree !== true) return reply(false, 400);
  if (!/^(ko|en|ja|es|de|pt-BR|zh-Han[st])$/.test(lang)) return reply(false, 400);
  if (!env.DB) return reply(false, 503);
  try {
    await env.DB.prepare('CREATE TABLE IF NOT EXISTS emails (email TEXT PRIMARY KEY, lang TEXT NOT NULL, agreed_at TEXT NOT NULL)').run();
    await env.DB.prepare('INSERT OR IGNORE INTO emails VALUES (?, ?, ?)').bind(email, lang, new Date(now).toISOString()).run();
  } catch { return reply(false, 503); }
  return reply(true, 200);
}

export default {
  fetch: (req, env) => new URL(req.url).pathname === '/api/notify' ? signup(req, env) : env.ASSETS.fetch(req)
};
