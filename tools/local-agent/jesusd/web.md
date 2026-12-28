# Web UI

`{"operation":"web"}` on the abstract socket returns what the signed client needs to show
T3's own bundled UI in a WebView:

    {"url":"https://127.A.B.C:PORT/","cookie":"__Host-jesusd=...; Path=/; Secure; HttpOnly; SameSite=Strict","certificateSha256":"..."}

It answers only after T3 has accepted a session and served the page. The request waits its
turn like a thread request; on its own it takes at most about a minute. The result stays the
same until jesusd exits. Asking again is safe, and replaces T3's session if it is old or was
revoked. Errors are `server_unavailable` (try again), `auth_failed`, `web_missing` (no
`client/index.html` beside `t3`), `bad_request` and `internal`.

## Quick Chat links

T3 0.1.18 redirects a direct link to a filtered conversation to the home screen.
After checking every release asset, `product.py` adapts just that redirect in
the staged ChatView file. An active, non-archived conversation that carries
only `jesusos-quick-chat` and is not a subagent can open directly. Other hidden
tags still take precedence, even on a Quick Chat. Sidebar filtering stays intact.
The client cannot grant access to a conversation the server doesn't expose.

The input inventory and the adapted digest are both pinned. On a T3 upgrade
check the redirect and the thread projection again. Test a shortcut and an
ordinary thread, restart, open the Quick Chat from History, reply, and promote
it. Verify the same thread now appears in the sidebar and mixed hidden tags
still redirect. Ship the client, daemon and peer guard together. On an older
image, omitting the guard can prevent startup with an existing database.

## Client

1. Set `cookie` for `url` with `CookieManager`, and load `url` from its callback. Never put
   the cookie in a URL, an Intent, saved state or a log.
2. In `onReceivedSslError`, proceed only for HTTPS or WSS at the exact IP and port of
   `url` with the SHA-256 of the DER certificate equal to `certificateSha256`.
   Cancel everything else. Only HTTPS is eligible for page navigation.
3. Keep only this exact origin in the WebView. Refuse other ports on its address, because
   cookies ignore ports.
4. Ask again on every open and after a connection error, 403 or 502. After a restart of
   jesusd, drop the old cookie and SSL decision. If the address and pin are unchanged,
   refresh the cookie in place and reload the current page on explicit reconnect or
   successful sign-in. Clearing the decision on this path can leave the page working
   over an existing HTTPS connection while a new WebSocket cannot connect.

## Trust

Any app can connect to loopback ports, or take one that became free. So jesusd puts a TLS
gateway before T3 and holds its port until it exits.

- The gateway answers 403 without its cookie, with a foreign `Origin` or for another host.
  The cookie, key and certificate rotate on every start. The private file
  `t3/web-address` keeps the loopback origin stable for WebView storage. A
  conflicting listener blocks the gateway until the next clean service start.
- The pinned certificate stops an app that takes the port after jesusd died.
- The installation-specific random address in 127.0.0.0/8 keeps the cookie away from servers on 127.0.0.1.
- T3's session comes from `t3 auth session issue` with T3's default scopes. jesusd adds it to
  each request, and only on connections where T3 has proved that it holds the readiness
  secret. It reaches neither the WebView nor a command line. It lasts 48 hours and jesusd
  revokes it on a normal exit.

Code under the same UID is not kept out. Another app can still fill the gateway's 64
connections for a while.
