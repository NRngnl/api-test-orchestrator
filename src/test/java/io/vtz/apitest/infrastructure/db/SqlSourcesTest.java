package io.vtz.apitest.infrastructure.db;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlSourcesTest {
    @TempDir
    Path directory;

    @Test
    void directoryFilesLoadInNameOrderAndSkipOtherFilesAndSubdirectories() throws IOException {
        Path sources = Files.createDirectory(directory.resolve("sources"));
        Files.writeString(sources.resolve("b.sql"), "b");
        Files.writeString(sources.resolve("a.sql"), "a");
        Files.writeString(sources.resolve("10.sql"), "ten");
        Files.writeString(sources.resolve("2.sql"), "two");
        Files.writeString(sources.resolve("notes.txt"), "text");
        Files.writeString(Files.createDirectory(sources.resolve("nested")).resolve("c.sql"), "c");

        assertEquals(List.of("10.sql", "2.sql", "a.sql", "b.sql"), names(SqlSources.resolve(List.of(sources))));
    }

    @Test
    void entriesLoadInTheListedOrderAndExplicitFilesNeedNoExtension() throws IOException {
        Path second = Files.writeString(directory.resolve("z.sql"), "z");
        Path first = Files.writeString(directory.resolve("seed.txt"), "seed");

        assertEquals(List.of("seed.txt", "z.sql"), names(SqlSources.resolve(List.of(first, second))));
        assertEquals(List.of("z.sql", "seed.txt"), names(SqlSources.resolve(List.of(second, first))));
    }

    @Test
    void hashChangesWithContentNameAndOrderButNotWithLocation() throws IOException {
        Path one = Files.writeString(Files.createDirectory(directory.resolve("one")).resolve("a.sql"), "SELECT 1;");
        Path moved = Files.writeString(Files.createDirectory(directory.resolve("two")).resolve("a.sql"), "SELECT 1;");
        Path changed = Files.writeString(Files.createDirectory(directory.resolve("three")).resolve("a.sql"), "SELECT 2;");
        Path renamed = Files.writeString(Files.createDirectory(directory.resolve("four")).resolve("b.sql"), "SELECT 1;");

        String hash = SqlSources.resolve(List.of(one)).hash(List.of());

        assertEquals(hash, SqlSources.resolve(List.of(moved)).hash(List.of()));
        assertNotEquals(hash, SqlSources.resolve(List.of(changed)).hash(List.of()));
        assertNotEquals(hash, SqlSources.resolve(List.of(renamed)).hash(List.of()));
        assertNotEquals(SqlSources.resolve(List.of(one, changed)).hash(List.of()), SqlSources.resolve(List.of(changed, one)).hash(List.of()));
        assertEquals(64, hash.length());
    }

    @Test
    void hashSeparatesFileBoundaries() throws IOException {
        Path ab = Files.writeString(Files.createDirectory(directory.resolve("ab")).resolve("x.sql"), "ab");
        Path a = Files.writeString(Files.createDirectory(directory.resolve("a")).resolve("x.sql"), "a");
        Path b = Files.writeString(Files.createDirectory(directory.resolve("b")).resolve("x.sql"), "b");

        assertNotEquals(SqlSources.resolve(List.of(ab)).hash(List.of()), SqlSources.resolve(List.of(a, b)).hash(List.of()));
    }

    @Test
    void missingPathAndEmptyDirectoryFailNamingThePath() throws IOException {
        Path missing = directory.resolve("absent.sql");
        Path empty = Files.createDirectory(directory.resolve("empty"));

        assertTrue(assertThrows(IllegalArgumentException.class, () -> SqlSources.resolve(List.of(missing)))
                .getMessage().contains(missing.toString()));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> SqlSources.resolve(List.of(empty)))
                .getMessage().contains(empty.toString()));
    }

    private static List<String> names(SqlSources sources) {
        return sources.files().stream().map(SqlSources.SqlFile::name).toList();
    }
}
