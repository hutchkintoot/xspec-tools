package io.github.hutchkintoot.xspec.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which reports count when several folders have results for the same tests. */
class ReportsTest {

    @TempDir
    Path tmp;

    private Path root;
    private Path maven;
    private Path editor;
    private Reports reports;

    @BeforeEach
    void setUp() {
        root = tmp.toAbsolutePath().normalize();
        maven = root.resolve("xspec/target/xspec-reports/junit");
        editor = root.resolve("target/xspec-reports/junit");
        reports = new Reports();
        reports.addRoot(root);
    }

    @Test
    void newerPassHidesOlderFailureInAnotherFolder() throws Exception {
        report(maven, "a", 1000, failure("a.xspec", "old"));
        report(editor, "a", 2000, "");
        reports.refresh();
        assertEquals(List.of(), names("a.xspec"));
    }

    @Test
    void newestCountsWhicheverFolderItIsIn() throws Exception {
        report(maven, "a", 2000, failure("a.xspec", "new"));
        report(editor, "a", 1000, failure("a.xspec", "old"));
        reports.refresh();
        assertEquals(List.of("new"), names("a.xspec"));
    }

    @Test
    void newReportUpdatesTheFilesOfTheOneItReplaces() throws Exception {
        report(maven, "a", 1000, failure("shared.xspec", "old"));
        reports.refresh();
        assertEquals(List.of("old"), names("shared.xspec"));
        report(editor, "a", 2000, "");
        assertTrue(reports.refresh().contains(root.resolve("shared.xspec")));
        assertEquals(List.of(), names("shared.xspec"));
    }

    @Test
    void passOfOneTestFileKeepsAnothersFailureInASharedFile() throws Exception {
        report(maven, "a", 1000, failure("shared.xspec", "from a"));
        report(editor, "b", 2000, "");
        reports.refresh();
        assertEquals(List.of("from a"), names("shared.xspec"));
    }

    @Test
    void olderReportCountsAgainWhenTheNewestIsDeleted() throws Exception {
        report(maven, "a", 1000, failure("a.xspec", "old"));
        report(editor, "a", 2000, "");
        reports.refresh();
        Files.delete(editor.resolve("TEST-a.xml"));
        assertTrue(reports.refresh().contains(root.resolve("a.xspec")));
        assertEquals(List.of("old"), names("a.xspec"));
    }

    @Test
    void foldersFromTheSettingsReplaceEarlierOnes(@TempDir Path elsewhere) throws Exception {
        report(elsewhere.resolve("junit"), "a", 1000, failure("a.xspec", "elsewhere"));
        reports.setReportsDirectories(List.of(elsewhere));
        reports.refresh();
        assertEquals(List.of("elsewhere"), names("a.xspec"));
        reports.setReportsDirectories(List.of());
        assertTrue(reports.refresh().contains(root.resolve("a.xspec")));
        assertEquals(List.of(), names("a.xspec"));
    }

    private List<String> names(String file) {
        return reports.resultsFor(root.resolve(file)).stream().map(Reports.Result::name).toList();
    }

    private static String failure(String file, String name) {
        return "<testcase file=\"" + file + "\" line=\"3\" name=\"" + name + "\"><failure message=\"m\"/></testcase>";
    }

    private void report(Path dir, String test, long mtime, String testcases) throws IOException {
        Files.createDirectories(dir);
        Path file = Files.writeString(dir.resolve("TEST-" + test + ".xml"), "<testsuites><testsuite file=\"" + test
                + ".xspec\"><properties><property name=\"xspec.root\" value=\"" + root + "\"/></properties>"
                + testcases + "</testsuite></testsuites>");
        Files.setLastModifiedTime(file, FileTime.fromMillis(mtime));
    }
}
