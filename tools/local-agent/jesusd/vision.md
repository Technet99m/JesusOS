# vision

    func vision(ctx context.Context, question string, jpeg []byte) (string, error)

Asks the model of the signed-in user one question about one photo, with the genuine
`/product/bin/jos/codex` (0.180.0) as `app-server` over private pipes. Each call starts
its own process and returns after that has exited. The caller checks the sign-in first and
allows one call at a time.

The question is at most 16 KiB of UTF-8. The JPEG is at most 1 MiB and 2048 pixels a side,
and goes to the model unchanged as a data URL, with any EXIF data it has. The answer is
plain text of at most 32 KiB. It comes from a model, so treat it as untrusted.

## Errors

If `ctx` ends, the error is `ctx.Err()`. Otherwise it is one of the fixed `errVision…`
values. None contains text from Codex, the user or the model. `errVisionOffline` also
covers connections that failed for 10 seconds. A call takes at most 2 minutes.

Cancelling cuts the network at once, closes Codex's input and kills its process group if
it has not exited after 3 seconds.

## Limits on the model

- The thread is ephemeral and uses `isolatedDynamicTools` with no tools and no
  environments: no shell, files, MCP, web search, or inherited instructions. The working
  directory is new and empty. The approval policy is `never` and the sandbox read-only.
- Settings on the command line override `config.toml`, which belongs to T3 and is never
  written. An unknown setting stops Codex (`--strict-config`).
- Before it sends the photo, vision checks what Codex reports: version, a ChatGPT account,
  the `openai` provider, the restrictions above, and a model that takes images. The model is
  the one Codex would use for this user. There is no other model or provider to fall back to.
- Any tool activity or request from Codex during the turn ends it with `errVisionRefused`.

## Network and files

Codex reaches `chatgpt.com` and `auth.openai.com` on port 443 only, through a loopback relay
with a password for each call. As for [login](login_net.go), names come from Android's
resolver and CA certificates from Android's store. Vision uses `dialAndroid`,
`writeCertificates` and `codexVersion` of the login code.

`HOME` is `/data/misc_ce/0/jesusos`, with `CODEX_HOME` in `.codex` and `TMPDIR` in `tmp`.
The question, photo and answer are not written to disk. Codex keeps its usual databases in
`.codex` and saves a refreshed sign-in there. Vision removes its empty directory and
certificate file from `tmp`; they stay behind if jesusd is killed.

## Known gaps

- An OpenAI API key does not count as a sign-in here, although `signedIn` accepts one.
- Accounts whose workspace uses another host than `chatgpt.com` fail.
- `config.toml` can still choose the model. Settings that this Codex does not know, or
  another address for OpenAI, make vision fail.
- Codex may refresh the sign-in during a call. Cancelling at that moment could lose the new
  tokens, and the user would have to sign in again.
- Codex itself retries a broken connection, so the photo may be sent more than once.

## Test

    VISION_CODEX=/path/to/codex unshare -n sh -c 'ip link set lo up && go test -run TestVision .'

The model is a script behind a made-up certificate authority on loopback, and the account is
fabricated. Without `VISION_CODEX` only the tests with a fake app-server run.
