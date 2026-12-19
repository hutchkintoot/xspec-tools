package io.github.hutchkintoot.xspec.lsp;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DiagnosticRelatedInformation;
import org.eclipse.lsp4j.DiagnosticSeverity;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;

import io.github.hutchkintoot.xslt.core.XmlDoc;
import io.github.hutchkintoot.xspec.runner.Problem;

/** Turns compiler problems and run results into diagnostics on an XSpec document. */
final class Diagnostics {

    /** Attributes that name the files an XSpec file uses. */
    static final Set<String> FILE_ATTRIBUTES = Set.of("stylesheet", "schematron", "query-at", "href");

    private Diagnostics() {
    }

    static Range range(XmlDoc doc, int start, int end) {
        return new Range(new Position(doc.line(start), doc.column(start)), new Position(doc.line(end), doc.column(end)));
    }

    /** The name of an element's start tag. */
    static Range nameRange(XmlDoc doc, XmlDoc.Element e) {
        return range(doc, e.nameStart, e.nameEnd);
    }

    /**
     * A range for a problem reported at a 1-based line and column (SAX and Saxon give the end of the construct):
     * the name of the element whose start tag is there, else the text of the line.
     */
    static Range rangeAt(XmlDoc doc, int line, int column) {
        int offset = doc.offset(Math.max(0, line - 1), Math.max(0, column - 1));
        XmlDoc.Element e = doc.startTagAt(Math.max(0, offset - 1));
        if (e != null && doc.line(e.start) <= line - 1) {
            return nameRange(doc, e);
        }
        return lineRange(doc, line - 1);
    }

    /** The text of a 0-based line, without its indentation. */
    static Range lineRange(XmlDoc doc, int line) {
        int start = doc.offset(line, 0);
        int end = doc.offset(line, Integer.MAX_VALUE / 2);
        while (start < end && Character.isWhitespace(doc.text.charAt(start))) {
            start++;
        }
        return range(doc, start, Math.max(start, end));
    }

    private static Range rootRange(XmlDoc doc) {
        return doc.root == null ? new Range(new Position(0, 0), new Position(0, 0)) : nameRange(doc, doc.root);
    }

    /**
     * Compiler problems on the XSpec document: those in it at their place; those in the code under test or an
     * imported XSpec file on the attribute that names that file (with the place as related information); the
     * rest, such as problems in the compiled tests, on the root element. Warnings are kept only when they are
     * in the XSpec file itself, as the others are XSpec's or the language server of the code under test's.
     */
    static List<Diagnostic> fromProblems(URI uri, XmlDoc doc, List<Problem> problems, Path checkWork) {
        Path self = path(uri);
        Set<String> seen = new LinkedHashSet<>();
        List<Diagnostic> out = new ArrayList<>();
        for (Problem p : problems) {
            boolean inSelf = p.file() != null && p.file().equals(self);
            if (p.kind() == Problem.Kind.WARNING && !inSelf) {
                continue;
            }
            DiagnosticSeverity severity = p.kind() == Problem.Kind.WARNING ? DiagnosticSeverity.Warning
                    : DiagnosticSeverity.Error;
            String message = p.message().strip();
            Diagnostic d;
            if (inSelf && p.line() > 0) {
                d = new Diagnostic(rangeAt(doc, p.line(), p.column()), message, severity, "xspec");
            } else if (p.file() != null && p.line() > 0 && (checkWork == null || !p.file().startsWith(checkWork))) {
                XmlDoc.Attr naming = attributeNaming(uri, doc, p.file());
                Range range = naming != null ? range(doc, naming.valueStart, naming.valueEnd) : rootRange(doc);
                String place = p.file().getFileName() + ":" + p.line() + (p.column() > 0 ? ":" + p.column() : "");
                d = new Diagnostic(range, place + ": " + message, severity, "xspec");
                Position at = new Position(p.line() - 1, Math.max(0, p.column() - 1));
                d.setRelatedInformation(List.of(new DiagnosticRelatedInformation(
                        new Location(p.file().toUri().toString(), new Range(at, at)), message)));
            } else {
                d = new Diagnostic(rootRange(doc), message, severity, "xspec");
            }
            if (seen.add(d.getRange() + message)) {
                out.add(d);
            }
        }
        return out;
    }

    /** The attribute (stylesheet, schematron, query-at, href) whose value names {@code file}, or null. */
    static XmlDoc.Attr attributeNaming(URI uri, XmlDoc doc, Path file) {
        for (XmlDoc.Element e : doc.all) {
            for (XmlDoc.Attr a : e.attrs) {
                if (!FILE_ATTRIBUTES.contains(a.name) || a.valueStart < 0 || a.value.isBlank()) {
                    continue;
                }
                try {
                    Path target = Path.of(uri.resolve(new URI(null, null, a.value.trim(), null)))
                            .toAbsolutePath().normalize();
                    if (target.equals(file)) {
                        return a;
                    }
                } catch (Exception ignored) {
                    // not a file reference
                }
            }
        }
        return null;
    }

    /** Failed and erroring test cases of the last run, on their x:expect (or the root when not placed). */
    static List<Diagnostic> fromResults(XmlDoc doc, List<Reports.Result> results) {
        List<Diagnostic> out = new ArrayList<>();
        for (Reports.Result r : results) {
            Range range = rootRange(doc);
            if (r.line() > 0) {
                XmlDoc.Element at = elementStartingOn(doc, r.line() - 1);
                range = at != null ? range(doc, at.start, at.startTagEnd > 0 ? at.startTagEnd : at.nameEnd)
                        : lineRange(doc, r.line() - 1);
            }
            String message = (r.error() ? "Error: " : "Failed: ") + r.name();
            if (!r.message().isBlank() && !r.message().equals(r.name())) {
                message += "\n" + r.message();
            }
            out.add(new Diagnostic(range, message, DiagnosticSeverity.Error, "xspec run"));
        }
        return out;
    }

    private static XmlDoc.Element elementStartingOn(XmlDoc doc, int line) {
        for (XmlDoc.Element e : doc.all) {
            if (doc.line(e.start) == line) {
                return e;
            }
        }
        return null;
    }

    private static Path path(URI uri) {
        try {
            return Path.of(uri).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
