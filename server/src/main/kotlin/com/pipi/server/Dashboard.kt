package com.pipi.server

import com.pipi.shared.Api
import com.pipi.shared.DashboardEventDto
import com.pipi.shared.PipiJson
import io.ktor.http.ContentType
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.sse.sse
import io.ktor.sse.ServerSentEvent
import kotlinx.coroutines.flow.collect

fun Route.dashboardRoutes(registry: PresenceRegistry) {

    get("/") {
        call.respondText(DASHBOARD_HTML, ContentType.Text.Html)
    }

    get(Api.DASHBOARD) {
        call.respondText(DASHBOARD_HTML, ContentType.Text.Html)
    }

    get(Api.DASHBOARD_STATE) {
        call.respond(registry.snapshot())
    }

    sse(Api.DASHBOARD_EVENTS) {
        // Send a snapshot first so the page can render without a second request.
        send(ServerSentEvent(data = PipiJson.encodeToString(com.pipi.shared.DashboardStateDto.serializer(), registry.snapshot()), event = "state"))
        registry.eventFlow.collect { evt: DashboardEventDto ->
            send(ServerSentEvent(data = PipiJson.encodeToString(DashboardEventDto.serializer(), evt), event = "log"))
            if (evt.kind in STATE_CHANGING_KINDS) {
                send(ServerSentEvent(data = PipiJson.encodeToString(com.pipi.shared.DashboardStateDto.serializer(), registry.snapshot()), event = "state"))
            }
        }
    }
}

private val STATE_CHANGING_KINDS = setOf(
    "register", "update", "offline", "timeout",
    "friend_request", "friend_accept", "friend_reject", "friend_cancel",
)

private val DASHBOARD_HTML = """
<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Pipi presence server</title>
<style>
  :root {
    --bg: #0f1115; --panel: #171a21; --panel2: #1e222b; --border: #2a2f3a;
    --text: #e6e8ee; --muted: #8b93a7; --accent: #7c9cff; --ok: #4ade80; --warn: #fbbf24; --bad: #f87171;
    font-family: ui-sans-serif, system-ui, -apple-system, "Segoe UI", Roboto, sans-serif;
  }
  * { box-sizing: border-box; }
  body { margin: 0; background: var(--bg); color: var(--text); }
  header { display: flex; align-items: center; gap: 16px; padding: 14px 20px; border-bottom: 1px solid var(--border); background: var(--panel); position: sticky; top: 0; }
  header h1 { font-size: 16px; margin: 0; letter-spacing: .3px; }
  header .pill { font-size: 12px; color: var(--muted); padding: 3px 10px; border: 1px solid var(--border); border-radius: 999px; }
  header .pill b { color: var(--text); }
  #conn { margin-left: auto; font-size: 12px; }
  #conn.on { color: var(--ok); } #conn.off { color: var(--bad); }
  main { display: grid; grid-template-columns: 1.1fr .9fr; gap: 16px; padding: 16px 20px; }
  @media (max-width: 1000px) { main { grid-template-columns: 1fr; } }
  section { background: var(--panel); border: 1px solid var(--border); border-radius: 12px; overflow: hidden; }
  section h2 { font-size: 13px; text-transform: uppercase; letter-spacing: .6px; color: var(--muted); margin: 0; padding: 12px 16px; border-bottom: 1px solid var(--border); display: flex; justify-content: space-between; }
  table { width: 100%; border-collapse: collapse; font-size: 13px; }
  th, td { text-align: left; padding: 8px 12px; border-bottom: 1px solid var(--border); white-space: nowrap; }
  th { color: var(--muted); font-weight: 500; font-size: 12px; }
  tr:last-child td { border-bottom: 0; }
  td.mono, .mono { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
  .status { font-size: 11px; padding: 2px 8px; border-radius: 999px; border: 1px solid var(--border); }
  .status.DISCOVERABLE { color: var(--ok); border-color: #1f5133; }
  .status.PRIVATE { color: var(--muted); }
  .empty { padding: 20px 16px; color: var(--muted); font-size: 13px; }
  #log { height: 60vh; overflow: auto; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 12px; padding: 8px 0; }
  .line { padding: 3px 16px; display: grid; grid-template-columns: 80px 110px 1fr; gap: 10px; }
  .line:hover { background: var(--panel2); }
  .line .t { color: var(--muted); }
  .line .k { color: var(--accent); }
  .line.k-reject .k, .line.k-timeout .k, .line.k-offline .k, .line.k-friend_cancel .k, .line.k-friend_reject .k { color: var(--bad); }
  .line.k-register .k, .line.k-friend_accept .k { color: var(--ok); }
  .line.k-friend_request .k, .line.k-update .k { color: var(--warn); }
  .counters { display: flex; flex-wrap: wrap; gap: 8px; padding: 12px 16px; }
  .counter { background: var(--panel2); border: 1px solid var(--border); border-radius: 8px; padding: 6px 10px; font-size: 12px; }
  .counter b { display: block; font-size: 16px; }
  .stack { display: grid; gap: 16px; }
</style>
</head>
<body>
<header>
  <h1>Pipi presence server</h1>
  <span class="pill">online <b id="online">0</b></span>
  <span class="pill">pending requests <b id="pendingCount">0</b></span>
  <span class="pill">uptime <b id="uptime">-</b></span>
  <span id="conn" class="off">disconnected</span>
</header>
<main>
  <div class="stack">
    <section>
      <h2>Connected users <span id="usersUpdated"></span></h2>
      <div id="users"><div class="empty">Nobody online.</div></div>
    </section>
    <section>
      <h2>Pending friend requests</h2>
      <div id="pending"><div class="empty">None.</div></div>
    </section>
    <section>
      <h2>Counters</h2>
      <div id="counters" class="counters"></div>
    </section>
  </div>
  <section>
    <h2>Live log <span id="logCount"></span></h2>
    <div id="log"></div>
  </section>
</main>
<script>
  const el = (id) => document.getElementById(id);
  const fmtTime = (ms) => new Date(ms).toLocaleTimeString([], { hour12: false });
  const ago = (ms, now) => { const s = Math.max(0, Math.round((now - ms) / 1000)); return s < 60 ? s + 's ago' : Math.round(s / 60) + 'm ago'; };
  const esc = (s) => String(s).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
  let startedAt = 0, logCount = 0;

  function renderState(st) {
    startedAt = st.startedAt;
    el('online').textContent = st.users.length;
    el('pendingCount').textContent = st.pending.length;
    el('usersUpdated').textContent = fmtTime(st.serverTime);
    if (!st.users.length) {
      el('users').innerHTML = '<div class="empty">Nobody online.</div>';
    } else {
      el('users').innerHTML = '<table><thead><tr><th>User</th><th>Fingerprint</th><th>Endpoint</th><th>Status</th><th>Last seen</th><th>Connected</th></tr></thead><tbody>' +
        st.users.map(u => '<tr><td>' + esc(u.username) + '</td><td class="mono">#' + esc(u.fingerprint) + '</td><td class="mono">' + esc(u.ip) + ':' + u.port +
          '</td><td><span class="status ' + esc(u.status) + '">' + esc(u.status.toLowerCase()) + '</span></td><td>' + ago(u.lastSeen, st.serverTime) + '</td><td>' + fmtTime(u.connectedAt) + '</td></tr>').join('') +
        '</tbody></table>';
    }
    if (!st.pending.length) {
      el('pending').innerHTML = '<div class="empty">None.</div>';
    } else {
      el('pending').innerHTML = '<table><thead><tr><th>Id</th><th>From</th><th>To</th><th>Created</th></tr></thead><tbody>' +
        st.pending.map(p => '<tr><td class="mono">' + esc(p.requestId) + '</td><td>' + esc(p.from) + '</td><td>' + esc(p.to) + '</td><td>' + fmtTime(p.createdAt) + '</td></tr>').join('') +
        '</tbody></table>';
    }
    el('counters').innerHTML = Object.entries(st.counters).sort().map(([k, v]) => '<div class="counter">' + esc(k) + '<b>' + v + '</b></div>').join('') || '<div class="empty">No activity yet.</div>';
    if (!el('log').childElementCount) st.recentEvents.forEach(appendLog);
  }

  function appendLog(e) {
    const log = el('log');
    const atBottom = log.scrollTop + log.clientHeight >= log.scrollHeight - 20;
    const div = document.createElement('div');
    div.className = 'line k-' + e.kind;
    div.innerHTML = '<span class="t">' + fmtTime(e.timestamp) + '</span><span class="k">' + esc(e.kind) + '</span><span>' + esc(e.message) + '</span>';
    log.appendChild(div);
    while (log.childElementCount > 500) log.removeChild(log.firstChild);
    logCount++;
    el('logCount').textContent = logCount + ' events';
    if (atBottom) log.scrollTop = log.scrollHeight;
  }

  function connect() {
    const es = new EventSource('${Api.DASHBOARD_EVENTS}');
    es.onopen = () => { el('conn').textContent = 'live'; el('conn').className = 'on'; };
    es.onerror = () => { el('conn').textContent = 'reconnecting…'; el('conn').className = 'off'; };
    es.addEventListener('state', (ev) => renderState(JSON.parse(ev.data)));
    es.addEventListener('log', (ev) => appendLog(JSON.parse(ev.data)));
  }

  async function poll() {
    try { const r = await fetch('${Api.DASHBOARD_STATE}'); if (r.ok) renderState(await r.json()); } catch (_) {}
  }

  setInterval(() => {
    if (startedAt) { const s = Math.round((Date.now() - startedAt) / 1000); el('uptime').textContent = s < 3600 ? Math.floor(s / 60) + 'm ' + (s % 60) + 's' : Math.floor(s / 3600) + 'h ' + Math.floor((s % 3600) / 60) + 'm'; }
  }, 1000);
  setInterval(poll, 5000);
  connect();
  poll();
</script>
</body>
</html>
""".trimIndent()
