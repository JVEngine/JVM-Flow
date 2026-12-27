package io.jflow.intent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class LockFileTest {

    @Test
    void loadAndSaveRefuseSymbolicLinkLockFiles(@TempDir Path dir) throws IOException {
        Path target = dir.resolve("target.lock");
        Path readLink = dir.resolve("read.jflow.lock");
        Path writeLink = dir.resolve("write.jflow.lock");
        Files.writeString(target, "unchanged");
        try {
            Files.createSymbolicLink(readLink, target.getFileName());
            Files.createSymbolicLink(writeLink, target.getFileName());
        } catch (UnsupportedOperationException | IOException e) {
            assumeTrue(false, "symbolic links are unavailable: " + e.getMessage());
        }

        assertThrows(IllegalArgumentException.class, () -> LockFile.load(readLink));
        assertThrows(IllegalArgumentException.class, () -> LockFile.empty(writeLink).save());
        assertEquals("unchanged", Files.readString(target));
    }

    @Test
    void saveAtomicallyReplacesExistingLockContent(@TempDir Path dir) throws IOException {
        Path lockPath = dir.resolve("app.jflow.lock");
        Files.writeString(lockPath, "old content");
        LockFile lock = LockFile.empty(lockPath);
        lock.put(new LockFile.Entry("key", "intent", "goal", "resolver", "say 1"));

        lock.save();

        assertTrue(Files.readString(lockPath).contains("\"source\": \"say 1\""));
        assertEquals(1, LockFile.load(lockPath).size());
    }
}
