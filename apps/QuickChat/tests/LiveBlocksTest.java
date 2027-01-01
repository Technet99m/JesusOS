package org.jesusos.assistant;

import java.util.List;
import org.jesusos.assistant.LiveBlocks.Block;
import org.jesusos.assistant.LiveBlocks.Kind;

public final class LiveBlocksTest {
    private static void check(boolean passed) {
        if (!passed) throw new AssertionError();
    }

    private static void is(Block block, Kind kind, String title, String text) {
        check(block.kind == kind && block.title.equals(title) && block.text.equals(text));
    }

    public static void main(String[] args) {
        List<Block> b =
                LiveBlocks.of(
                        "First\nline\n\n```sh title=backup.sh\ncp a b\n\ncp `c` | d\n```\n"
                                + "| A | B |\n|---|:-:|\n| 1 | `x|y` |\n| 2 | a\\|b |\n"
                                + "![A plan](/data/plan (1).png)\nEnd");
        check(b.size() == 5);
        is(b.get(0), Kind.TEXT, "", "First\nline");
        is(b.get(1), Kind.CODE, "backup.sh", "cp a b\n\ncp `c` | d");
        check(b.get(2).kind == Kind.TABLE);
        check(
                b.get(2)
                        .rows
                        .equals(
                                List.of(
                                        List.of("A", "B"),
                                        List.of("1", "`x|y`"),
                                        List.of("2", "a|b"))));
        is(b.get(3), Kind.PICTURE, "A plan", "/data/plan (1).png");
        is(b.get(4), Kind.TEXT, "", "End");

        // An answer that is still being written.
        b = LiveBlocks.of("Here:\n```kt\nval a = 1");
        check(b.size() == 2);
        is(b.get(1), Kind.CODE, "kt", "val a = 1");
        check(LiveBlocks.of("").isEmpty() && LiveBlocks.of("\n\n").isEmpty());
        b = LiveBlocks.of("```\n");
        is(b.get(0), Kind.CODE, "", "");

        // A longer fence holds a shorter one, and a list indents its code.
        b = LiveBlocks.of("````md\n```\nx\n```\n````");
        check(b.size() == 1);
        is(b.get(0), Kind.CODE, "md", "```\nx\n```");
        is(LiveBlocks.of("  ```text\n  a\n    b\n  ```").get(0), Kind.CODE, "", "a\n  b");
        // A bar in a sentence isn't a table, and a picture in a sentence stays a link.
        check(LiveBlocks.of("a | b\nc").get(0).kind == Kind.TEXT);
        check(LiveBlocks.of("See ![x](y.png) here").get(0).kind == Kind.TEXT);
        check(b.get(0).same(LiveBlocks.of("````md\n```\nx\n```\n````").get(0)));
    }
}
