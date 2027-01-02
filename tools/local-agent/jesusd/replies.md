# Native replies on the phone

The [assistant](../../../apps/JesusAssistant/README.md) opens a dedicated Android
local socket for each live answer. Reading the stream does not require an
active WebView and does not wait for the bridge's serial command queue.
The app and service verify each other's identity. Keep the runtime on the
private userdebug product. All processes with the runtime UID share access to
the runtime's files, including its link and client credentials.

## Shortcut models

The authenticated socket accepts `models` for this phone and `linkedModels` for the selected project. The former reads the server configuration with read access. The latter uses the existing link and its advertised capabilities. Replies contain only the route ID and at most 256 models with their provider instance, model ID and reasoning levels. The linked catalog can be shorter than the desktop list. The server and provider still decide whether a particular account can run a model with an image.

Each model lists the `efforts` that its provider advertises for `reasoningEffort`. An empty list offers only the provider default. Local discovery uses the model’s select options, and linked discovery uses its advertised option values.

A new card may include `modelSelection` with `instanceId` and `model`. Its optional `options.reasoningEffort` must be listed for that exact provider and model. Omit `options` for the provider default. The service checks the live list again before creating the thread or uploading anything. An unavailable selection fails without dispatch. Omitting the selection retains the project default and existing fallback. Attach and follow-up requests cannot change the thread model. The isolated card fixture checks a non-default model and effort on local, linked text and linked image threads, including the effort received by the provider.

## Delivery

- Each submission has a command UUID and a message UUID. Creation has a
  separate deterministic ID. A follow-up names the conversation. A new
  remote conversation must also match the current project selection ID.
- Local replies subscribe to the thread on the phone's server. Peer replies
  use the phone server's linked subscription. A peer stream renews after
  five seconds of observations to limit stale access after revocation. It
  takes a fresh snapshot because the local event cursor does not apply
  there. The first snapshot is allowed to take longer than five seconds.
- The phone projects the selected run and sends complete, numbered
  replacements. Detaching closes the stream. Reattaching uses the original
  prompt or turn, without dispatching a message. An explicit stop targets
  the observed run. A missing acknowledgement is not proof of failure.
  Inspect the thread before sending again.
- The runtime remembers at most 200 peer thread IDs and 128 mappings from
  phone prompts to T3's own prompt and run IDs. No screenshot, text, file
  or pairing code goes in this index. T3 itself stores conversations and
  attachments in the chosen environment.

## Quick Chats

The signed app probes `quickSupport` before sending a fresh local shortcut.
Only that path sets `quickTitle`. An existing thread, attach or explicit remote
route cannot set it. The daemon creates the local thread as usual, then asks
T3 to set the native `jesusos-quick-chat` tag before dispatch. If tagging fails,
the conversation stays visible. Replaying a request does not reverse promotion.
There is no separate transcript store.

On first startup the daemon sets a local sidebar default or extends an active
tag filter. It leaves disabled filters alone. `quickHistory` reads matching
threads in the phone workspace from the unfiltered shell. `quickPromote`
checks membership again and removes only this tag. Neither operation alters
a remote environment. Linked launches through the shipped peer interface
have no equivalent hidden-on-creation option, and changing the linked
machine's sidebar preferences would affect unrelated clients.

## Steps, approvals and questions

Each snapshot may carry `steps`, at most 40 lines of `id`, `kind`, `text` and
`state` (`pending`, `running`, `done` or `failed`). If the agent keeps a plan,
the steps are that plan. Otherwise they are the commands, files, searches and
tools it used. Tool output, tool arguments and reasoning never leave the daemon.

`phoneCalls` identifies the newest 8 `phone_start` and `device_request` calls of
the run, each as the SHA-256 digest of its Codex turn ID and call ID. Phone Use
reports the call that started its current or last task, or that needs an
approval. Its Stop button and its questions therefore reach only that run, even
if another chat asks for the same thing. A call that T3 cannot
identify is left out, and then Stop ends only the phone task.

While T3 waits for the user, `ask` describes one request. Approvals come before
questions. `seen` is a digest of everything in `ask`. To respond, write one line
on the same socket:

```json
{"operation":"answer","attempt":"…","id":"…","seen":"…","decision":"accept"}
{"operation":"answer","attempt":"…","id":"…","seen":"…","decision":"decline","feedback":"…"}
{"operation":"answer","attempt":"…","id":"…","seen":"…","answers":{"color":["Amber"]}}
```

- `attempt` is new for each tap, at most 64 bytes. It names this one answer and is
  not part of the command.
- Every snapshot has `answers`, the `attempt`, `id` and `state` of the last 16
  answers on this connection. They are also there when no request is open and in
  the last snapshot, so a client may miss any other one.
- An answer is `sending` until T3 has it, then `taken` or `failed`. Before its last
  snapshot, the service waits up to 5 seconds for those still on their way.
- An answer whose `id` or `seen` does not match the request that is open now is
  refused as `stale`, also when no request is open any more. It is never applied to
  another request. The card keeps what the user typed until the outcome of that
  `attempt`, and gives it back unless it was `taken`.
- `accept`, `decline` and `cancel` are possible when `decisions` lists them.
  Agreeing for a whole session or for good is possible only in T3. So is
  agreeing to text that is too long for the card, which `truncated` marks.
- Control and invisible characters are written out, such as `<U+202E>`.
- While an answer is `sending`, another one to the same request is `stale`.
  `failed` means T3 did not confirm it, or still reports the request as open
  after a reconnect, once it has sent everything that happened meanwhile.
  Repeating the same answer repeats the same command, which T3 runs at most
  once. Closing the card does not take back an answer.
- `answerable` is false for a linked machine, whose requests are answered in
  its own T3.

## Earlier questions and pictures

An attach request with `"history":true` adds `turns` to its first snapshot: the
questions before the watched one, oldest first, each with its answer and steps.
`question` is the watched one. They are sent once. The limits are 20 questions and 200 KiB, and the oldest go
first. An attach without a message or turn opens the newest question.

`quickPicture` with a `threadId` and a `path` returns one PNG, JPEG, WebP or GIF
of up to 2900 KiB that an answer links to. T3 decides whether that thread may
read the file. `quickHistory` reports each chat as `waiting`, `working` or
`complete`.

## What the permissions cover

New chats start in Full access, on this phone and on a linked machine. The mode is
part of the request that creates the thread. Existing threads keep theirs, and T3's
own default is not read or changed.

For a linked machine, linking first asks for a grant that covers Full access. T3
needs `settings:write` and `source-control:write` for that, which its standard
pairing codes carry. If the code allows less, T3 refuses before it uses the code up,
and the service links for approval-required chats instead. It does the same for the
local half of the link. `access` in the link status is the lower of the two. A link
made by an older version has none and stays approval-required.

If T3 still refuses Full access at a launch, it has started nothing. The service then
launches the same request as approval-required and lowers `access` for later chats.
While a link gives less, every snapshot of its chats carries `"capped": true`, and the card
says to link again with a new code for Full access. Nothing raises a grant later.

T3 checks the runtime policy of a managed machine only when a chat starts. A launch
through the file client that such a policy refuses shows as unconfirmed.

The phone's service uses a separate local MCP grant to list projects, launch and
continue conversations and stop a specific run. This grant can cover the local machine and its linked
machines. The service restricts the card to one selected project and its own
threads. A remote approval still needs review in T3.

T3 rejects linked launches with attachments. A second pairing code can give
the phone a direct client session with read and operate access on that same
server. The service checks the link and project before upload. It rechecks
the thread, project, runtime mode and default interaction mode before
dispatch. The mode may not be higher than the link allows. The check and dispatch are separate server operations.
Avoid changing permissions concurrently. A thread created through the file
client continues through it. A failed request never falls back to a more
powerful session. Without the file permission the phone cannot send files
to that server.

Android enforces LAN access on the app that opens the TCP socket. While
settings, the client or a reply need the connection, the app offers Unix
channels for the selected host and port. The runtime verifies TLS over each
channel. An optional [private CA](../../platform/trust.md) applies only to
that host. The app does not install a system CA or grant the runtime UID
general LAN access. The local T3 server uses a loopback relay for the link.
The relay limits endpoint paths, refuses redirects and checks environment
identity. It does not supply credentials for callers.

## Recovery and tests

After an expired grant, disconnect and link again with fresh codes. Unlink
disables the route before requesting cleanup. If cleanup fails, retry it.
The phone keeps the local grant for that retry. Removing the link forgets
the file session on this phone. To revoke it on the other machine, remove
**Phone attachments** in T3 Settings under Connections. If the file session
is rejected with HTTP 401, reopen link settings and use a new attachment
code. Keep the agent link and project intact to retain the conversation.
HTTP 403 leaves the session in place. Check the permission on the other
machine before trying again.

If Stop is unconfirmed, **Check status** reads the same turn without
submitting a message or another interrupt. If it is still running, press
**Stop** again. The service checks the current file session for that
thread at the time of the interrupt. If access cannot be restored, check
the conversation on the other machine.

Before starting T3, the runtime binds its saved relay and checks T3’s own
link records. If the address is occupied or the link file is unreadable,
the bundled SQLite guard clears the unowned loopback destinations. This
keeps the local project available and prevents even a disconnect request
from sending credentials to a different listener. If the guard cannot
verify the database, startup fails closed.

Open link settings, **Disconnect**, then pair again with a new code. While
the link is unavailable, project selection and file access are disabled.
Disconnect revokes the local grant if its ID survived. With no trusted
route, also remove the old session on the other machine. If the link file
was lost, remove any orphaned **JesusOS replies** grant locally as well.
Never copy a paired data directory onto another person’s device.

Use the [Linux fixture](../fixtures/card/README.md) for real T3 servers with
a scripted provider and no external network. The slow peer trial cuts a
connection while an answer is streaming. It checks offline status, recovery,
the final 33 paragraphs, reattachment after restarting T3, replay, cancellation,
file delivery and disconnection. These are transport tests. They do not assess
model judgment, Android permissions or the on-screen result.
