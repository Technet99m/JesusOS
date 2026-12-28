# Rewrite controller regression

Use a disposable x86_64 LineageOS userdebug guest with Phone Use enabled and the built-in assistant. Build with `apps/Assistant/build.sh "$out" apps/PhoneAgentTests/RewriteTests` and sign with the same disposable test key as the assistant. Never package this APK in an image. It runs as the assistant and stops the current card.

1. On a fresh [Draft Box](https://github.com/Technet99m/JesusOS/blob/78900382df06959242debc86ef83a452dc21b5cd/apps/DraftBox/README.md) fixture, launch with the string extra `fixture=occupied`. Open Jonah Pike, focus the editor containing `My own draft` and leave the caret at the end.
2. Through the isolated project runner, run `am instrument -w -r --user 0 -e scenario message org.jesusos.rewritetests/.RewriteTests`. Require `result=PASS` and code -1. The client requires the exact original excerpt, replaces it with multiline Unicode text, checks replay refusal, restores the original, and checks handle retirement.
3. Return to the list. Require `result=PASS` and code -1 from `am instrument -w -r --user 0 -e expect jonah_pike:TXkgb3duIGRyYWZ0 org.jesusos.draftbox/.DraftVerification`. This checks the only saved draft, including its recipient.
4. Repeat with only `own` selected and `scenario selection`. The client rejects disclosure of surrounding text.

For the card flow, check that choosing Rewrite removes the picture. Ask for a friendlier message. Before applying, change the draft, change the selection or switch to another conversation in the same activity. Each should leave the editor untouched. Test an unchanged message and selection separately, checking the saved UTF-8 bytes after replacement and after Undo.
