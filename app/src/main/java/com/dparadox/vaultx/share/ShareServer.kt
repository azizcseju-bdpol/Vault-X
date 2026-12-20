package com.dparadox.vaultx.share

import com.dparadox.vaultx.data.files.FileOps
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.http.content.*
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class LinkState(
    val id: String, val roots: List<File>, val username: String?, val password: String?, val expiresAt: Long, val port: Int
) {
    @Volatile var paused = false
    @Volatile var localUrl = ""
    @Volatile var tunnelUrl: String? = null
    @Volatile var status = "starting"
    val failed = AtomicInteger(0)
    val traffic = AtomicLong(0)
    val sessions: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val recentIps = ConcurrentHashMap<String, Long>()
    var server: ApplicationEngine? = null
}

/** One embedded Ktor (CIO) server per share link: own port, password, expiry, folder and logs. */
object ShareServer {
    private const val COOKIE = "vx_s"
    private const val MAX_FAILS = 3

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun enc(seg: String) = URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
    private fun href(prefix: String, rel: String) = prefix + rel.split('/').joinToString("/") { enc(it) }

    private fun relOf(s: LinkState, f: File): String {
        val c = f.canonicalPath
        // a symlink that points outside the shared folder must not crash the listing (resolve() refuses to serve it)
        val root = s.roots.firstOrNull { c == it.canonicalPath || c.startsWith(it.canonicalPath + File.separator) }
            ?: return (s.roots.firstOrNull { f.path.startsWith(it.path + File.separator) }?.let { it.name + f.path.removePrefix(it.path) } ?: f.name)
        return root.name + c.removePrefix(root.canonicalPath).replace(File.separatorChar, '/')
    }

    private fun resolve(s: LinkState, rel: String): File? {
        val parts = rel.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val root = s.roots.firstOrNull { it.name == parts[0] } ?: return null
        var f = root
        for (p in parts.drop(1)) { if (p == "..") return null; f = File(f, p) }
        val rc = root.canonicalPath; val fc = f.canonicalPath
        return if ((fc == rc || fc.startsWith(rc + File.separator)) && f.exists()) f else null
    }

    // ---------------------------------------------------------------------------------------------------------
    // Web UI for the share link (same visual language as assets/login.html: black, grid + glow, Inter / mono labels)
    // ---------------------------------------------------------------------------------------------------------
    private const val CSS = """
        :root{--bg:#0a0a0a;--card:#111;--field:#0c0c0c;--line:rgba(255,255,255,.09);--line-strong:rgba(255,255,255,.45);
          --text:#f4f4f4;--muted:#8b8b8b;--ok:#4ade80;--danger:#ff6b6b;
          --sans:"Inter",system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;
          --display:"Inter Tight","Inter",system-ui,sans-serif;
          --mono:"JetBrains Mono",ui-monospace,SFMono-Regular,Menlo,monospace}
        *{box-sizing:border-box;margin:0;padding:0}
        html{scroll-behavior:smooth}
        body{background:var(--bg);color:var(--text);font-family:var(--sans);-webkit-font-smoothing:antialiased;
          -webkit-tap-highlight-color:transparent;min-height:100dvh;overflow-x:hidden}
        a{color:inherit;text-decoration:none}
        .grid{position:fixed;inset:0;z-index:0;pointer-events:none;
          background-image:linear-gradient(rgba(255,255,255,.045) 1px,transparent 1px),linear-gradient(90deg,rgba(255,255,255,.045) 1px,transparent 1px);
          background-size:64px 64px;-webkit-mask-image:radial-gradient(ellipse 80% 60% at 50% 20%,#000 30%,transparent 100%);
          mask-image:radial-gradient(ellipse 80% 60% at 50% 20%,#000 30%,transparent 100%)}
        .glow{position:fixed;top:-25%;left:50%;width:120vmin;height:70vmin;transform:translateX(-50%);
          background:radial-gradient(closest-side,rgba(255,255,255,.07),transparent);z-index:0;pointer-events:none}

        /* top bar */
        .top{position:sticky;top:0;z-index:20;backdrop-filter:blur(18px) saturate(1.2);-webkit-backdrop-filter:blur(18px) saturate(1.2);
          background:rgba(10,10,10,.72);border-bottom:1px solid var(--line);padding-top:env(safe-area-inset-top)}
        .top-in{max-width:880px;margin:0 auto;height:58px;padding:0 20px;display:flex;align-items:center;justify-content:space-between}
        .logo{display:flex;align-items:center;gap:10px;font-family:var(--display);font-weight:800;font-size:21px;letter-spacing:-.045em}
        .logo i{display:grid;place-items:center;width:30px;height:30px;border-radius:10px;background:#fff;color:#0a0a0a}
        .logo i svg{width:16px;height:16px;stroke:currentColor;stroke-width:2.6;fill:none;stroke-linecap:round}
        .status{display:inline-flex;align-items:center;gap:8px;font-family:var(--mono);font-size:10.5px;letter-spacing:.14em;text-transform:uppercase;color:var(--muted)}
        .status i{width:7px;height:7px;border-radius:50%;background:var(--ok);box-shadow:0 0 0 0 rgba(74,222,128,.6);animation:pulse 2.2s infinite}

        /* layout */
        .wrap{position:relative;z-index:1;max-width:880px;margin:0 auto;padding:28px 20px max(48px,env(safe-area-inset-bottom))}
        .rise{animation:rise .7s cubic-bezier(.2,.7,.2,1) both}
        .crumbs{display:flex;flex-wrap:wrap;align-items:center;gap:6px;font-family:var(--mono);font-size:11px;letter-spacing:.08em;text-transform:uppercase;color:var(--muted);margin-bottom:14px}
        .crumbs a{padding:6px 10px;border:1px solid var(--line);border-radius:999px;background:rgba(255,255,255,.02);transition:.2s;max-width:42vw;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
        .crumbs a:hover{color:#fff;border-color:rgba(255,255,255,.22);background:rgba(255,255,255,.06)}
        .crumbs a.cur{color:#fff;border-color:rgba(255,255,255,.2)}
        .crumbs svg{width:12px;height:12px;stroke:#555;fill:none;stroke-width:2;stroke-linecap:round;stroke-linejoin:round}
        h1{font-family:var(--display);font-weight:800;font-size:clamp(34px,9vw,56px);line-height:.98;letter-spacing:-.05em;word-break:break-word}
        .stats{margin-top:12px;font-family:var(--mono);font-size:11px;letter-spacing:.12em;text-transform:uppercase;color:var(--muted);display:flex;flex-wrap:wrap;gap:6px 16px}
        .stats b{color:var(--text);font-weight:500}

        /* search */
        .search{margin:24px 0 16px}
        .input{display:flex;align-items:center;gap:12px;height:54px;padding:0 16px;background:var(--card);border:1px solid var(--line);border-radius:16px;transition:border-color .2s,box-shadow .2s}
        .input:hover{border-color:rgba(255,255,255,.16)}
        .input:focus-within{border-color:var(--line-strong);box-shadow:0 0 0 4px rgba(255,255,255,.06)}
        .input svg{flex:none;width:18px;height:18px;stroke:var(--muted);fill:none;stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round;transition:stroke .2s}
        .input:focus-within>svg{stroke:#fff}
        .input input{flex:1 1 0;width:0;min-width:0;height:100%;background:transparent;border:0;outline:0;color:var(--text);font:500 16px/1 var(--sans)}
        .input input::placeholder{color:#4d4d4d}
        .kbd{flex:none;font-family:var(--mono);font-size:10px;letter-spacing:.1em;color:var(--muted);border:1px solid var(--line);border-radius:8px;padding:4px 7px;opacity:0;transition:opacity .2s}
        .search.typing .kbd{opacity:1}
        .clear{display:inline-flex;align-items:center;gap:6px;margin-top:10px;font-family:var(--mono);font-size:11px;letter-spacing:.1em;text-transform:uppercase;color:var(--muted)}
        .clear:hover{color:#fff}

        /* list card */
        .card{--mx:50%;--my:0%;position:relative;background:var(--card);border:1px solid var(--line);border-radius:28px;overflow:hidden;
          box-shadow:0 1px 0 rgba(255,255,255,.05) inset,0 40px 80px -30px rgba(0,0,0,.9)}
        .card::before{content:"";position:absolute;inset:0;background:radial-gradient(420px circle at var(--mx) var(--my),rgba(255,255,255,.055),transparent 60%);pointer-events:none}
        .row{position:relative;display:flex;align-items:center;gap:14px;padding:14px 18px;min-height:68px;border-top:1px solid var(--line);transition:background .18s;animation:rise .55s cubic-bezier(.2,.7,.2,1) both}
        .row:first-child{border-top:0}
        .row:hover{background:rgba(255,255,255,.035)}
        .ic{flex:none;display:grid;place-items:center;width:44px;height:44px;border-radius:14px;background:var(--field);border:1px solid var(--line);color:#d8d8d8;transition:.2s}
        .row:hover .ic{border-color:rgba(255,255,255,.22);color:#fff}
        .ic svg{width:20px;height:20px;stroke:currentColor;fill:none;stroke-width:1.6;stroke-linecap:round;stroke-linejoin:round}
        .tx{flex:1;min-width:0}
        .nm{display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden;word-break:break-word;font-weight:600;font-size:15.5px;letter-spacing:-.01em;line-height:1.3}
        .mt{margin-top:5px;font-family:var(--mono);font-size:10.5px;letter-spacing:.06em;color:var(--muted);line-height:1.5}
        .go{flex:none;display:grid;place-items:center;width:38px;height:38px;border-radius:12px;color:var(--muted);transition:.2s}
        .go svg{width:18px;height:18px;stroke:currentColor;fill:none;stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round}
        a.row:hover .go{color:#fff;transform:translateX(3px)}
        .dl{border:1px solid var(--line);background:var(--field)}
        .dl:hover{background:#fff;color:#0a0a0a;border-color:#fff;box-shadow:0 10px 30px -10px rgba(255,255,255,.35)}
        .row.hide{display:none}

        /* empty / status */
        .empty{display:none;text-align:center;padding:56px 24px;color:var(--muted)}
        .empty.show,.empty.always{display:block}
        .empty .ic{margin:0 auto 16px;width:56px;height:56px;border-radius:18px}
        .empty .ic svg{width:24px;height:24px}
        .empty h3{font-family:var(--display);font-size:19px;font-weight:600;color:var(--text);letter-spacing:-.02em;margin-bottom:6px}
        .empty p{font-size:13.5px;line-height:1.5}
        .foot{margin-top:28px;text-align:center;font-family:var(--mono);font-size:10px;letter-spacing:.18em;text-transform:uppercase;color:#555}
        .center{min-height:100dvh;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:28px;padding:32px 20px;position:relative;z-index:1}
        .brand{font-family:var(--display);font-weight:800;font-size:clamp(56px,17vw,110px);line-height:.9;letter-spacing:-.055em;color:#fff;text-align:center}
        .msg{width:100%;max-width:420px;background:var(--card);border:1px solid var(--line);border-radius:28px;padding:32px 24px;text-align:center}
        .msg .ic{margin:0 auto 16px;width:56px;height:56px;border-radius:18px}
        .msg h2{font-family:var(--display);font-size:22px;font-weight:600;letter-spacing:-.02em;margin-bottom:8px}
        .msg p{color:var(--muted);font-size:14px;line-height:1.5}

        @keyframes rise{from{opacity:0;transform:translateY(14px)}to{opacity:1;transform:none}}
        @keyframes pulse{0%{box-shadow:0 0 0 0 rgba(74,222,128,.55)}70%{box-shadow:0 0 0 8px rgba(74,222,128,0)}100%{box-shadow:0 0 0 0 rgba(74,222,128,0)}}
        @media (max-width:520px){.wrap{padding-top:22px}.row{padding:12px 14px;gap:12px}.ic{width:40px;height:40px;border-radius:12px}.status span{display:none}}
        @media (prefers-reduced-motion:reduce){*{animation:none!important;transition:none!important}}
    """

    private const val FONTS = "<link rel='preconnect' href='https://fonts.googleapis.com'><link rel='preconnect' href='https://fonts.gstatic.com' crossorigin>" +
        "<link href='https://fonts.googleapis.com/css2?family=Inter+Tight:wght@500;600;700;800&family=Inter:wght@400;500;600&family=JetBrains+Mono:wght@400;500&display=swap' rel='stylesheet'>"

    private const val SCRIPT = """
        (function(){
          var card=document.querySelector('.card');
          if(card){card.addEventListener('pointermove',function(e){var r=card.getBoundingClientRect();card.style.setProperty('--mx',(e.clientX-r.left)+'px');card.style.setProperty('--my',(e.clientY-r.top)+'px');});}
          var q=document.getElementById('q'); if(!q) return;
          var box=q.closest('.search'), rows=[].slice.call(document.querySelectorAll('.row[data-n]')), none=document.getElementById('none');
          q.addEventListener('input',function(){
            var v=q.value.trim().toLowerCase(), shown=0;
            box.classList.toggle('typing',v.length>0);
            rows.forEach(function(r){var ok=!v||r.getAttribute('data-n').indexOf(v)>-1;r.classList.toggle('hide',!ok);if(ok)shown++;});
            if(none)none.classList.toggle('show',shown===0&&rows.length>0);
          });
        })();
    """

    private fun page(title: String, body: String) =
        "<!doctype html><html lang='en'><head><meta charset='utf-8'>" +
            "<meta name='viewport' content='width=device-width,initial-scale=1,viewport-fit=cover'><meta name='theme-color' content='#0a0a0a'>" +
            "<title>${esc(title)}</title>$FONTS<style>$CSS</style></head><body><div class='grid'></div><div class='glow'></div>$body</body></html>"

    private const val P = "viewBox='0 0 24 24'"
    private const val I_FOLDER = "<svg $P><path d='M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z'/></svg>"
    private const val I_IMAGE = "<svg $P><rect x='3' y='3' width='18' height='18' rx='3'/><circle cx='9' cy='9' r='1.6'/><path d='m21 15-4.5-4.5L6 21'/></svg>"
    private const val I_VIDEO = "<svg $P><rect x='2.5' y='5' width='14' height='14' rx='3'/><path d='m16.5 10 5-3v10l-5-3'/></svg>"
    private const val I_AUDIO = "<svg $P><path d='M9 18V5l12-2v13'/><circle cx='6' cy='18' r='3'/><circle cx='18' cy='16' r='3'/></svg>"
    private const val I_DOC = "<svg $P><path d='M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z'/><path d='M14 3v5h5M9 13h6M9 17h4'/></svg>"
    private const val I_ZIP = "<svg $P><path d='M21 8v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8'/><path d='M2 3h20v5H2zM10 12h4'/></svg>"
    private const val I_DL = "<svg $P><path d='M12 4v11m0 0-4-4m4 4 4-4M5 20h14'/></svg>"
    private const val I_NEXT = "<svg $P><path d='m9 6 6 6-6 6'/></svg>"
    private const val I_SEARCH = "<svg $P><circle cx='11' cy='11' r='7'/><path d='m20 20-3.5-3.5'/></svg>"
    private const val I_X = "<svg $P><path d='M18 6 6 18M6 6l12 12'/></svg>"
    private const val I_LOCK = "<svg $P><path d='M12 2 4 5v6c0 5 3.4 9.3 8 11 4.6-1.7 8-6 8-11V5z'/><path d='m9 12 2 2 4-4'/></svg>"
    private const val LOGO = "<svg $P><path d='M5 5l14 14M19 5 5 19'/></svg>"

    private fun icon(f: File) = when {
        f.isDirectory -> I_FOLDER
        else -> when (FileOps.kind(f)) {
            com.dparadox.vaultx.data.files.FileKind.IMAGE -> I_IMAGE
            com.dparadox.vaultx.data.files.FileKind.VIDEO -> I_VIDEO
            com.dparadox.vaultx.data.files.FileKind.AUDIO -> I_AUDIO
            com.dparadox.vaultx.data.files.FileKind.ARCHIVE -> I_ZIP
            else -> I_DOC
        }
    }

    private fun topBar() =
        "<div class='top'><div class='top-in'><a class='logo' href='/'><i>$LOGO</i>Vault X</a>" +
            "<div class='status'><i></i><span>Secure link</span></div></div></div>"

    /** Simple full-page message (expired, paused, not found). */
    private fun statusPage(title: String, message: String) = page(
        "$title — Vault X",
        "<main class='center'><div class='brand rise'>Vault X</div><div class='msg rise'><div class='ic'>$I_LOCK</div>" +
            "<h2>${esc(title)}</h2><p>${esc(message)}</p></div></main>"
    )

    private fun listing(s: LinkState, rel: String, entries: List<File>, q: String): String {
        val fmt = java.text.SimpleDateFormat("d MMM yyyy, HH:mm", java.util.Locale.US)
        val segs = rel.split('/').filter { it.isNotEmpty() }

        // breadcrumb
        val crumbs = StringBuilder("<a href='/'>Home</a>")
        var acc = ""
        segs.forEachIndexed { i, seg ->
            acc += (if (acc.isEmpty()) "" else "/") + seg
            crumbs.append(" $I_NEXT <a${if (i == segs.lastIndex) " class='cur'" else ""} href='${href("/b/", acc)}'>${esc(seg)}</a>")
        }

        val searching = q.isNotBlank()
        val folders = entries.count { it.isDirectory }
        val files = entries.size - folders
        val total = entries.filter { it.isFile }.sumOf { it.length() }
        val title = when {
            searching -> "Results"
            segs.isEmpty() -> "Shared with you"
            else -> segs.last()
        }

        val rows = StringBuilder()
        entries.forEachIndexed { i, f ->
            val r = relOf(s, f)
            val delay = "style='animation-delay:${minOf(i, 14) * 28}ms'"
            val key = esc(f.name.lowercase())
            val where = if (searching) esc(r.substringBeforeLast('/', "")) else ""
            val date = fmt.format(java.util.Date(f.lastModified()))
            if (f.isDirectory) {
                val meta = if (searching && where.isNotEmpty()) "$where · folder" else "Folder · $date"
                rows.append("<a class='row' $delay data-n='$key' href='${href("/b/", r)}'><div class='ic'>${icon(f)}</div>" +
                    "<div class='tx'><div class='nm'>${esc(f.name)}</div><div class='mt'>$meta</div></div><div class='go'>$I_NEXT</div></a>")
            } else {
                val ext = f.extension.uppercase().ifEmpty { "FILE" }
                val meta = (if (searching && where.isNotEmpty()) "$where · " else "") + "${FileOps.formatSize(f.length())} · $ext · $date"
                rows.append("<div class='row' $delay data-n='$key'><div class='ic'>${icon(f)}</div>" +
                    "<a class='tx' target='_blank' rel='noopener' href='${href("/f/", r)}'><div class='nm'>${esc(f.name)}</div><div class='mt'>$meta</div></a>" +
                    "<a class='go dl' title='Download' aria-label='Download ${esc(f.name)}' href='${href("/f/", r)}?dl=1'>$I_DL</a></div>")
            }
        }

        val stats = StringBuilder()
        if (searching) stats.append("<span><b>${entries.size}</b> match${if (entries.size == 1) "" else "es"} for “${esc(q)}”</span>")
        else {
            stats.append("<span><b>$folders</b> folder${if (folders == 1) "" else "s"}</span><span><b>$files</b> file${if (files == 1) "" else "s"}</span>")
            if (files > 0) stats.append("<span><b>${FileOps.formatSize(total)}</b> total</span>")
        }

        // server-side search only works inside a folder; on the home screen the box just filters what is shown
        val form = if (segs.isNotEmpty()) "method='get'" else "onsubmit='return false'"
        val search = "<form class='search rise' $form autocomplete='off'><label class='input'>$I_SEARCH" +
            "<input id='q' name='q' type='search' placeholder='${if (segs.isNotEmpty()) "Search in this folder" else "Filter items"}' value='${esc(q)}' enterkeyhint='search'>" +
            (if (segs.isNotEmpty()) "<span class='kbd'>ENTER ↵</span>" else "") + "</label>" +
            (if (searching) "<a class='clear' href='${if (segs.isEmpty()) "/" else href("/b/", rel)}'>$I_X Clear search</a>" else "") + "</form>"

        val empty = if (entries.isEmpty())
            "<div class='empty always'><div class='ic'>${if (searching) I_SEARCH else I_FOLDER}</div><h3>${if (searching) "No results" else "This folder is empty"}</h3>" +
                "<p>${if (searching) "Nothing matched “${esc(q)}”." else "There is nothing to show here yet."}</p></div>"
        else ""
        val none = "<div class='empty' id='none'><div class='ic'>$I_SEARCH</div><h3>No matches</h3><p>Try a different name.</p></div>"

        return page(
            "$title — Vault X",
            topBar() + "<div class='wrap'><div class='crumbs rise'>$crumbs</div><h1 class='rise'>${esc(title)}</h1>" +
                "<div class='stats rise'>$stats</div>$search" +
                "<div class='card rise'>$rows$empty$none</div>" +
                "<div class='foot'>Shared securely with Vault X</div></div><script>$SCRIPT</script>"
        )
    }

    private fun ip(call: ApplicationCall) =
        call.request.header("CF-Connecting-IP") ?: call.request.header("X-Forwarded-For")?.substringBefore(',')?.trim()
            ?: call.request.origin.remoteHost

    private fun eq(a: String, b: String) = java.security.MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    private fun credsOk(s: LinkState, u: String, p: String): Boolean {
        val pw = s.password ?: return false
        val user = s.username
        return eq(p, pw) && (user == null || eq(u, user))
    }

    private fun basicCreds(call: ApplicationCall): Pair<String, String>? {
        val h = call.request.header(HttpHeaders.Authorization) ?: return null
        if (!h.startsWith("Basic ", ignoreCase = true)) return null
        return try {
            val d = String(java.util.Base64.getDecoder().decode(h.substring(6).trim()), Charsets.UTF_8)
            val i = d.indexOf(':')
            if (i < 0) null else d.substring(0, i) to d.substring(i + 1)
        } catch (e: Exception) { null }
    }

    private fun loginJson(msg: String?, redirect: String?) = JSONObject().apply {
        if (redirect != null) put("redirect", redirect)
        if (msg != null) put("message", msg)
    }.toString()

    fun start(
        s: LinkState,
        loginHtml: String,
        log: (ip: String, ua: String, event: String, detail: String) -> Unit,
        onKill: (String) -> Unit
    ): ApplicationEngine {
        // CIO closes a connection after 45 s without traffic by default, which cut slow downloads (the browser then
        // showed "paused" / "failed"). Keep connections open for up to an hour instead.
        val server = embeddedServer(CIO, port = s.port, host = "0.0.0.0", configure = { connectionIdleTimeoutSeconds = 3600 }) {
            install(PartialContent)

            intercept(ApplicationCallPipeline.Plugins) {
                val path = call.request.path()
                if (System.currentTimeMillis() > s.expiresAt) {
                    call.respondText(statusPage("Link expired", "This share link is no longer available."), ContentType.Text.Html, HttpStatusCode.Gone)
                    finish(); return@intercept
                }
                if (s.paused) {
                    call.respondText(statusPage("Link paused", "The owner has paused this link. Please try again later."), ContentType.Text.Html, HttpStatusCode.ServiceUnavailable)
                    finish(); return@intercept
                }
                if (s.password != null && path != "/login") {
                    val c = call.request.cookies[COOKIE]
                    val cookieOk = c != null && c in s.sessions
                    if (!cookieOk) {
                        // Browsers use the login form (cookie); wget/curl/players may send HTTP Basic credentials.
                        val basic = basicCreds(call)
                        if (basic == null || !credsOk(s, basic.first, basic.second)) {
                            var blocked = false
                            if (basic != null) {
                                val n = s.failed.incrementAndGet()
                                log(ip(call), call.request.userAgent().orEmpty(), "LOGIN_FAILED", "basic auth attempt $n/$MAX_FAILS")
                                if (n >= MAX_FAILS) { blocked = true; onKill(s.id) }
                            }
                            when {
                                blocked -> call.respondText("Too many attempts. Link disabled.", status = HttpStatusCode.Forbidden)
                                path.startsWith("/f/") -> {
                                    call.response.header(HttpHeaders.WWWAuthenticate, "Basic realm=\"Vault X\", charset=\"UTF-8\"")
                                    call.respondText("Authentication required", status = HttpStatusCode.Unauthorized)
                                }
                                else -> call.respondRedirect("/login")
                            }
                            finish(); return@intercept
                        }
                    }
                }
                s.recentIps[ip(call)] = System.currentTimeMillis()
            }

            routing {
                get("/login") { call.respondText(loginHtml.replace("__NEED_USER__", (s.username != null).toString()), ContentType.Text.Html) }
                post("/login") {
                    val raw = call.receiveText()
                    var user = ""; var pw = ""
                    if (raw.trimStart().startsWith("{")) {
                        runCatching { val j = JSONObject(raw); user = j.optString("username"); pw = j.optString("password") }
                    } else {
                        val form = raw.parseUrlEncodedParameters()
                        user = form["username"].orEmpty(); pw = form["password"].orEmpty()
                    }
                    val cip = ip(call); val ua = call.request.userAgent().orEmpty()
                    if (s.password == null || credsOk(s, user, pw)) {
                        val tok = UUID.randomUUID().toString()
                        s.sessions.add(tok)
                        // HARDENED (fork): SameSite=Lax always; Secure when the request arrived over HTTPS
                        // (tunnel/domain via X-Forwarded-Proto); cookie dies with the link.
                        val secure = call.request.header("X-Forwarded-Proto")?.equals("https", true) == true
                        val maxAge = maxOf(60L, (s.expiresAt - System.currentTimeMillis()) / 1000)
                        call.response.cookies.append(
                            COOKIE, tok, path = "/", httpOnly = true, secure = secure, maxAge = maxAge,
                            extensions = mapOf("SameSite" to "Lax")
                        )
                        log(cip, ua, "LOGIN_OK", if (s.username != null) "user=${user.take(40)}" else "")
                        call.respondText(loginJson(null, "/"), ContentType.Application.Json)
                    } else {
                        val n = s.failed.incrementAndGet()
                        log(cip, ua, "LOGIN_FAILED", "user='${user.take(40)}' attempt $n/$MAX_FAILS")
                        if (n >= MAX_FAILS) {
                            call.respondText(loginJson("Too many attempts. This link has been disabled.", null), ContentType.Application.Json, HttpStatusCode.Forbidden)
                            onKill(s.id)
                        } else call.respondText(
                            loginJson((if (s.username != null) "Wrong username or password" else "Wrong password") + " ($n/$MAX_FAILS)", null),
                            ContentType.Application.Json, HttpStatusCode.Unauthorized
                        )
                    }
                }
                get("/") {
                    if (s.roots.size == 1 && s.roots[0].isDirectory) call.respondRedirect(href("/b/", s.roots[0].name))
                    else call.respondText(listing(s, "", s.roots, ""), ContentType.Text.Html)
                }
                get("/b/{p...}") {
                    val rel = call.parameters.getAll("p")?.joinToString("/").orEmpty()
                    val f = resolve(s, rel)
                    when {
                        f == null -> call.respondText(statusPage("Not found", "This file or folder does not exist, or is no longer shared."), ContentType.Text.Html, HttpStatusCode.NotFound)
                        f.isFile -> call.respondRedirect(href("/f/", rel))
                        else -> {
                            val q = call.request.queryParameters["q"].orEmpty()
                            val entries = if (q.isNotBlank()) f.walkTopDown().filter { it != f && it.name.contains(q, true) }.take(200).toList()
                            else FileOps.list(f, false, com.dparadox.vaultx.data.files.SortMode.NAME)
                            call.respondText(listing(s, rel, entries, q), ContentType.Text.Html)
                        }
                    }
                }
                get("/f/{p...}") {
                    val rel = call.parameters.getAll("p")?.joinToString("/").orEmpty()
                    val f = resolve(s, rel)
                    if (f == null || !f.isFile) {
                        call.respondText(statusPage("Not found", "This file or folder does not exist, or is no longer shared."), ContentType.Text.Html, HttpStatusCode.NotFound)
                    } else {
                        val range = call.request.header(HttpHeaders.Range)
                        if (range == null || range.startsWith("bytes=0-")) {
                            log(ip(call), call.request.userAgent().orEmpty(), "DOWNLOAD", rel)
                            s.traffic.addAndGet(f.length())
                        }
                        if (call.request.queryParameters["dl"] == "1") {
                            call.response.header(
                                HttpHeaders.ContentDisposition,
                                ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, f.name).toString()
                            )
                        }
                        call.respond(LocalFileContent(f, ContentType.defaultForFile(f)))
                    }
                }
            }
        }
        server.start(wait = false)
        return server
    }
}
