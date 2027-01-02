# Quick Chat

Quick Chat is the floating card of T3 Code: a small terminal over the app in front. It is built into the assistant package, from its own source and resources. It talks only to [jesusd](../../tools/local-agent/jesusd/replies.md), which follows the T3 thread.

- **Ask:** hold Power, press Meta+Space or swipe up from a bottom corner, then type. The swipe always starts a new chat. The card says whether the screen goes along, and **✕** beside it leaves it out. If another machine is linked, a line in the card says where the chat runs.
- **Watch:** the small card shows the request, the steps and the progress squares. Swipe up or tap it for the whole log with tables, code, pictures and files. Swipe down or press Back to make it smaller again.
- **Minimize:** **–** or a swipe down leaves a line at the bottom of the screen. The run goes on. Two or three chats share the line, and from four on it is one summary that names what needs you. Tap it for the running chats, or swipe up for all chats with search. [SystemUI makes the app leave room for it](../../ui/ask/README.md#quick-chat). While a keyboard is open the line is away, and the app keeps the room for it. Only **Undo** shows then, below the status bar, so that it stays clear of a field above the keyboard and its Send button. For those seconds it covers what the app has at the top. That can be the edited field itself, such as an address bar. Close the keyboard to move the line back to the bottom.
- **Answer:** when the agent needs an approval or has a question, the card shows what it wants to do and the buttons for it. Tapping one answers that request and no other. If the request changed in the meantime, nothing is sent and the card shows the new one. If the small card can't show all of an approval, as in landscape or with large text, its main button is **Show all**. The full view then starts at the request and has the button to allow it below. **Skip** is always there. Requests the phone only got in part are answered in T3 Code.
- **Reply** continues the same thread. **Stop** ends the run and keeps what was written. **Open in T3 Code** shows the same conversation there.
- **Rewrite:** select text in any app and choose **Rewrite** from the text menu, or open Quick Chat over a message you are writing. Pick **shorter**, **politer** or **fix typos**, or type what should change. The answer is only the new text. **Replace** puts it in the field, and **Undo** on the line takes it back. If Phone Use can’t tie the selection to one chat, the card offers **Copy** instead. That is always so in Messages in landscape with the keyboard open, because Messages hides the recipient there. A swipe up shows what changed. In landscape with the keyboard open, the button itself says **Copied**. Nothing is sent to the recipient. Some apps and system screens hide windows above them, such as the contact editor. There the prompt opens as a dialog without the text, and says so.
- **Send again** repeats the same command, which T3 runs only once. After a restart, **Check status** looks up the saved message or turn.

The card is an ordinary overlay window (`TYPE_APPLICATION_OVERLAY`). The keyboard, status bar and notification shade stay above it. It leaves the screen while the phone is locked and while T3 Code is open. The agent can start [Phone Use](../PhoneAgent/README.md) while the card shows its run, but not once the chat is minimized or from the dialog over a screen that hides overlays. While Phone Use works, the card and the line are away. The notification says that a reply is ready, never what it says.

Only the environment, thread, turn and message IDs are saved, for up to six hours or until the chat is closed. Questions, replies and pictures stay in memory. The microphone appears only if the phone has a speech recognizer.

## Code

`LiveReply` owns the card, the line and the list of chats. Each `LiveChat` has one `ReplyStream`. `LiveReplyState`, `LiveReplySteps`, `LiveAsk`, `LiveBlocks`, `LiveClaim`, `LiveDiff`, `LivePlace`, `LiveRoom`, `LiveTouch`, `LiveUndo` and `RewriteField` decide what is shown and have no Android code. `LiveCard` and `LiveLog` draw it. `LiveReplyShield` takes the second half of a double tap, so that it doesn't press a key of the app behind. `ReplyService` keeps the process alive during a run.

The window title `Agents reply` must stay as it is. The [keyboard guard](../../ui/ask/README.md#keyboard-focus) in the system server looks for it.

The [assistant's tests](../JesusAssistant/README.md#verify) include the ones here.
