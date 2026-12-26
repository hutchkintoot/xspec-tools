package io.github.hutchkintoot.xspec.lsp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.eclipse.lsp4j.ClientCapabilities;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.CompletionOptions;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.DefinitionParams;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DiagnosticSeverity;
import org.eclipse.lsp4j.DidChangeConfigurationParams;
import org.eclipse.lsp4j.DidChangeTextDocumentParams;
import org.eclipse.lsp4j.DidChangeWatchedFilesParams;
import org.eclipse.lsp4j.DidCloseTextDocumentParams;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.DidSaveTextDocumentParams;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.DocumentSymbolParams;
import org.eclipse.lsp4j.FileChangeType;
import org.eclipse.lsp4j.FileEvent;
import org.eclipse.lsp4j.Hover;
import org.eclipse.lsp4j.HoverParams;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.InitializedParams;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.LocationLink;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.MessageType;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.ServerInfo;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.TextDocumentContentChangeEvent;
import org.eclipse.lsp4j.TextDocumentSyncKind;
import org.eclipse.lsp4j.TextDocumentSyncOptions;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.launch.LSPLauncher;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.lsp4j.services.LanguageClientAware;
import org.eclipse.lsp4j.services.LanguageServer;
import org.eclipse.lsp4j.services.TextDocumentService;
import org.eclipse.lsp4j.services.WorkspaceService;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import io.github.hutchkintoot.xslt.core.Workspace;
import io.github.hutchkintoot.xslt.core.XmlDoc;
import io.github.hutchkintoot.xspec.runner.Problem;

/**
 * xspec-ls: for XSpec files, diagnostics (XSpec's schema while typing; XSpec's and Saxon's compilers on open and
 * save; failed tests of the last run, from its JUnit reports), completion, hover, go to definition into the
 * stylesheet under test, and an outline of the scenarios.
 */
public final class XSpecLanguageServer
        implements LanguageServer, LanguageClientAware, TextDocumentService, WorkspaceService {

    public static void launch(InputStream in, OutputStream out) throws Exception {
        XSpecLanguageServer server = new XSpecLanguageServer(cacheDir());
        Launcher<LanguageClient> launcher = LSPLauncher.createServerLauncher(server, in, out);
        server.connect(launcher.getRemoteProxy());
        launcher.startListening().get();
    }

    /** {@code $XDG_CACHE_HOME/xspec-tools}, else {@code ~/.cache/xspec-tools}. */
    static Path cacheDir() {
        String xdg = System.getenv("XDG_CACHE_HOME");
        Path base = xdg != null && !xdg.isBlank() ? Path.of(xdg) : Path.of(System.getProperty("user.home"), ".cache");
        return base.resolve("xspec-tools");
    }

    final Workspace ws = new Workspace();
    final Reports reports = new Reports();
    final Features features = new Features(ws);
    private final Path cache;
    private volatile Checker checker;
    private volatile SchemaCheck schema;
    private volatile String setupError;
    private LanguageClient client;

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "xspec-ls");
        t.setDaemon(true);
        return t;
    });
    private final Map<URI, ScheduledFuture<?>> pending = new ConcurrentHashMap<>();
    /** Schema problems of open documents, as of their last text. */
    private final Map<URI, List<Diagnostic>> schemaDiagnostics = new ConcurrentHashMap<>();
    /** Compiler problems, as of the last open or save. */
    private final Map<URI, List<Problem>> compileProblems = new ConcurrentHashMap<>();
    /** Files diagnostics were published for, so that they can be cleared. */
    private final Set<URI> published = ConcurrentHashMap.newKeySet();
    private volatile int validateDelayMs = 300;
    private volatile boolean loadExtensions;
    /** The editor extension's warnings about the options, and the ones already shown. */
    private List<String> warnings = List.of();
    private List<String> shownWarnings = List.of();

    XSpecLanguageServer(Path cache) {
        this.cache = cache;
    }

    @Override
    public void connect(LanguageClient client) {
        this.client = client;
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public CompletableFuture<InitializeResult> initialize(InitializeParams params) {
        if (params.getWorkspaceFolders() != null) {
            for (WorkspaceFolder f : params.getWorkspaceFolders()) {
                addRoot(f.getUri());
            }
        } else if (params.getRootUri() != null) {
            addRoot(params.getRootUri());
        }
        features.snippets = snippetSupport(params.getCapabilities());
        applyOptions(params.getInitializationOptions());
        warnings = warnings(params.getInitializationOptions());

        ServerCapabilities caps = new ServerCapabilities();
        TextDocumentSyncOptions sync = new TextDocumentSyncOptions();
        sync.setOpenClose(true);
        sync.setChange(TextDocumentSyncKind.Full);
        sync.setSave(true);
        caps.setTextDocumentSync(sync);
        caps.setCompletionProvider(new CompletionOptions(false, List.of("<", " ", ":", "\"", "'")));
        caps.setHoverProvider(true);
        caps.setDefinitionProvider(true);
        caps.setDocumentSymbolProvider(true);
        return CompletableFuture.completedFuture(
                new InitializeResult(caps, new ServerInfo("xspec-ls", Main.version())));
    }

    @Override
    public void initialized(InitializedParams params) {
        showWarnings();
        scheduler.execute(this::setUp);
        scheduler.scheduleWithFixedDelay(this::refreshReports, 1, 2, TimeUnit.SECONDS);
    }

    /** Unpacks the bundled XSpec and reads its schema; the features that need them wait until then. */
    private void setUp() {
        try {
            Checker c = new Checker(Checker.bundledXSpec(cache), cache.resolve("check"));
            schema = new SchemaCheck(c.xspec().resolve("src/schemas/xspec.rnc"));
            checker = c;
        } catch (IOException | RuntimeException e) {
            setupError = "XSpec could not be set up in " + cache + ": " + e.getMessage();
            if (client != null) {
                client.showMessage(new MessageParams(MessageType.Error, "xspec-ls: " + setupError));
            }
        }
        for (URI uri : ws.openUris()) {
            validate(uri);
            check(uri);
        }
    }

    private void applyOptions(Object options) {
        if (!(options instanceof JsonObject o)) {
            return;
        }
        if (o.has("xspec") && o.get("xspec").isJsonObject()) {
            applyOptions(o.get("xspec"));
        }
        if (o.has("validateDelayMs") && o.get("validateDelayMs").isJsonPrimitive()) {
            validateDelayMs = o.get("validateDelayMs").getAsInt();
        }
        Boolean load = bool(o.get("loadExtensions"));
        if (load != null) {
            loadExtensions = load;
        }
        if (o.has("reportsDirectories") && o.get("reportsDirectories").isJsonArray()) {
            List<Path> dirs = new ArrayList<>();
            for (JsonElement e : o.getAsJsonArray("reportsDirectories")) {
                try {
                    dirs.add(Path.of(e.getAsString()).toAbsolutePath().normalize());
                } catch (RuntimeException ignored) {
                    // not a path
                }
            }
            reports.setReportsDirectories(dirs);
        }
    }

    private static List<String> warnings(Object options) {
        List<String> out = new ArrayList<>();
        if (options instanceof JsonObject o && o.get("warnings") instanceof JsonArray list) {
            for (JsonElement e : list) {
                if (e.isJsonPrimitive()) {
                    out.add(e.getAsString());
                }
            }
        }
        return out;
    }

    /** Shows the warnings once: editors send the same options again after the start and on any change. */
    private void showWarnings() {
        if (client != null && !warnings.isEmpty() && !warnings.equals(shownWarnings)) {
            client.showMessage(new MessageParams(MessageType.Warning, String.join("\n", warnings)));
        }
        shownWarnings = warnings;
    }

    private static Boolean bool(JsonElement e) {
        if (e == null || !e.isJsonPrimitive()) {
            return null;
        }
        return e.getAsJsonPrimitive().isBoolean() ? e.getAsBoolean() : Boolean.parseBoolean(e.getAsString());
    }

    private static boolean snippetSupport(ClientCapabilities caps) {
        try {
            Boolean b = caps.getTextDocument().getCompletion().getCompletionItem().getSnippetSupport();
            return b != null && b;
        } catch (NullPointerException e) {
            return false;
        }
    }

    private void addRoot(String uri) {
        try {
            Path root = Path.of(URI.create(uri));
            ws.addRoot(root);
            reports.addRoot(root);
        } catch (RuntimeException ignored) {
            // not a file URI
        }
    }

    @Override
    public CompletableFuture<Object> shutdown() {
        scheduler.shutdownNow();
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public void exit() {
        System.exit(0);
    }

    @Override
    public TextDocumentService getTextDocumentService() {
        return this;
    }

    @Override
    public WorkspaceService getWorkspaceService() {
        return this;
    }

    // ------------------------------------------------------------------ documents

    @Override
    public void didOpen(DidOpenTextDocumentParams p) {
        URI uri = uri(p.getTextDocument().getUri());
        ws.setOpen(uri, p.getTextDocument().getText());
        schedule(uri, 0);
        scheduler.execute(() -> check(uri));
    }

    @Override
    public void didChange(DidChangeTextDocumentParams p) {
        URI uri = uri(p.getTextDocument().getUri());
        List<TextDocumentContentChangeEvent> changes = p.getContentChanges();
        if (changes.isEmpty()) {
            return;
        }
        ws.setOpen(uri, changes.get(changes.size() - 1).getText());
        schedule(uri, validateDelayMs);
    }

    @Override
    public void didClose(DidCloseTextDocumentParams p) {
        URI uri = uri(p.getTextDocument().getUri());
        ws.close(uri);
        schemaDiagnostics.remove(uri);
    }

    @Override
    public void didSave(DidSaveTextDocumentParams p) {
        URI uri = uri(p.getTextDocument().getUri());
        ws.invalidate(uri, false);
        scheduler.execute(() -> check(uri));
    }

    @Override
    public void didChangeConfiguration(DidChangeConfigurationParams params) {
        boolean before = loadExtensions;
        applyOptions(params.getSettings());
        warnings = warnings(params.getSettings());
        showWarnings();
        if (before != loadExtensions) {
            for (URI u : ws.openUris()) {
                scheduler.execute(() -> check(u));
            }
        }
    }

    @Override
    public void didChangeWatchedFiles(DidChangeWatchedFilesParams params) {
        for (FileEvent e : params.getChanges()) {
            ws.invalidate(uri(e.getUri()), e.getType() != FileChangeType.Changed);
        }
    }

    static URI uri(String s) {
        return Workspace.norm(URI.create(s));
    }

    // ------------------------------------------------------------------ diagnostics

    private void schedule(URI uri, int delayMs) {
        ScheduledFuture<?> old = pending.put(uri, scheduler.schedule(() -> validate(uri), delayMs,
                TimeUnit.MILLISECONDS));
        if (old != null) {
            old.cancel(false);
        }
    }

    /** XSpec's schema on the open text. */
    private void validate(URI uri) {
        String text = ws.openText(uri);
        SchemaCheck s = schema;
        if (text == null || s == null) {
            return;
        }
        XmlDoc doc = XmlDoc.parse(text);
        List<Diagnostic> diags = new ArrayList<>();
        for (SchemaCheck.Issue issue : s.check(text, uri.toString())) {
            Diagnostic d = new Diagnostic(Diagnostics.rangeAt(doc, issue.line(), issue.column()), issue.message(),
                    issue.warning() ? DiagnosticSeverity.Warning : DiagnosticSeverity.Error, "xspec");
            diags.add(d);
        }
        schemaDiagnostics.put(uri, diags);
        publish(uri);
    }

    /** XSpec's and Saxon's compilers on the saved file. */
    private void check(URI uri) {
        Checker c = checker;
        if (c == null || !"file".equals(uri.getScheme())) {
            return;
        }
        Path file = Path.of(uri);
        if (!Files.isRegularFile(file)) {
            return;
        }
        List<Problem> problems;
        try {
            problems = c.check(file, ws.catalogsFor(uri), loadExtensions ? ws.extensionsFor(uri) : null);
        } catch (Exception | LinkageError e) {
            problems = List.of(new Problem(Problem.Kind.ERROR, "", file, 1, 1, String.valueOf(e.getMessage())));
        }
        compileProblems.put(uri, problems);
        publish(uri);
    }

    /** Reads the run reports again, and updates the files whose results changed. */
    private void refreshReports() {
        try {
            for (Path file : reports.refresh()) {
                publish(Workspace.norm(file.toUri()));
            }
        } catch (RuntimeException e) {
            // try again next time
        }
    }

    /** Publishes everything known about one file. */
    private synchronized void publish(URI uri) {
        if (client == null) {
            return;
        }
        String text = text(uri);
        List<Diagnostic> diags = new ArrayList<>(schemaDiagnostics.getOrDefault(uri, List.of()));
        if (text != null) {
            XmlDoc doc = XmlDoc.parse(text);
            Path checkWork = checker == null ? null : checker.work();
            diags.addAll(Diagnostics.fromProblems(uri, doc, compileProblems.getOrDefault(uri, List.of()), checkWork));
            if ("file".equals(uri.getScheme())) {
                diags.addAll(Diagnostics.fromResults(doc, reports.resultsFor(Path.of(uri))));
            }
        }
        if (diags.isEmpty() && !published.contains(uri)) {
            return;
        }
        if (diags.isEmpty()) {
            published.remove(uri);
        } else {
            published.add(uri);
        }
        client.publishDiagnostics(new PublishDiagnosticsParams(uri.toString(), diags));
    }

    /** The open text of a document, or the file's text. */
    String text(URI uri) {
        String open = ws.openText(uri);
        if (open != null) {
            return open;
        }
        try {
            return "file".equals(uri.getScheme()) ? Files.readString(Path.of(uri)) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ features

    private <T> CompletableFuture<T> async(Supplier<T> s) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return s.get();
            } catch (RuntimeException e) {
                return null;
            }
        });
    }

    @Override
    public CompletableFuture<Either<List<CompletionItem>, CompletionList>> completion(CompletionParams p) {
        return async(() -> {
            URI uri = uri(p.getTextDocument().getUri());
            String text = ws.openText(uri);
            if (text == null) {
                return Either.forLeft(List.of());
            }
            return Either.forRight(new CompletionList(false, features.complete(uri, text, p.getPosition())));
        });
    }

    @Override
    public CompletableFuture<Hover> hover(HoverParams p) {
        return async(() -> {
            URI uri = uri(p.getTextDocument().getUri());
            String text = ws.openText(uri);
            String md = text == null ? null : features.hover(uri, text, p.getPosition());
            return md == null ? null : new Hover(new MarkupContent(MarkupKind.MARKDOWN, md));
        });
    }

    @Override
    public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> definition(
            DefinitionParams p) {
        return async(() -> {
            URI uri = uri(p.getTextDocument().getUri());
            String text = ws.openText(uri);
            return Either.forLeft(text == null ? List.of() : features.definition(uri, text, p.getPosition()));
        });
    }

    @Override
    public CompletableFuture<List<Either<SymbolInformation, DocumentSymbol>>> documentSymbol(DocumentSymbolParams p) {
        return async(() -> {
            URI uri = uri(p.getTextDocument().getUri());
            String text = ws.openText(uri);
            List<Either<SymbolInformation, DocumentSymbol>> out = new ArrayList<>();
            if (text != null) {
                for (DocumentSymbol s : features.outline(text)) {
                    out.add(Either.forRight(s));
                }
            }
            return out;
        });
    }

    /** For tests: the files diagnostics were last published for. */
    Set<URI> published() {
        return new LinkedHashSet<>(published);
    }

    /** For tests: runs the work queued so far. */
    void drain() throws Exception {
        scheduler.submit(() -> { }).get();
        Set<ScheduledFuture<?>> waiting = new HashSet<>(pending.values());
        for (ScheduledFuture<?> f : waiting) {
            try {
                f.get();
            } catch (java.util.concurrent.CancellationException ignored) {
                // superseded
            }
        }
        scheduler.submit(() -> { }).get();
    }

    /** For tests: reads the reports now. */
    void refreshReportsNow() throws Exception {
        scheduler.submit(this::refreshReports).get();
    }

    String setupError() {
        return setupError;
    }
}
