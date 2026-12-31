#!/usr/bin/env python3
"""Loopback page that records how a browser presents itself.

The server picks markup from the request alone ("served"), while CSS and
script report what the engine lays out ("layout"). The two are kept apart
because a narrow desktop window changes only the second.
"""

import argparse
import json
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HINTS = "Sec-CH-UA-Platform-Version, Sec-CH-UA-Model, Sec-CH-UA-Full-Version-List"
PAGE = """<!doctype html><html lang=en><meta charset=utf-8>%(viewport)s
<title>%(served)s page</title><style>
body{margin:0;font:18px/1.5 sans-serif;background:#10181a;color:#e2f4f1}
header{padding:16px;background:%(color)s;color:#10181a;font-weight:700}
main{padding:16px}a{display:block;padding:14px 0;color:#87d5d3}
input{box-sizing:border-box;width:100%%;padding:12px;font-size:18px}
#row{display:flex;gap:8px;margin:12px 0}#row b{flex:1;background:#232e30;padding:12px}
@media(max-width:600px){#row{flex-direction:column}}
pre{white-space:pre-wrap;font-size:13px}#tall{height:2400px}</style>
<header>Server sent: %(served)s</header><main>
<a id=next href="/second">Second page</a>
<form action="/second"><input id=q type=search placeholder="Search"></form>
<div id=row><b>one</b><b>two</b><b>three</b></div><pre id=out></pre>
<div id=tall></div></main><script>
const mq = q => matchMedia(q).matches, seen = { touch: 0, mouse: 0 };
function report() {
  const d = navigator.userAgentData, v = visualViewport;
  const r = { page: location.pathname, served: "%(served)s", ua: navigator.userAgent,
    platform: navigator.platform, uaMobile: d?.mobile, uaPlatform: d?.platform,
    brands: d?.brands?.map(b => b.brand + "/" + b.version), webdriver: navigator.webdriver,
    touchPoints: navigator.maxTouchPoints, ontouchstart: "ontouchstart" in window,
    coarse: mq("(pointer:coarse)"), anyCoarse: mq("(any-pointer:coarse)"), hover: mq("(hover:hover)"),
    inner: [innerWidth, innerHeight], client: document.documentElement.clientWidth,
    screen: [screen.width, screen.height], dpr: devicePixelRatio, scale: v.scale,
    stacked: getComputedStyle(row).flexDirection === "column", scrollY: Math.round(scrollY),
    focused: document.activeElement?.id || null, seen };
  out.textContent = JSON.stringify(r, null, 1);
}
for (const t of ["touchstart", "touchend"]) addEventListener(t, () => { seen.touch++; report() }, { passive: true });
addEventListener("mousedown", () => { seen.mouse++; report() });
let timer; for (const t of ["scroll", "resize", "focusin", "pageshow"])
  addEventListener(t, () => { clearTimeout(timer); timer = setTimeout(report, 80) });
</script></html>"""


def choose(headers):
    """Return the variant a UA-sensitive site would send for these headers."""
    hint = headers.get("Sec-CH-UA-Mobile")
    if hint in ("?0", "?1"):
        return "mobile" if hint == "?1" else "desktop"
    return "mobile" if "Mobile" in headers.get("User-Agent", "") else "desktop"


class Handler(BaseHTTPRequestHandler):
    log = None

    def log_message(self, *_):
        pass

    def record(self, kind, data):
        print(json.dumps({"kind": kind, **data}), file=self.log, flush=True)

    def do_GET(self):
        path = self.path.split("?")[0]
        headers = {
            k: v
            for k, v in self.headers.items()
            if k.lower() == "user-agent" or k.lower().startswith("sec-ch-")
        }
        served = choose(self.headers)
        self.record("request", {"path": path, "served": served, "headers": headers})
        if path not in ("/", "/second", "/no-viewport"):
            self.send_response(404)
            self.end_headers()
            return
        tag = '<meta name=viewport content="width=device-width,initial-scale=1">'
        body = (
            PAGE
            % {
                "viewport": "" if path == "/no-viewport" else tag,
                "served": served,
                "color": "#87d5d3" if served == "mobile" else "#febc01",
            }
        ).encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Accept-CH", HINTS)
        self.send_header("Vary", "User-Agent, Sec-CH-UA-Mobile")
        self.end_headers()
        self.wfile.write(body)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument("--log", type=argparse.FileType("w"), default=sys.stdout)
    args = parser.parse_args()
    Handler.log = args.log
    with ThreadingHTTPServer(("127.0.0.1", args.port), Handler) as server:
        if not args.port:
            print(server.server_port, flush=True)
        server.serve_forever()


if __name__ == "__main__":
    main()
