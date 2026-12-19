package dev.phonemcp.oauth

/** The pages the browser sees while signing in. Everything shown is escaped; client names come from whoever registered. */
object OAuthPages {
    fun escape(s: String) = buildString {
        for (c in s) append(when (c) { '<' -> "&lt;"; '>' -> "&gt;"; '&' -> "&amp;"; '"' -> "&quot;"; '\'' -> "&#39;"; else -> c.toString() })
    }

    private fun page(title: String, body: String, script: String = "") = """<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="referrer" content="no-referrer"><title>${escape(title)}</title>
<style>
body{font-family:system-ui,-apple-system,sans-serif;background:#fafafa;color:#111;margin:0;display:flex;min-height:100vh;align-items:center;justify-content:center}
main{max-width:420px;padding:32px;background:#fff;border:1px solid #e5e5e5;border-radius:12px;margin:16px}
h1{font-size:22px;margin:0 0 12px}p{line-height:1.5;color:#444}
.code{font-size:40px;letter-spacing:6px;font-weight:600;margin:20px 0;font-variant-numeric:tabular-nums}
.muted{color:#888;font-size:14px}
</style></head><body><main>$body</main>$script</body></html>"""

    /** Waiting for the phone. Polls the status and follows the redirect when the user answers. */
    fun waiting(r: AuthRequest): String {
        val code = r.pairingCode.chunked(3).joinToString(" ")
        val script = """<script>
(function(){var id=${jsString(r.id)};function poll(){fetch('/authorize/status?id='+encodeURIComponent(id),{cache:'no-store'})
.then(function(x){return x.json()}).then(function(s){
if(s.redirect){location.replace(s.redirect);return}
if(s.status==='expired'||s.status==='unknown'){document.getElementById('msg').textContent='This sign-in timed out. Go back to Claude and try connecting again.';return}
setTimeout(poll,1500)}).catch(function(){setTimeout(poll,3000)})}setTimeout(poll,1500)})();
</script>"""
        return page("Approve on your phone", """
<h1>Approve on your phone</h1>
<p><b>${escape(r.clientName)}</b> wants to connect to Phone MCP. Your phone is asking you now. Allow it only if the phone shows this code:</p>
<div class="code">$code</div>
<p id="msg" class="muted">This page continues by itself once you answer on the phone.</p>""", script)
    }

    fun error(message: String) = page("Can't sign in", "<h1>Can't sign in</h1><p>${escape(message)}</p>")

    private fun jsString(s: String) = "'" + s.replace("\\", "\\\\").replace("'", "\\'").replace("<", "\\x3c") + "'"
}
