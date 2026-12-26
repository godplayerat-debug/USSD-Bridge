// USSD Bridge v2 — public, multi-user. Each phone pairs with its own laptop(s).
// Phone: POST /pair/new -> {key, code}; POST /pair/code -> {code}; POST /unpair; GET /poll; POST /ack; GET /me
// Laptop: POST /pair/claim {code} -> {key}; POST /send; GET /status; GET /results; POST /logout
// Auth: header x-key. Only SHA-256 hashes of keys and pairing codes are stored. D1 binding: DB.
const REQ_TTL = 120e3, HOUR = 3600e3, CODE_TTL = 10 * 60e3, MAX_PENDING = 10;
const ALPHA = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"; // no 0/O/1/I

export default {
  async fetch(req, env) {
    const url = new URL(req.url), p = url.pathname, m = req.method;
    if (m === "GET" && p === "/") return new Response(DASHBOARD, { headers: HTML });
    try {
      await schema(env);
      const ip = await sha(req.headers.get("cf-connecting-ip") || "?");
      const now = Date.now();

      if (m === "POST" && p === "/pair/new") {
        if (await hits(env, ip, "new", now) > 20) return json({ error: "rate limit" }, 429);
        const pair = rnd(16), key = rnd(32), code = newCode();
        let dev = "";
        for (let i = 0; i < 5 && !dev; i++) {
          const d = String(100000000 + (crypto.getRandomValues(new Uint32Array(1))[0] % 900000000));
          if (!await env.DB.prepare("SELECT 1 FROM devs WHERE dev=?").bind(d).first()) dev = d;
        }
        await env.DB.batch([
          env.DB.prepare("INSERT INTO devs(dev,pair) VALUES(?,?)").bind(dev, pair),
          env.DB.prepare("INSERT INTO pairs(id,code_h,code_exp,created) VALUES(?,?,?,?)").bind(pair, await sha(code), now + CODE_TTL, now),
          env.DB.prepare("INSERT INTO keys(h,pair,role,created) VALUES(?,?,?,?)").bind(await sha(key), pair, "phone", now),
          hit(env, ip, "new", now)]);
        return json({ key, id: fmtDev(dev), code: fmt(code), expires_in: CODE_TTL / 1000 });
      }
      // AnyDesk-style: laptop asks by phone ID, phone accepts, laptop polls /pair/wait
      if (m === "POST" && p === "/pair/request") {
        if (await hits(env, ip, "req", now) > 15) return json({ error: "rate limit" }, 429);
        const body = await req.json().catch(() => ({}));
        const dev = String(body.id || "").replace(/\D/g, "");
        await hit(env, ip, "req", now).run();
        const d = dev.length === 9 && await env.DB.prepare("SELECT pair FROM devs WHERE dev=?").bind(dev).first();
        if (!d) return json({ error: "no such device" }, 404);
        const pend = await env.DB.prepare("SELECT COUNT(*) n FROM reqs WHERE pair=? AND state='wait' AND ts>?").bind(d.pair, now - REQ_TTL).first();
        if (pend.n >= 3) return json({ error: "busy" }, 429);
        const id = rnd(9), secret = rnd(24);
        const name = String(body.name || "").replace(/[^\p{L}\p{N} ._-]/gu, "").slice(0, 30) || "لپ‌تاپ";
        await env.DB.prepare("INSERT INTO reqs(id,pair,s_h,name,ts,state) VALUES(?,?,?,?,?,'wait')").bind(id, d.pair, await sha(secret), name, now).run();
        return json({ req: id, secret, expires_in: REQ_TTL / 1000 });
      }
      if (m === "POST" && p === "/pair/wait") {
        const b = await req.json().catch(() => ({}));
        const r = await env.DB.prepare("SELECT state, key, ts FROM reqs WHERE id=? AND s_h=?").bind(String(b.req || ""), await sha(String(b.secret || ""))).first();
        if (!r) return json({ state: "gone" }, 404);
        if (r.state === "ok") { await env.DB.prepare("DELETE FROM reqs WHERE id=?").bind(String(b.req)).run(); return json({ state: "ok", key: r.key }); }
        if (r.state === "wait" && r.ts < now - REQ_TTL) return json({ state: "expired" });
        return json({ state: r.state });
      }
      if (m === "POST" && p === "/pair/claim") {
        if (await hits(env, ip, "claim", now) > 30) return json({ error: "rate limit" }, 429);
        const body = await req.json().catch(() => ({}));
        const code = String(body.code || "").toUpperCase().replace(/[^0-9A-Z]/g, "");
        await hit(env, ip, "claim", now).run();
        const row = code.length === 10 && await env.DB.prepare(
          "SELECT id FROM pairs WHERE code_h=? AND code_exp>?").bind(await sha(code), now).first();
        if (!row) return json({ error: "bad or expired code" }, 403);
        const key = rnd(32);
        await env.DB.batch([
          env.DB.prepare("UPDATE pairs SET code_h=NULL, code_exp=0 WHERE id=?").bind(row.id), // one-time
          env.DB.prepare("INSERT INTO keys(h,pair,role,created) VALUES(?,?,?,?)").bind(await sha(key), row.id, "laptop", now)]);
        return json({ key });
      }

      const k = req.headers.get("x-key") || "";
      const me = k.length >= 20 && await env.DB.prepare("SELECT pair, role FROM keys WHERE h=?").bind(await sha(k)).first();
      if (!me) return json({ error: "unauthorized" }, 401);
      const phone = me.role === "phone", laptop = me.role === "laptop";

      if (m === "GET" && p === "/me") {
        const n = await env.DB.prepare("SELECT COUNT(*) n FROM keys WHERE pair=? AND role='laptop'").bind(me.pair).first();
        const d = phone ? await env.DB.prepare("SELECT dev FROM devs WHERE pair=?").bind(me.pair).first() : null;
        return json({ role: me.role, laptops: n.n, id: d ? fmtDev(d.dev) : undefined });
      }
      if (phone && m === "POST" && p === "/pair/code") {
        const code = newCode();
        await env.DB.prepare("UPDATE pairs SET code_h=?, code_exp=? WHERE id=?").bind(await sha(code), now + CODE_TTL, me.pair).run();
        return json({ code: fmt(code), expires_in: CODE_TTL / 1000 });
      }
      if (phone && m === "POST" && p === "/pair/answer") {
        const b = await req.json().catch(() => ({}));
        const r = await env.DB.prepare("SELECT id FROM reqs WHERE id=? AND pair=? AND state='wait' AND ts>?").bind(String(b.req || ""), me.pair, now - REQ_TTL).first();
        if (!r) return json({ error: "expired" }, 410);
        if (!b.accept) { await env.DB.prepare("UPDATE reqs SET state='no' WHERE id=?").bind(r.id).run(); return json({ ok: true }); }
        const key = rnd(32);
        await env.DB.batch([
          env.DB.prepare("UPDATE reqs SET state='ok', key=? WHERE id=?").bind(key, r.id),
          env.DB.prepare("INSERT INTO keys(h,pair,role,created) VALUES(?,?,?,?)").bind(await sha(key), me.pair, "laptop", now)]);
        return json({ ok: true });
      }
      if (phone && m === "POST" && p === "/unpair") {
        const r = await env.DB.batch([
          env.DB.prepare("DELETE FROM keys WHERE pair=? AND role='laptop'").bind(me.pair),
          env.DB.prepare("DELETE FROM jobs WHERE pair=?").bind(me.pair),
          env.DB.prepare("DELETE FROM reqs WHERE pair=?").bind(me.pair),
          env.DB.prepare("UPDATE pairs SET code_h=NULL, code_exp=0 WHERE id=?").bind(me.pair)]);
        return json({ ok: true, removed: r[0].meta.changes });
      }
      if (phone && m === "GET" && p === "/poll") {
        const pr = await env.DB.prepare("SELECT id, name FROM reqs WHERE pair=? AND state='wait' AND ts>? ORDER BY ts LIMIT 1").bind(me.pair, now - REQ_TTL).first();
        const job = await env.DB.prepare(
          "SELECT id, code, ts FROM jobs WHERE pair=? AND done IS NULL AND ts>? ORDER BY ts LIMIT 1").bind(me.pair, now - HOUR).first();
        return json(Object.assign({}, job || {}, pr ? { pair_req: pr } : {}));
      }
      if (phone && m === "POST" && p === "/ack") {
        const b = await req.json().catch(() => ({}));
        await env.DB.prepare("UPDATE jobs SET done=?, result=?, open=? WHERE id=? AND pair=?")
          .bind(now, String(b.result || "").slice(0, 1000), b.open ? 1 : 0, String(b.id || ""), me.pair).run();
        return json({ ok: true });
      }
      if (laptop && m === "POST" && p === "/send") {
        const b = await req.json().catch(() => ({}));
        // a new code, a reply to an open USSD menu ("R:2"), or cancel the open menu ("X")
        let code = typeof b.code === "string" ? b.code.trim() : "";
        if (b.cancel === true) code = "X";
        else if (typeof b.reply === "string") {
          const r = b.reply.trim();
          if (!/^[0-9*#+]{1,20}$/.test(r)) return json({ error: "bad reply" }, 400);
          code = "R:" + r;
        } else if (!/^[*#][*#0-9+]{1,30}#$/.test(code)) return json({ error: "bad code" }, 400);
        const n = await env.DB.prepare("SELECT COUNT(*) n FROM jobs WHERE pair=? AND done IS NULL AND ts>?").bind(me.pair, now - HOUR).first();
        if (n.n >= MAX_PENDING) return json({ error: "queue full" }, 429);
        const id = rnd(9);
        await env.DB.batch([
          env.DB.prepare("INSERT INTO jobs(id,pair,code,ts) VALUES(?,?,?,?)").bind(id, me.pair, code, now),
          env.DB.prepare("DELETE FROM jobs WHERE pair=? AND ts<?").bind(me.pair, now - 24 * HOUR)]);
        return json({ ok: true, id });
      }
      if (laptop && m === "GET" && p === "/status") {
        const n = await env.DB.prepare("SELECT COUNT(*) n FROM jobs WHERE pair=? AND done IS NULL AND ts>?").bind(me.pair, now - HOUR).first();
        return json({ queued: n.n });
      }
      if (laptop && m === "GET" && p === "/results") {
        const r = await env.DB.prepare(
          "SELECT id, code, result, open, done AS ts FROM jobs WHERE pair=? AND done IS NOT NULL ORDER BY done DESC LIMIT 10").bind(me.pair).all();
        return json({ results: r.results });
      }
      if (m === "POST" && p === "/logout") {
        await env.DB.prepare("DELETE FROM keys WHERE h=?").bind(await sha(k)).run();
        return json({ ok: true });
      }
      return json({ error: "not found" }, 404);
    } catch (e) {
      return json({ error: "server error" }, 500);
    }
  }
};

let ready = false;
async function schema(env) {
  if (ready) return;
  await env.DB.batch([
    "CREATE TABLE IF NOT EXISTS pairs(id TEXT PRIMARY KEY, code_h TEXT, code_exp INT, created INT)",
    "CREATE INDEX IF NOT EXISTS pairs_code ON pairs(code_h)",
    "CREATE TABLE IF NOT EXISTS keys(h TEXT PRIMARY KEY, pair TEXT, role TEXT, created INT)",
    "CREATE INDEX IF NOT EXISTS keys_pair ON keys(pair)",
    "CREATE TABLE IF NOT EXISTS jobs(id TEXT PRIMARY KEY, pair TEXT, code TEXT, ts INT, done INT, result TEXT, open INT)",
    "CREATE INDEX IF NOT EXISTS jobs_pair ON jobs(pair, done, ts)",
    "CREATE TABLE IF NOT EXISTS hits(ip TEXT, kind TEXT, ts INT)",
    "CREATE TABLE IF NOT EXISTS devs(dev TEXT PRIMARY KEY, pair TEXT)",
    "CREATE TABLE IF NOT EXISTS reqs(id TEXT PRIMARY KEY, pair TEXT, s_h TEXT, name TEXT, ts INT, state TEXT, key TEXT)",
    "CREATE INDEX IF NOT EXISTS reqs_pair ON reqs(pair, state, ts)",
    "CREATE INDEX IF NOT EXISTS hits_ip ON hits(ip, kind, ts)"].map(s => env.DB.prepare(s)));
  ready = true;
}
function hit(env, ip, kind, now) { return env.DB.prepare("INSERT INTO hits VALUES(?,?,?)").bind(ip, kind, now); }
async function hits(env, ip, kind, now) {
  await env.DB.batch([env.DB.prepare("DELETE FROM hits WHERE ts<?").bind(now - HOUR), env.DB.prepare("DELETE FROM reqs WHERE ts<?").bind(now - HOUR)]);
  return (await env.DB.prepare("SELECT COUNT(*) n FROM hits WHERE ip=? AND kind=? AND ts>?").bind(ip, kind, now - HOUR).first()).n;
}
function rnd(n) { const b = crypto.getRandomValues(new Uint8Array(n)); return btoa(String.fromCharCode(...b)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=/g, ""); }
function newCode() { const b = crypto.getRandomValues(new Uint8Array(10)); return [...b].map(x => ALPHA[x & 31]).join(""); }
function fmtDev(d) { return d.slice(0, 3) + " " + d.slice(3, 6) + " " + d.slice(6); }
function fmt(c) { return c.slice(0, 5) + "-" + c.slice(5); }
async function sha(s) { const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)); return [...new Uint8Array(d)].map(x => x.toString(16).padStart(2, "0")).join(""); }
const HTML = { "content-type": "text/html; charset=utf-8", "x-frame-options": "DENY", "referrer-policy": "no-referrer" };
function json(obj, status = 200) { return new Response(JSON.stringify(obj), { status, headers: { "content-type": "application/json", "cache-control": "no-store" } }); }

const DASHBOARD = `<!doctype html><html lang="fa" dir="rtl"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>USSD Bridge</title>
<style>body{font-family:Tahoma,sans-serif;background:#111;color:#eee;max-width:520px;margin:24px auto;padding:16px}
input,button{width:100%;padding:16px;margin:8px 0;font-size:18px;border-radius:12px;border:1px solid #444;box-sizing:border-box}
input{background:#1c1c1c;color:#eee;text-align:center;direction:ltr}
button{background:#2e7d32;color:#fff;border:0;cursor:pointer}.gray{background:#37474f}
.presets{display:grid;grid-template-columns:1fr 1fr;gap:8px}.presets button{background:#263238;font-size:15px;padding:12px}
#msg{text-align:center;min-height:24px;color:#9ccc65}.hide{display:none}</style></head><body>
<h2 style="text-align:center">اجرای کد USSD روی گوشی</h2>
<div id="pair" class="hide"><p>شناسه گوشی (در برنامه گوشی نوشته شده):</p>
<input id="dev" placeholder="123 456 789" inputmode="numeric" autocomplete="off"><button onclick="ask()">اتصال</button>
<details><summary style="color:#aaa">یا با کد جفت‌سازی</summary>
<input id="pcode" placeholder="XXXXX-XXXXX" autocomplete="off"><button class="gray" onclick="claim()">جفت کردن با کد</button></details></div>
<div id="main" class="hide">
<input id="code" placeholder="*123#" inputmode="tel">
<button onclick="send(document.getElementById('code').value)">ارسال به گوشی</button>
<div class="presets"><button onclick="send('*123#')">*123#</button><button onclick="send('*140#')">*140#</button>
<button onclick="send('*555#')">*555#</button><button onclick="send('*141#')">*141#</button></div>
<div id="menu" class="hide" style="border:1px solid #2e7d32;border-radius:12px;padding:12px;margin:12px 0">
<div id="mtext" style="white-space:pre-wrap;font-size:16px"></div>
<input id="reply" placeholder="شماره گزینه" inputmode="tel"><button onclick="reply()">ارسال پاسخ</button>
<button class="gray" onclick="cancelMenu()">بستن منو</button></div>
<p id="status" style="text-align:center;color:#aaa"></p><h3>نتیجه‌ها</h3>
<div id="res" style="white-space:pre-wrap;font-size:15px"></div>
<button class="gray" onclick="logout()">قطع جفت این مرورگر</button></div>
<p id="msg"></p>
<script>
let key=localStorage.getItem('ukey')||'';
const $=id=>document.getElementById(id),msg=t=>$('msg').textContent=t;
function view(){$('pair').className=key?'hide':'';$('main').className=key?'':'hide';if(key)status()}
async function api(path,opt={}){opt.headers={'x-key':key,'content-type':'application/json'};
 const r=await fetch(path,opt);if(r.status==401&&key){key='';localStorage.removeItem('ukey');view();throw new Error('unpaired')}
 if(!r.ok)throw new Error(r.status);return r.json()}
async function ask(){try{const r=await api('/pair/request',{method:'POST',body:JSON.stringify({id:$('dev').value,name:'کامپیوتر'})});
 msg('روی گوشی «قبول» را بزنید...');for(let i=0;i<60;i++){await new Promise(z=>setTimeout(z,2000));
 const w=await fetch('/pair/wait',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({req:r.req,secret:r.secret})}).then(x=>x.json());
 if(w.state=='ok'){key=w.key;localStorage.setItem('ukey',key);msg('وصل شد');view();return}
 if(w.state!='wait'){msg(w.state=='no'?'گوشی رد کرد':'زمان تمام شد');return}}msg('زمان تمام شد')}
 catch(e){msg(e.message=='404'?'شناسه پیدا نشد':'خطا')}}
async function claim(){try{const r=await api('/pair/claim',{method:'POST',body:JSON.stringify({code:$('pcode').value})});
 key=r.key;localStorage.setItem('ukey',key);msg('جفت شد');view()}catch(e){msg('کد اشتباه یا منقضی است')}}
async function send(code){try{await api('/send',{method:'POST',body:JSON.stringify({code})});msg('فرستاده شد: '+code);status()}
 catch(e){msg(e.message=='400'?'کد نامعتبر است':'خطا در ارسال')}}
async function reply(){const v=$('reply').value;$('reply').value='';try{await api('/send',{method:'POST',body:JSON.stringify({reply:v})});msg('پاسخ فرستاده شد: '+v);$('menu').className='hide'}catch(e){msg('پاسخ نامعتبر')}}
async function cancelMenu(){try{await api('/send',{method:'POST',body:JSON.stringify({cancel:true})});$('menu').className='hide'}catch(e){}}
async function logout(){try{await api('/logout',{method:'POST'})}catch(e){}key='';localStorage.removeItem('ukey');view()}
async function status(){if(!key)return;try{const s=await api('/status');$('status').textContent='در صف: '+s.queued;
 const r=await api('/results');const top=r.results[0];
 if(top&&top.open&&s.queued==0){$('menu').className='';$('mtext').textContent=top.result}else $('menu').className='hide';$('res').textContent=r.results.map(x=>new Date(x.ts).toLocaleTimeString('fa-IR')+'  '+(x.code=='X'?'بستن منو':x.code.replace(/^R:/,'پاسخ '))+'\\n'+x.result).join('\\n\\n')}catch(e){}}
view();setInterval(status,4000);
</script></body></html>`;
