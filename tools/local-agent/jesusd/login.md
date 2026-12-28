# Codex sign-in

`login.go` signs the phone's official Codex 0.180.0 in with a ChatGPT device code.
`login_net.go` gives Codex a working network on Android.

    func login(ctx context.Context, conn net.Conn)
    func signedIn(ctx context.Context) bool

## login

Call it after checking the peer and reading its request. `conn` must be a Unix socket. The
caller closes it afterwards. The client gets at most two JSON lines:

    {"url":"https://auth.openai.com/codex/device","code":"ABCD-12345"}
    {"signedIn":true}

An explicit new sign-in can replace an expired account. The first line is missing when no code could be obtained. The
last line always comes, unless the client left. It gives no reason for `false`, and the app
refuses lines with other fields. Tokens, codes, the account and Codex's messages never leave
this process.

The reason goes to stderr as fixed words, such as `jesusd: login: not completed: network
failed`. Init discards stderr unless the service has `stdio_to_kmsg`.

The URL must be exactly the one above, and the code two or three groups of 3 to 8 capitals
or digits. Anything else ends the login.

The login ends when `ctx` ends, after 16 minutes, or within about 250 ms of the client
closing its socket. Codex is then told to cancel, and is killed with its process group after
3 seconds. A code is valid for 15 minutes, so a shorter `ctx` cuts it short. One login runs
at a time. Another waits up to 15 seconds for it and then gets `false`.

Codex 0.180.0 ends a login at the first poll that fails: a lost connection, or any status but
403 and 404. The code is then useless, and a new one needs a new login. So during a login the
relay keeps trying to connect for up to 2 minutes, while Codex waits. This covers a network
that goes away between polls. It cannot cover a connection lost during a poll, or an error
from OpenAI. Before there is a code, jesusd itself asks up to 3 times within 45 seconds, but
only after network failures and 5xx.

If the client leaves just as OpenAI approves, Codex may still have saved the sign-in. It
also saves it before looking up the workspace, so `false` can be followed by `signedIn`
being true. Ask `signedIn` rather than remembering the answer.

## signedIn

False at once without a private `.codex/auth.json`. Otherwise it runs `codex login status`
without a network, and accepts only a ChatGPT account. It
cannot tell that OpenAI has revoked a sign-in.

## Files

`HOME` is `/data/misc_ce/0/jesusos` and `CODEX_HOME` is `.codex` in it, which T3's Codex
uses too. Temporary files go to `tmp/login`. Credentials always go to `.codex/auth.json`,
whatever `config.toml` says.

## Network

Codex is a static Linux program. It cannot resolve names without `/etc/resolv.conf`, and it
does not know where Android keeps CA certificates. The login helper and model turns use the same network rules.

- jesusd writes Android's CA certificates to one file and passes it in
  `CODEX_CA_CERTIFICATE` and `SSL_CERT_FILE`. CAs that the user installed are not included.
- Codex connects through a relay in jesusd, on a random loopback port with a random
  password. The relay allows only port 443 of `auth.openai.com` and `chatgpt.com`, which
  Codex asks for the account's workspace. TLS stays between Codex and OpenAI.
- The relay resolves names through Android's `/dev/socket/dnsproxyd`, so Private DNS
  applies, and connects over the default network.

This needs the `inet` group and `net_domain`, which the service has. The default T3 provider
reads the same relay settings from its private home. The password is scoped to the
lifetime of the service. A process sharing the runtime UID can read it. This proxy
restricts provider requests and does not isolate other processes sharing that UID.

## Tests

    go test .

`JESUSD_CODEX=/path/to/codex` adds a login with the real Codex against a scripted provider
with made-up tokens. It refuses to run unless the network namespace has only loopback:

    unshare -n sh -c 'ip link set lo up && go test -run Login .'

No test contacts OpenAI or uses Android's resolver.
