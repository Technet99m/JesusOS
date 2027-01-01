// Build the offline recording fixture from private copies. Never stage this in a system image.
import {
  cpSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  realpathSync,
  statSync,
  writeFileSync,
} from "node:fs";
import { join, resolve } from "node:path";

const root = resolve(import.meta.dir, "../..");
const input = join(root, "apps/JesusAssistant");
const dir = process.argv[2];
if (!dir || process.argv.length !== 3)
  throw Error(
    "Usage: bun apps/AssistantDemo/build.ts PRIVATE_OUTPUT_DIRECTORY",
  );
if (resolve(dir) === root || resolve(dir).startsWith(root + "/"))
  throw Error("Choose an output directory outside the checkout");
mkdirSync(dir, { recursive: true, mode: 0o700 });
const out = realpathSync(dir);
if (out === root || out.startsWith(root + "/"))
  throw Error("Choose an output directory outside the checkout");
if (statSync(out).mode & 0o077)
  throw Error("Use a private output directory (0700)");
const stage = join(mkdtempSync(join(out, "source-")), "AssistantDemo");
cpSync(join(import.meta.dir, "src"), join(stage, "src"), { recursive: true });
cpSync(
  join(import.meta.dir, "AndroidManifest.xml"),
  join(stage, "AndroidManifest.xml"),
);
cpSync(join(input, "res"), join(stage, "res"), {
  recursive: true,
  filter: (path) => !path.endsWith("voice_interaction.xml"),
});
// The assistant's screens use some of Quick Chat's strings.
cpSync(join(root, "apps/QuickChat/res"), join(stage, "res"), {
  recursive: true,
});
function change(s: string, pattern: string | RegExp, to: string) {
  const parts = s.split(pattern);
  if (parts.length !== 2) throw Error("Expected one match: " + pattern);
  return parts.join(to);
}
const pkg = "org.jesusos.assistant";
for (const name of [
  "ShareActivity",
  "AssistActivity",
  "LinkedPanel",
  "VisualActivity",
  "LocalThreads",
  "SharedDraft",
]) {
  const file = name + ".java";
  let s = readFileSync(
    join(input, "src/org/jesusos/assistant", file),
    "utf8",
  ).replaceAll(pkg, pkg + ".demo");
  if (name.endsWith("Activity")) {
    s = change(
      s,
      "getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);",
      "",
    );
  }
  if (name === "ShareActivity") {
    s = change(s, "Intent intent = getIntent();", "");
    s = change(
      s,
      "shared = read(intent);",
      "shared = SharedDraft.from(LinkedOutbox.LAB_QUOTE);",
    );
    s = change(
      s,
      /    \/\*\* Reads only the action[\s\S]*?    private void create\(\)/,
      "    private void create()",
    );
  }
  if (name === "AssistActivity") {
    s = change(s, "AskActivity.class", "VisualActivity.class");
    s = change(s, /        if \(AgentMode\.available.+\n/, "");
    s = change(
      s,
      "if (book.createDraft(incoming)) save();",
      "if (book.createDraft(incoming)) { book.edit(LinkedOutbox.LAB_INSTRUCTION); save(); }",
    );
    s = change(
      s,
      "draft = findViewById(R.id.draft);",
      "draft = findViewById(R.id.draft); draft.setKeyListener(null); draft.setFocusable(false);",
    );
    s = change(
      s,
      /        findViewById\(R.id.new_thread\).+\n        threads.setOnClickListener.+/,
      "        findViewById(R.id.new_thread).setVisibility(View.GONE); threads.setVisibility(View.GONE);",
    );
  }
  if (name === "LocalThreads") {
    // Each take replaces the previous synthetic draft, with a fresh local ID.
    s = change(
      s,
      "return create(context);",
      "entries.clear(); return create(context);",
    );
  }
  if (name === "LinkedPanel") {
    s = change(
      s,
      "record = next;",
      "record = next; LinkedOutbox.resume(request());",
    );
    s = change(
      s,
      "followup = activity.findViewById(R.id.linked_followup);",
      "followup = activity.findViewById(R.id.linked_followup); followup.setKeyListener(null); followup.setFocusable(false);",
    );
    s = change(s, 'record.optString("draft")', "LinkedOutbox.LAB_FOLLOW_UP");
    s = change(
      s,
      "visible(R.id.local_actions, !confirming);",
      "visible(R.id.local_actions, false);",
    );
    s = change(
      s,
      "visible(R.id.local_compose, !confirming);",
      "visible(R.id.local_compose, !confirming && request() == null);",
    );
  }
  if (name === "VisualActivity") {
    // Preserve the actual consent, interruption, rendering and result code.
    // Omit all permission, capture and picker paths from the generated source.
    s = change(
      s,
      "import android.app.voiceinteraction.VoiceInteractionManager;",
      "",
    );
    s = change(
      s,
      /        \/\/ Always consumed[\s\S]*?        registerReceiver\(/,
      "        if (!AssistActivity.unlocked(this)) return;\n        registerReceiver(",
    );
    s = change(
      s,
      /        on\(R.id.visual_enable,[\s\S]*?        on\(R.id.visual_remove,/,
      "        on(R.id.visual_remove,",
    );
    s = change(
      s,
      /        if \(raw != null\) \{[\s\S]*?    public Object onRetainNonConfigurationInstance/,
      `        if (held == null) {
            shot = new Shot(VisualOutbox.sample(), BROWSER, true);
        } else {
            shot = held.shot;
            request = held.request;
        }
        render();
    }

    @Override
    public Object onRetainNonConfigurationInstance`,
    );
    s = change(
      s,
      /    private boolean screenshotsEnabled\([\s\S]*?    \/\/ Review/,
      "    // Review",
    );
    s = change(
      s,
      /        boolean setup = [\s\S]*?        visible\(R.id.visual_review,/,
      `        visible(R.id.visual_enable, false);
        visible(R.id.visual_access, false);
        visible(R.id.visual_opt_in, false);
        visible(R.id.visual_pick, false);
        visible(R.id.visual_text_only, false);
        visible(R.id.visual_review,`,
    );
  }
  writeFileSync(join(stage, "src", file), s);
}
function labels(file: string, entries: Record<string, string>) {
  const strings = join(stage, "res/values", file);
  let xml = readFileSync(strings, "utf8");
  for (const [id, value] of Object.entries(entries)) {
    xml = change(
      xml,
      new RegExp('<string name="' + id + '">[^<]*</string>'),
      '<string name="' + id + '">' + value + "</string>",
    );
  }
  writeFileSync(strings, xml);
}
labels("strings.xml", {
  app_name: "JesusOS Demo",
  visual_open: "Image lab",
  location: "JesusOS · Offline demo",
  share_title: "Demo · Selected text",
  share_description:
    "Synthetic selection from Browser. Create a draft to replay the recorded conversation offline.",
  draft_status: "Synthetic instruction · No data leaves this device.",
  linked_scope: "Synthetic prompt",
  linked_review: "Review request",
  linked_consent_new:
    "Recorded destination\\nT3 Code / render-farm / JesusOS Lab\\nNew thread\\n\\nQuote\\n%1$s\\n\\nInstruction\\n%2$s",
  linked_consent_followup:
    "Recorded destination\\nT3 Code / render-farm / JesusOS Lab\\nSame thread · %1$s\\n\\nInstruction\\n%2$s",
  linked_consent_title: "Review recorded request",
  linked_disclosure_new:
    "Demo only. Confirm to replay the recorded answer locally. Nothing is sent.",
  linked_disclosure_followup:
    "Demo only. Confirm to replay the recorded follow-up locally. Nothing is sent.",
  linked_status: "Offline replay · %1$s\\nInstruction: %2$s",
  linked_thread: "Thread: %1$s",
  linked_reply: "Recorded reply:\\n%1$s",
});
labels("visual.xml", {
  visual_title: "Demo · Sample image",
  visual_title_review: "Demo · Review image",
  visual_title_result: "Demo · Recorded result",
  visual_destination_label: "Recorded destination",
  visual_image_lab: "Synthetic sample enlarged",
  visual_expired: "The review expired. Tap Review to try again.",
  visual_interrupted: "The review was interrupted. Tap Review to continue.",
  visual_empty: "Sample removed. Close and reopen Image lab to replay.",
  visual_caption_exact: "Synthetic Browser sample · 150 × 60 pixels",
  visual_caption_sent: "Synthetic panel from the recorded example",
  visual_disclosure_access: "Offline replay with synthetic colors.",
  visual_disclosure_file: "No screenshot is taken or file transferred.",
  visual_disclosure_history: "Confirm to show the recorded answer locally.",
  visual_reply_label: "Recorded reply",
});
const build = Bun.spawnSync(
  ["bash", join(root, "apps/Assistant/build.sh"), out, stage],
  { stdout: "inherit", stderr: "inherit" },
);
process.exit(build.exitCode);
