package io.github.tomcatupgrader.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class FileUtilTest {

    @TempDir Path temp;

    @Test
    void siblingsWithACommonNamePrefixAreSeparate() throws IOException {
        Path shop = Files.createDirectories(temp.resolve("shop"));
        FileUtil.requireSeparatePaths(shop, temp.resolve("shop-new"));
        FileUtil.requireSeparatePaths(shop, temp.resolve("shop2/out"));
        assertThrows(IllegalArgumentException.class, () -> FileUtil.requireSeparatePaths(shop, shop.resolve("out")));
        assertThrows(IllegalArgumentException.class, () -> FileUtil.requireSeparatePaths(shop, temp));
        assertThrows(IllegalArgumentException.class, () -> FileUtil.requireSeparatePaths(shop, shop));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void aDanglingLinkAtTheDestinationIsReplaced() throws IOException {
        Path from = Files.writeString(temp.resolve("server.xml"), "<Server/>");
        Path to = Files.createSymbolicLink(temp.resolve("out.xml"), temp.resolve("missing/target.xml"));
        FileUtil.copyFile(from, to);
        assertFalse(Files.isSymbolicLink(to));
        assertEquals("<Server/>", Files.readString(to));
        assertFalse(Files.exists(temp.resolve("missing")));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void aLinkInsideAnExistingOutputCannotLeadIntoTheInput() throws IOException {
        Path in = Files.createDirectories(temp.resolve("in/sub"));
        Files.writeString(in.resolve("a.txt"), "a");
        Path out = Files.createDirectories(temp.resolve("out"));
        Files.createSymbolicLink(out.resolve("sub"), in);
        assertThrows(IllegalArgumentException.class, () -> FileUtil.copyTree(temp.resolve("in"), out));
        try (var files = Files.list(in)) {
            assertEquals(1, files.count(), "nothing may be written into the input");
        }
        assertTrue(Files.isSymbolicLink(out.resolve("sub")));
        assertTrue(Files.exists(out.resolve("sub"), LinkOption.NOFOLLOW_LINKS));
    }
}
