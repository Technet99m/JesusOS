package org.jesusos.phoneagent;

/** Per-run retry budget. A new observation alone is not proof that an action made progress. */
final class ProgressGuard {
    private int skipped, unchanged;

    boolean exhausted(String last, boolean changed) {
        // A moving UI can invalidate every pending decision even though its pixels keep changing.
        boolean missed = "changed".equals(last) || "covered".equals(last);
        skipped = missed ? skipped + 1 : 0;
        unchanged = changed ? 0 : unchanged + 1;
        return skipped >= 3 || unchanged >= 5;
    }
}
