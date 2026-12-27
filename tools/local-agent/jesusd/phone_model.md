# phoneModel

    func phoneModel(ctx context.Context, call func(context.Context, string, json.RawMessage) (json.RawMessage, error)) error

Lets the model of the signed-in user carry out one task on the phone: `Turn on dark theme`,
which the user has already approved there. It returns nil only when Android has confirmed
the result. It uses the genuine `/product/bin/jos/codex` through the code of
[vision](vision.md), and returns after that process has exited.

The model chooses every action from what the screen shows. It gets the goal, the kinds of
action and the rules, but no route through Settings.

## The caller

- Check the sign-in before the user approves the task, and allow one Codex call at a time.
- Call phoneModel at once after the approval. Android drops an observation that has no
  decision within 60 seconds, and the first one counts from the approval.
- `call` runs one tool of phone-mcp and returns the JSON of its text content, not the MCP
  envelope. An MCP `isError` must be an error. Calls never overlap.
- `call` must return soon after its context ends. After `ctx` has ended, it may still be called
  once with a live context of 3 seconds, to send `stop`.

| Tool            | Arguments                                           | Reply                       |
| --------------- | --------------------------------------------------- | --------------------------- |
| `phone_status`  | `{}`                                                | `{state}`, must be `queued` |
| `phone_observe` | `{}`                                                | observation or `{state}`    |
| `phone_act`     | `{id, action: "launch", app}`                       | observation or `{state}`    |
|                 | `{id, action: "tap"/"scrollDown"/"scrollUp", node}` |                             |
|                 | `{id, action: "done", evidence}`                    |                             |
|                 | `{id, action: "stop"}`                              |                             |

Observations are `{id, task, apps, step, last, unchanged, screen}`. The state `working` means
that Android has not settled yet; phoneModel then repeats `phone_observe` each second for up to 20 seconds.
Any other state ends the run.

## Errors

If `ctx` ends first, the error is `ctx.Err()`. Otherwise it is one of the fixed `errPhone…`
values, without text from the screen, Codex, the model or `call`. After `errPhoneTool` the last
action may have happened. phoneModel does not repeat it and sends nothing more.

Whenever phoneModel gives up while Android waits for a decision, it sends `stop`.

## Limits

- At most 16 decisions, 50 seconds for each observation and 285 seconds in all, plus up to
  6 seconds to stop. Android's own limits are 16, 60 and 300.
- Every decision is one turn without tools in one ephemeral `isolatedDynamicTools` thread, with
  the settings and checks of vision. Only this process calls the phone, after checking the
  decision. Any tool activity in Codex ends the run.
- The answer must be one JSON object of a fixed schema. A decision that the current observation
  does not allow is not sent; the model is told why, and it counts as one of the 16.
- `launch` takes only `com.android.settings`. Nodes must be listed with the action. The switch can
  be used once and only to turn it on. `done` needs a checked `Dark theme` switch on the current
  screen; Android checks that again, and the real setting too.
- An observation for another task, with other apps, or out of order ends the run.
- The model sees only the task, apps, step, last action and nodes. Node text must be in a fixed
  list, the same as in `ThemeScope.java`; other nodes are left out. It never gets images or
  the observation's ID.

Network, files and the known gaps are those of vision, except that it uses `startRelay`.

## Known gaps

- Labels are English, as in `ThemeScope.java`. A label that changes there must change here too.
- The model and its reasoning effort are the user's defaults. A slow one can exceed 50 seconds.
- If the sign-in turns out to be invalid before the first observation, no `stop` is sent, because
  there is no ID for it. Android ends the task after 60 seconds.
- No real model or phone has run this code yet. The tests use a script and a simulated phone.

## Test

    VISION_CODEX=/path/to/codex unshare -n sh -c 'ip link set lo up && go test -run TestPhone .'

Without `VISION_CODEX`, the `TestPhoneRealCodex` tests are skipped.
