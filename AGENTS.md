# JesusOS releases

- Open development PRs against `main` in `Technet99m/JesusOS`. Keep the PR number and commit in the test report.
- For a user-facing emulator build, use the fetched `origin/main` commit. For a OnePlus OTA, use the fetched `origin/prod` commit after a [release PR](tools/ota/README.md#promote-a-release).
- Only show a PR build on the user's emulator or offer it as an OTA if the user explicitly asks to preview that PR on that target. Pin the PR head and label the preview with its PR number and commit. Permission for one target does not cover the other.
- Isolated tests can run before merge. A merge does not authorize publishing, installing or rebooting.
