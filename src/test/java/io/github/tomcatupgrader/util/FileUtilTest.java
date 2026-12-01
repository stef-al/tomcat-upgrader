package io.github.tomcatupgrader.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;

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

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void anExistingOutputWithALinkIntoTheInputIsRefused() throws IOException {
        Path in = Files.createDirectories(temp.resolve("project/src"));
        Path out = Files.createDirectories(temp.resolve("copy"));
        Path elsewhere = Files.createDirectories(temp.resolve("logs"));
        Files.createSymbolicLink(out.resolve("logs"), elsewhere);
        Files.createSymbolicLink(out.resolve("dangling"), temp.resolve("missing"));
        FileUtil.requireNoLinksInto(out, List.of(in.getParent()));

        Files.createSymbolicLink(out.resolve("src"), in);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> FileUtil.requireNoLinksInto(out, List.of(in.getParent())));
        assertTrue(e.getMessage().contains("leads into the input"), e.getMessage());
        Files.delete(out.resolve("src"));
        // a dangling link is followed by a write: one that would create a file in the input counts too
        Files.createSymbolicLink(out.resolve("new.xml"), in.resolve("new.xml"));
        assertThrows(IllegalArgumentException.class, () -> FileUtil.requireNoLinksInto(out, List.of(in.getParent())));
        Files.delete(out.resolve("new.xml"));
        // a link to a directory that contains the input reaches it too
        Files.createSymbolicLink(out.resolve("up"), temp);
        assertThrows(IllegalArgumentException.class, () -> FileUtil.requireNoLinksInto(out, List.of(in.getParent())));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void anExistingOutputWithAHardLinkToAnInputFileIsRefused() throws IOException {
        Path pom = Files.writeString(Files.createDirectories(temp.resolve("project")).resolve("pom.xml"), "<project/>");
        Path out = Files.createDirectories(temp.resolve("copy/sub"));
        Path other = Files.writeString(temp.resolve("other.txt"), "x");
        Files.createLink(out.resolve("other.txt"), other);
        FileUtil.requireNoLinksInto(out.getParent(), List.of(pom.getParent()));

        Files.createLink(out.resolve("pom.xml"), pom);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> FileUtil.requireNoLinksInto(out.getParent(), List.of(pom.getParent())));
        assertTrue(e.getMessage().contains("hard link"), e.getMessage());
        assertEquals("<project/>", Files.readString(pom));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void hardLinksAreFoundWithoutLinkCounts() throws IOException {
        // as on Windows, where neither link counts nor file keys are available
        Path pom = Files.writeString(Files.createDirectories(temp.resolve("project")).resolve("pom.xml"), "<project/>");
        Path out = Files.createDirectories(temp.resolve("copy"));
        Files.copy(pom, out.resolve("same-size-and-time.xml"), java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
        FileUtil.requireNoLinksInto(out, List.of(pom.getParent()), false);
        Files.createLink(out.resolve("pom.xml"), pom);
        assertThrows(IllegalArgumentException.class,
                () -> FileUtil.requireNoLinksInto(out, List.of(pom.getParent()), false));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void anUnreadableDirectoryFailsTheCopy() throws IOException {
        Path in = Files.createDirectories(temp.resolve("project/src/main/resources"));
        Files.writeString(in.resolve("app.properties"), "k=v");
        Files.setPosixFilePermissions(in, java.util.Set.of());
        try {
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isReadable(in), "needs a user without root rights");
            assertThrows(java.nio.file.AccessDeniedException.class,
                    () -> FileUtil.copyTree(temp.resolve("project"), temp.resolve("copy")));
        } finally {
            Files.setPosixFilePermissions(in, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void copyTreeLeavesOutSkippedDirectories() throws IOException {
        Path in = Files.createDirectories(temp.resolve("project/src"));
        Files.writeString(in.resolve("A.java"), "class A {}");
        Files.writeString(Files.createDirectories(temp.resolve("project/target")).resolve("A.class"), "");
        Files.writeString(Files.createDirectories(temp.resolve("project/src/target")).resolve("B.txt"), "");
        Path out = temp.resolve("copy");
        FileUtil.copyTree(in.getParent(), out, dir -> FileUtil.fileName(dir).equals("target"));
        assertEquals("class A {}", Files.readString(out.resolve("src/A.java")));
        assertFalse(Files.exists(out.resolve("target")));
        assertFalse(Files.exists(out.resolve("src/target")));
    }
}
