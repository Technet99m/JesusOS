package org.jesusos.draftbox;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** One private UTF-8 file per recipient. No file means no draft. */
final class Drafts {
    private final File directory;

    Drafts(File files) {
        directory = new File(files, "drafts");
    }

    String read(Recipient recipient) throws IOException {
        File file = file(recipient);
        if (!file.exists()) return "";
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    /** Returns once the draft has replaced the old one. An empty draft removes it. */
    void write(Recipient recipient, String text) throws IOException {
        File file = file(recipient);
        if (text.isEmpty()) {
            Files.deleteIfExists(file.toPath());
            return;
        }
        Files.createDirectories(directory.toPath());
        File next = new File(directory, file.getName() + ".new");
        try (FileOutputStream out = new FileOutputStream(next)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE);
    }

    private File file(Recipient recipient) {
        return new File(directory, recipient.id + ".txt");
    }
}
