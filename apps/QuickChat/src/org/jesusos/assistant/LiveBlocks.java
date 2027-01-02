package org.jesusos.assistant;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits an answer into the blocks the log draws: text, code, tables and pictures. An answer that
 * is still being written may end inside a block. No Android code.
 */
final class LiveBlocks {
    enum Kind {
        /** {@code text} is Markdown for {@link LiveReplyText}. */
        TEXT,
        /** {@code text} is exact, {@code title} is the file name or language, or empty. */
        CODE,
        /** {@code rows} holds Markdown cells. The first row is the header. */
        TABLE,
        /** {@code text} is the path or address, {@code title} the description. */
        PICTURE
    }

    static final class Block {
        final Kind kind;
        final String title, text;
        final List<List<String>> rows;

        Block(Kind kind, String title, String text, List<List<String>> rows) {
            this.kind = kind;
            this.title = title;
            this.text = text;
            this.rows = rows;
        }

        boolean same(Block other) {
            return kind == other.kind
                    && title.equals(other.title)
                    && text.equals(other.text)
                    && java.util.Objects.equals(rows, other.rows);
        }
    }

    // A table can be as long as the answer. More than this isn't read on a phone.
    private static final int MAX_COLUMNS = 24, MAX_ROWS = 200;

    private final List<Block> out = new ArrayList<>();
    private final StringBuilder text = new StringBuilder();

    static List<Block> of(String markdown) {
        LiveBlocks blocks = new LiveBlocks();
        blocks.read(markdown.replace("\r\n", "\n").split("\n", -1));
        blocks.flush();
        return blocks.out;
    }

    private void read(String[] lines) {
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i], bare = line.strip();
            String fence = fence(bare);
            if (fence != null) {
                flush();
                int indent = line.length() - line.stripLeading().length();
                StringBuilder code = new StringBuilder();
                int from = ++i;
                for (; i < lines.length && !closes(lines[i].strip(), fence); i++) {
                    if (i > from) code.append('\n');
                    code.append(unindent(lines[i], indent));
                }
                out.add(new Block(Kind.CODE, title(bare.substring(fence.length())), code + "", null));
            } else if (bare.contains("|") && i + 1 < lines.length && rule(lines[i + 1])) {
                flush();
                List<List<String>> rows = new ArrayList<>();
                rows.add(cells(bare));
                for (i += 2; i < lines.length && lines[i].contains("|"); i++)
                    if (rows.size() < MAX_ROWS) rows.add(cells(lines[i].strip()));
                i--;
                out.add(new Block(Kind.TABLE, "", "", rows));
            } else if (!picture(bare)) {
                text.append(line).append('\n');
            }
        }
    }

    private void flush() {
        if (text.toString().isBlank()) {
            text.setLength(0);
            return;
        }
        // Keep indentation, which lists need, but no blank lines around the block.
        int from = 0;
        while (text.charAt(from) == '\n') from++;
        out.add(new Block(Kind.TEXT, "", text.substring(from).stripTrailing(), null));
        text.setLength(0);
    }

    /** A picture on a line of its own. One inside a sentence stays a link. */
    private boolean picture(String line) {
        if (!line.startsWith("![") || !line.endsWith(")")) return false;
        int middle = line.indexOf("](");
        if (middle < 0) return false;
        String target = target(line.substring(middle + 2, line.length() - 1));
        if (target.isEmpty() || target.contains("](")) return false;
        flush();
        out.add(new Block(Kind.PICTURE, line.substring(2, middle).strip(), target, null));
        return true;
    }

    /** Without the angle brackets and the title that Markdown allows. */
    static String target(String inside) {
        String s = inside.strip();
        if (s.startsWith("<")) {
            int end = s.indexOf('>');
            return end < 0 ? "" : s.substring(1, end);
        }
        int title = s.indexOf(" \"");
        return (title < 0 ? s : s.substring(0, title)).strip();
    }

    private static String fence(String line) {
        for (char c : new char[] {'`', '~'}) {
            int n = 0;
            while (n < line.length() && line.charAt(n) == c) n++;
            if (n >= 3 && line.indexOf('`', n) < 0) return line.substring(0, n);
        }
        return null;
    }

    private static boolean closes(String line, String fence) {
        if (line.length() < fence.length()) return false;
        for (int i = 0; i < line.length(); i++) if (line.charAt(i) != fence.charAt(0)) return false;
        return true;
    }

    private static String unindent(String line, int indent) {
        int n = 0;
        while (n < indent && n < line.length() && line.charAt(n) == ' ') n++;
        return line.substring(n);
    }

    /** "sh title=backup.sh", "sh backup.sh" and "backup.sh" all name the file. */
    private static String title(String info) {
        String best = "";
        for (String word : info.strip().split("\\s+")) {
            String name =
                    word.replaceFirst("^(title|file|filename)=", "").replaceAll("[\"'{}]", "");
            if (best.isEmpty() || !best.contains(".") && name.contains(".")) best = name;
        }
        // Plain text needs no title that says so.
        return best.equals("text") || best.equals("plaintext") || best.equals("txt") ? "" : best;
    }

    private static boolean rule(String line) {
        String s = line.strip();
        return s.contains("-") && s.contains("|") && s.matches("[|:\\- \\t]+");
    }

    private static List<String> cells(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean code = false;
        for (int i = line.startsWith("|") ? 1 : 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < line.length() && line.charAt(i + 1) == '|') {
                cell.append('|');
                i++;
            } else if (c == '|' && !code) {
                cells.add(cell.toString().strip());
                cell.setLength(0);
            } else {
                if (c == '`') code = !code;
                cell.append(c);
            }
        }
        if (!cell.toString().isBlank()) cells.add(cell.toString().strip());
        return cells.size() > MAX_COLUMNS ? cells.subList(0, MAX_COLUMNS) : cells;
    }
}
