package io.github.hutchkintoot.xspec.lsp;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionItemKind;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.InsertTextFormat;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;

import io.github.hutchkintoot.xslt.core.Symbols;
import io.github.hutchkintoot.xslt.core.Workspace;
import io.github.hutchkintoot.xslt.core.XmlDoc;

/**
 * Completion, hover, go to definition and the outline for XSpec documents. Names of functions, templates and
 * modes come from the stylesheet under test ({@code x:description/@stylesheet}) and the helper stylesheets,
 * with everything they include and import, read by xslt-tools.
 */
final class Features {

    private static final String NS = Vocabulary.NS;

    private final Workspace ws;
    volatile boolean snippets;

    Features(Workspace ws) {
        this.ws = ws;
    }

    // ------------------------------------------------------------------ helpers

    static boolean isX(XmlDoc.Element e) {
        return e != null && NS.equals(e.namespaceUri());
    }

    static boolean isX(XmlDoc.Element e, String local) {
        return isX(e) && e.localName().equals(local);
    }

    private static int offset(XmlDoc doc, Position p) {
        return doc.offset(p.getLine(), p.getCharacter());
    }

    /** The label of a scenario or expectation: its label attribute, or its x:label child. */
    static String label(XmlDoc doc, XmlDoc.Element e) {
        String attr = e.attrValue("label");
        if (attr != null) {
            return attr.strip();
        }
        for (XmlDoc.Element c : e.children) {
            if (isX(c, "label") && c.startTagEnd > 0 && c.end > c.startTagEnd) {
                String inner = doc.text.substring(c.startTagEnd, c.end);
                int close = inner.lastIndexOf("</");
                return XmlDoc.unescape(close >= 0 ? inner.substring(0, close) : inner).replaceAll("\\s+", " ")
                        .strip();
            }
        }
        return "";
    }

    /** The file an attribute value names, through the project's catalogs. */
    URI target(URI base, String href) {
        try {
            URI mapped = ws.catalogsFor(base).map(href.trim(), base);
            return Workspace.norm(mapped != null ? mapped : base.resolve(new URI(null, null, href.trim(), null)));
        } catch (Exception e) {
            return null;
        }
    }

    /** The stylesheets under test and the helper stylesheets, with all they include and import. */
    List<Workspace.Module> stylesheets(URI uri, XmlDoc doc) {
        List<Workspace.Module> out = new ArrayList<>();
        Set<URI> seen = new LinkedHashSet<>();
        if (doc.root == null) {
            return out;
        }
        List<String> hrefs = new ArrayList<>();
        if (doc.root.attrValue("stylesheet") != null) {
            hrefs.add(doc.root.attrValue("stylesheet"));
        }
        for (XmlDoc.Element e : doc.root.children) {
            if (isX(e, "helper") && e.attrValue("stylesheet") != null) {
                hrefs.add(e.attrValue("stylesheet"));
            }
        }
        for (String href : hrefs) {
            URI target = target(uri, href);
            if (target == null) {
                continue;
            }
            for (Workspace.Module m : ws.closure(target)) {
                if (seen.add(m.uri)) {
                    out.add(m);
                }
            }
        }
        return out;
    }

    /** What kind of names an attribute value holds, or null. */
    private static Symbols.SymKind nameKind(XmlDoc.Attr a) {
        XmlDoc.Element e = a.owner;
        if (isX(e, "call") && a.name.equals("function")) {
            return Symbols.SymKind.FUNCTION;
        }
        if (isX(e, "call") && a.name.equals("template")) {
            return Symbols.SymKind.TEMPLATE;
        }
        if (isX(e, "context") && a.name.equals("mode")) {
            return Symbols.SymKind.MODE;
        }
        return null;
    }

    /** How a name is written in the XSpec file at {@code e}: with a prefix bound there, else as Q{uri}local. */
    static String display(XmlDoc.Element e, String expanded) {
        String uri = Symbols.namespaceOf(expanded);
        String local = Symbols.localOf(expanded);
        if (uri.isEmpty()) {
            return local;
        }
        String prefix = e.prefixFor(uri);
        return prefix != null && !prefix.isEmpty() ? prefix + ":" + local : "Q{" + uri + "}" + local;
    }

    /** The declarations a name written in an attribute refers to. */
    private List<Symbols.Decl> declarations(URI uri, XmlDoc doc, XmlDoc.Attr a, Symbols.SymKind kind) {
        String expanded = Symbols.expand(a.owner, a.value, false);
        List<Symbols.Decl> all = Symbols.globals(stylesheets(uri, doc), kind).stream()
                .filter(d -> d.expanded().equals(expanded)).toList();
        if (kind == Symbols.SymKind.FUNCTION) {
            long arity = a.owner.children.stream().filter(c -> isX(c, "param")).count();
            List<Symbols.Decl> exact = all.stream().filter(d -> d.arity() == arity).toList();
            return exact.isEmpty() ? all : exact;
        }
        return all;
    }

    private static Location location(Symbols.Decl d) {
        XmlDoc doc = d.module().doc;
        return new Location(d.module().uri.toString(), Diagnostics.range(doc, d.nameStart(), d.nameEnd()));
    }

    private static String declDoc(Symbols.Decl d, String displayName) {
        StringBuilder sb = new StringBuilder("```xquery\n");
        if (d.kind() == Symbols.SymKind.FUNCTION || d.kind() == Symbols.SymKind.TEMPLATE) {
            sb.append(d.kind() == Symbols.SymKind.TEMPLATE ? "template " : "")
                    .append(Symbols.signature(d, displayName));
        } else {
            sb.append("mode ").append(displayName);
        }
        sb.append("\n```");
        String doc = Symbols.docOf(d);
        if (doc != null) {
            sb.append("\n\n").append(doc);
        }
        String file = d.module().path() == null ? d.module().uri.toString()
                : d.module().path().getFileName().toString();
        sb.append("\n\n").append(file).append(':').append(d.module().doc.line(d.nameStart()) + 1);
        return sb.toString();
    }

    // ------------------------------------------------------------------ completion

    List<CompletionItem> complete(URI uri, String text, Position position) {
        XmlDoc doc = XmlDoc.parse(text);
        int offset = offset(doc, position);
        XmlDoc.Attr attr = doc.attrAt(offset);
        if (attr != null && attr.valueContains(offset)) {
            return completeValue(uri, doc, attr);
        }
        int nameStart = offset;
        while (nameStart > 0 && (XmlDoc.isNameChar(text.charAt(nameStart - 1)))) {
            nameStart--;
        }
        if (nameStart > 0 && text.charAt(nameStart - 1) == '<') {
            return completeElement(doc, nameStart - 1, nameStart, offset);
        }
        XmlDoc.Element tag = doc.startTagAt(offset);
        if (tag != null && offset > tag.nameEnd && isX(tag)) {
            return completeAttribute(doc, tag, nameStart, offset);
        }
        return List.of();
    }

    private List<CompletionItem> completeValue(URI uri, XmlDoc doc, XmlDoc.Attr attr) {
        List<CompletionItem> items = new ArrayList<>();
        Range replace = Diagnostics.range(doc, attr.valueStart, attr.valueEnd);
        Symbols.SymKind kind = nameKind(attr);
        if (kind != null) {
            Map<String, Symbols.Decl> byName = new LinkedHashMap<>();
            for (Symbols.Decl d : Symbols.globals(stylesheets(uri, doc), kind)) {
                if (kind == Symbols.SymKind.MODE && d.name().startsWith("#")) {
                    continue;
                }
                byName.putIfAbsent(display(attr.owner, d.expanded()) + "#" + d.arity(), d);
            }
            for (Map.Entry<String, Symbols.Decl> e : byName.entrySet()) {
                Symbols.Decl d = e.getValue();
                String name = display(attr.owner, d.expanded());
                CompletionItem ci = new CompletionItem(name);
                ci.setKind(kind == Symbols.SymKind.FUNCTION ? CompletionItemKind.Function
                        : kind == Symbols.SymKind.TEMPLATE ? CompletionItemKind.Method : CompletionItemKind.Enum);
                if (kind == Symbols.SymKind.FUNCTION) {
                    ci.setDetail(Symbols.signature(d, name));
                }
                ci.setDocumentation(new MarkupContent(MarkupKind.MARKDOWN, declDoc(d, name)));
                ci.setTextEdit(Either.forLeft(new TextEdit(replace, name)));
                ci.setFilterText(name);
                items.add(ci);
            }
            return items;
        }
        if (isX(attr.owner, "like") && attr.name.equals("label")) {
            for (XmlDoc.Element e : doc.all) {
                if (isX(e, "scenario") && "yes".equals(e.attrValue("shared"))) {
                    String label = label(doc, e);
                    CompletionItem ci = new CompletionItem(label);
                    ci.setKind(CompletionItemKind.Reference);
                    ci.setTextEdit(Either.forLeft(new TextEdit(replace, label)));
                    items.add(ci);
                }
            }
            return items;
        }
        Vocabulary.Attr def = isX(attr.owner) ? Vocabulary.attr(attr.owner.localName(), attr.name) : null;
        if (def != null) {
            for (String v : def.values()) {
                CompletionItem ci = new CompletionItem(v);
                ci.setKind(CompletionItemKind.Value);
                ci.setTextEdit(Either.forLeft(new TextEdit(replace, v)));
                items.add(ci);
            }
        }
        return items;
    }

    private List<CompletionItem> completeElement(XmlDoc doc, int lt, int nameStart, int offset) {
        XmlDoc.Element parent = lt > 0 ? doc.elementAt(lt - 1) : null;
        while (parent != null && parent.start >= lt) {
            parent = parent.parent;
        }
        List<String> names;
        if (parent == null) {
            names = List.of("description");
        } else if (isX(parent)) {
            Vocabulary.Element def = Vocabulary.element(parent.localName());
            names = def == null ? List.of() : def.children();
        } else {
            names = List.of("text"); // user content
        }
        String prefix = doc.root != null && doc.root.prefixFor(NS) != null ? doc.root.prefixFor(NS) : "x";
        String p = prefix.isEmpty() ? "" : prefix + ":";
        Range replace = Diagnostics.range(doc, nameStart, offset);
        List<CompletionItem> items = new ArrayList<>();
        for (String name : names) {
            Vocabulary.Element def = Vocabulary.element(name);
            CompletionItem ci = new CompletionItem(p + name);
            ci.setKind(CompletionItemKind.Class);
            ci.setDocumentation(new MarkupContent(MarkupKind.MARKDOWN, Vocabulary.doc(def)));
            boolean labelled = def.attrs().stream().anyMatch(a -> a.name().equals("label"))
                    && !name.equals("like") && !name.startsWith("expect-") && !name.equals("pending");
            if (snippets && labelled) {
                ci.setTextEdit(Either.forLeft(new TextEdit(replace, p + name + " label=\"$1\"$0")));
                ci.setInsertTextFormat(InsertTextFormat.Snippet);
            } else {
                ci.setTextEdit(Either.forLeft(new TextEdit(replace, p + name)));
            }
            ci.setFilterText(p + name);
            items.add(ci);
        }
        return items;
    }

    private List<CompletionItem> completeAttribute(XmlDoc doc, XmlDoc.Element tag, int nameStart, int offset) {
        Vocabulary.Element def = Vocabulary.element(tag.localName());
        if (def == null) {
            return List.of();
        }
        Set<String> present = new LinkedHashSet<>();
        for (XmlDoc.Attr a : tag.attrs) {
            if (a.nameEnd < nameStart || a.nameStart > offset) {
                present.add(a.name);
            }
        }
        Range replace = Diagnostics.range(doc, nameStart, offset);
        List<CompletionItem> items = new ArrayList<>();
        for (Vocabulary.Attr a : def.attrs()) {
            if (present.contains(a.name())) {
                continue;
            }
            CompletionItem ci = new CompletionItem(a.name());
            ci.setKind(CompletionItemKind.Property);
            ci.setDocumentation(new MarkupContent(MarkupKind.MARKDOWN, a.doc()));
            if (snippets) {
                ci.setTextEdit(Either.forLeft(new TextEdit(replace, a.name() + "=\"$1\"$0")));
                ci.setInsertTextFormat(InsertTextFormat.Snippet);
            } else {
                ci.setTextEdit(Either.forLeft(new TextEdit(replace, a.name() + "=\"\"")));
            }
            items.add(ci);
        }
        return items;
    }

    // ------------------------------------------------------------------ hover

    String hover(URI uri, String text, Position position) {
        XmlDoc doc = XmlDoc.parse(text);
        int offset = offset(doc, position);
        XmlDoc.Attr attr = doc.attrAt(offset);
        if (attr != null && isX(attr.owner)) {
            if (attr.valueContains(offset)) {
                Symbols.SymKind kind = nameKind(attr);
                if (kind != null) {
                    List<Symbols.Decl> decls = declarations(uri, doc, attr, kind);
                    if (!decls.isEmpty()) {
                        return declDoc(decls.get(0), attr.value.trim());
                    }
                }
                return null;
            }
            Vocabulary.Attr def = Vocabulary.attr(attr.owner.localName(), attr.name);
            return def == null ? null : "`" + def.name() + "`: " + def.doc();
        }
        XmlDoc.Element tag = doc.startTagAt(offset);
        if (tag == null) {
            for (XmlDoc.Element e : doc.all) {
                if (offset >= e.nameStart && offset <= e.nameEnd) {
                    tag = e;
                    break;
                }
            }
        }
        if (tag != null && isX(tag) && offset >= tag.nameStart && offset <= tag.nameEnd) {
            Vocabulary.Element def = Vocabulary.element(tag.localName());
            return def == null ? null : Vocabulary.doc(def);
        }
        return null;
    }

    // ------------------------------------------------------------------ definition

    List<Location> definition(URI uri, String text, Position position) {
        XmlDoc doc = XmlDoc.parse(text);
        int offset = offset(doc, position);
        XmlDoc.Attr attr = doc.attrAt(offset);
        if (attr == null || !attr.valueContains(offset) || !isX(attr.owner) || attr.value.isBlank()) {
            return List.of();
        }
        if (Diagnostics.FILE_ATTRIBUTES.contains(attr.name)) {
            URI target = target(uri, attr.value);
            if (target == null) {
                return List.of();
            }
            return List.of(new Location(target.toString(), new Range(new Position(0, 0), new Position(0, 0))));
        }
        Symbols.SymKind kind = nameKind(attr);
        if (kind != null) {
            return declarations(uri, doc, attr, kind).stream().map(Features::location).toList();
        }
        if (isX(attr.owner, "like") && attr.name.equals("label")) {
            List<Location> out = new ArrayList<>();
            for (XmlDoc.Element e : doc.all) {
                if (isX(e, "scenario") && "yes".equals(e.attrValue("shared"))
                        && label(doc, e).equals(attr.value.strip())) {
                    out.add(new Location(uri.toString(), Diagnostics.nameRange(doc, e)));
                }
            }
            return out;
        }
        return List.of();
    }

    // ------------------------------------------------------------------ outline

    List<DocumentSymbol> outline(String text) {
        XmlDoc doc = XmlDoc.parse(text);
        return doc.root == null ? List.of() : symbols(doc, doc.root);
    }

    private List<DocumentSymbol> symbols(XmlDoc doc, XmlDoc.Element parent) {
        List<DocumentSymbol> out = new ArrayList<>();
        for (XmlDoc.Element e : parent.children) {
            if (!isX(e)) {
                continue;
            }
            String local = e.localName();
            SymbolKind kind;
            if (local.equals("scenario")) {
                kind = SymbolKind.Class;
            } else if (local.equals("expect") || local.startsWith("expect-")) {
                kind = SymbolKind.Method;
            } else if (local.equals("like") || local.equals("import")) {
                kind = SymbolKind.Interface;
            } else if (local.equals("pending")) {
                kind = SymbolKind.Namespace;
            } else {
                continue;
            }
            String name = local.equals("import") ? "import " + String.valueOf(e.attrValue("href")).strip()
                    : label(doc, e);
            if (name.isEmpty()) {
                name = e.name;
            }
            Range full = Diagnostics.range(doc, e.start, e.effectiveEnd(doc.text.length()));
            Range selection = Diagnostics.nameRange(doc, e);
            DocumentSymbol s = new DocumentSymbol(name, kind, full, selection);
            if (local.equals("like")) {
                s.setDetail("like");
            } else if (local.equals("pending")) {
                s.setDetail("pending");
            } else if (e.attrValue("pending") != null) {
                s.setDetail("pending");
            } else if (e.attrValue("focus") != null) {
                s.setDetail("focus");
            }
            List<DocumentSymbol> children = symbols(doc, e);
            if (!children.isEmpty()) {
                s.setChildren(children);
            }
            out.add(s);
        }
        return out;
    }
}
