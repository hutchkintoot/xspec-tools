package io.github.hutchkintoot.xspec.lsp;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * The results of the last runs, read from the JUnit reports the runner writes (by the Maven plugin, the command
 * or a task in the editor): the failed and erroring test cases of each XSpec file, at their places.
 * <p>
 * Reports are found in {@code xspec-reports/junit} folders below the workspace roots, and read again when they
 * change. Only reports that name their {@code xspec.root} (from runner 0.10.0) can be placed.
 * <p>
 * When several folders have a report of the same test file, only the newest counts. That goes by the file that was
 * run, not the file a failure is in: a scenario file shared by two tests keeps the failures of both.
 */
final class Reports {

    /** One failed or erroring test case. {@code line} is 0 when the report does not say. */
    record Result(Path file, int line, String name, String message, boolean error) {}

    private static final int MAX_DEPTH = 6;
    private static final Set<String> SKIP = Set.of(".git", "node_modules", ".idea", ".zed", ".vscode", "src");

    private final List<Path> roots = new ArrayList<>();
    private final List<Path> extraDirs = new ArrayList<>();
    private volatile List<Path> dirs = List.of();
    private volatile long scannedAt;
    /** Per report file: its modification time, and its results by the test file that was run. */
    private final Map<Path, Long> stamps = new HashMap<>();
    private final Map<Path, Map<Path, List<Result>>> byReport = new HashMap<>();
    /** The results that count, by the file they are in. */
    private volatile Map<Path, List<Result>> current = Map.of();

    synchronized void addRoot(Path root) {
        roots.add(root);
        scannedAt = 0;
    }

    /** The reports folders given in the settings, instead of earlier ones ({@code junit/} below them is read). */
    synchronized void setReportsDirectories(List<Path> given) {
        extraDirs.clear();
        given.forEach(dir -> extraDirs.add(dir.resolve("junit")));
        scannedAt = 0;
    }

    /**
     * Reads the reports that changed since the last call.
     *
     * @return the files whose results changed
     */
    synchronized Set<Path> refresh() {
        if (System.currentTimeMillis() - scannedAt > 30_000) {
            // Searched now and then; the usual place is also looked at every time, so a first run shows at once.
            Set<Path> found = new java.util.LinkedHashSet<>(extraDirs);
            for (Path root : roots) {
                found.add(root.resolve("target/xspec-reports/junit"));
                List<Path> deeper = new ArrayList<>();
                scan(root, deeper);
                found.addAll(deeper);
            }
            dirs = List.copyOf(found);
            scannedAt = System.currentTimeMillis();
        }
        Set<Path> seen = new java.util.HashSet<>();
        for (Path dir : dirs) {
            try (Stream<Path> files = Files.list(dir)) {
                for (Path report : files.filter(Reports::isReport).toList()) {
                    seen.add(report);
                    long mtime = Files.getLastModifiedTime(report).toMillis();
                    Long old = stamps.get(report);
                    if (old != null && old == mtime) {
                        continue;
                    }
                    stamps.put(report, mtime);
                    byReport.put(report, read(report));
                }
            } catch (IOException e) {
                // the folder went away; its reports are dropped below
            }
        }
        byReport.keySet().retainAll(seen);
        stamps.keySet().retainAll(seen);

        Map<Path, List<Result>> before = current;
        current = newest();
        Set<Path> changed = new java.util.HashSet<>(before.keySet());
        changed.addAll(current.keySet());
        changed.removeIf(file -> before.getOrDefault(file, List.of()).equals(resultsFor(file)));
        return changed;
    }

    /** The results of the newest report of each test file, by the file they are in. */
    private Map<Path, List<Result>> newest() {
        Map<Path, Path> reportOf = new TreeMap<>();
        byReport.forEach((report, results) -> {
            for (Path test : results.keySet()) {
                reportOf.merge(test, report, (a, b) -> newer(a, b));
            }
        });
        Map<Path, List<Result>> out = new HashMap<>();
        reportOf.forEach((test, report) -> {
            for (Result r : byReport.get(report).get(test)) {
                out.computeIfAbsent(r.file(), k -> new ArrayList<>()).add(r);
            }
        });
        return out;
    }

    /** The one written last; the path decides between equal times, so that the choice is stable. */
    private Path newer(Path a, Path b) {
        int byTime = stamps.get(a).compareTo(stamps.get(b));
        return (byTime != 0 ? byTime : a.compareTo(b)) >= 0 ? a : b;
    }

    /** The failed and erroring test cases written in {@code file}. */
    List<Result> resultsFor(Path file) {
        return current.getOrDefault(file, List.of());
    }

    private static boolean isReport(Path p) {
        String name = p.getFileName().toString();
        return name.startsWith("TEST-") && name.endsWith(".xml");
    }

    private static void scan(Path root, List<Path> found) {
        if (!Files.isDirectory(root)) {
            return;
        }
        try {
            Files.walkFileTree(root, Set.of(), MAX_DEPTH, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                    if (name.equals("junit") && dir.getParent() != null
                            && dir.getParent().getFileName().toString().equals("xspec-reports")) {
                        found.add(dir);
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return !dir.equals(root) && SKIP.contains(name) ? FileVisitResult.SKIP_SUBTREE
                            : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            // nothing found there
        }
    }

    /** The failed and erroring test cases of one JUnit report, by the test file that was run. */
    static Map<Path, List<Result>> read(Path report) {
        Map<Path, List<Result>> out = new LinkedHashMap<>();
        Document doc;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            doc = factory.newDocumentBuilder().parse(report.toFile());
        } catch (Exception e) {
            return out; // being written, or not a report
        }
        for (Element suite : children(doc.getDocumentElement(), "testsuite")) {
            Path root = root(suite);
            String suiteFile = suite.getAttribute("file");
            if (root == null || suiteFile.isEmpty()) {
                continue;
            }
            // A test file that passed gets an entry too, so that it replaces the results of older reports.
            List<Result> results = out.computeIfAbsent(root.resolve(suiteFile).normalize(), k -> new ArrayList<>());
            for (Element testcase : children(suite, "testcase")) {
                String file = testcase.getAttribute("file");
                Path path = root.resolve(file.isEmpty() ? suiteFile : file).normalize();
                int line = parse(testcase.getAttribute("line"));
                for (Element problem : children(testcase)) {
                    boolean error = problem.getTagName().equals("error");
                    if (!error && !problem.getTagName().equals("failure")) {
                        continue;
                    }
                    String text = problem.getTextContent() == null ? "" : problem.getTextContent().strip();
                    String message = text.isEmpty() ? problem.getAttribute("message") : text;
                    results.add(new Result(path, line, testcase.getAttribute("name"), message, error));
                }
            }
        }
        return out;
    }

    private static Path root(Element suite) {
        for (Element properties : children(suite, "properties")) {
            for (Element property : children(properties, "property")) {
                if (property.getAttribute("name").equals("xspec.root")) {
                    try {
                        return Path.of(property.getAttribute("value")).toAbsolutePath().normalize();
                    } catch (RuntimeException e) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    private static int parse(String value) {
        try {
            return value.isEmpty() ? 0 : Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static List<Element> children(Element parent, String name) {
        return children(parent).stream().filter(e -> e.getTagName().equals(name)).toList();
    }

    private static List<Element> children(Element parent) {
        List<Element> out = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e) {
                out.add(e);
            }
        }
        return out;
    }
}
