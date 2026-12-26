package io.github.hutchkintoot.xspec.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.DefinitionParams;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DidChangeConfigurationParams;
import org.eclipse.lsp4j.DidChangeTextDocumentParams;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.DocumentSymbolParams;
import org.eclipse.lsp4j.HoverParams;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializedParams;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.MessageActionItem;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.ShowMessageRequestParams;
import org.eclipse.lsp4j.TextDocumentContentChangeEvent;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentItem;
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.lsp4j.services.LanguageClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import io.github.hutchkintoot.xspec.runner.RunRequest;
import io.github.hutchkintoot.xspec.runner.RunLog;
import io.github.hutchkintoot.xspec.runner.XSpecSession;
import io.github.hutchkintoot.xspec.runner.XSpecSource;

class XSpecLanguageServerTest {

    static final String STYLESHEET = """
            <xsl:stylesheet version="3.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                            xmlns:f="urn:f" xmlns:xs="http://www.w3.org/2001/XMLSchema">
              <!-- Adds two numbers. -->
              <xsl:function name="f:add" as="xs:integer">
                <xsl:param name="a" as="xs:integer"/>
                <xsl:param name="b" as="xs:integer"/>
                <xsl:sequence select="$a + $b"/>
              </xsl:function>
              <xsl:template name="greet">hello</xsl:template>
            </xsl:stylesheet>
            """;

    /** Line 7 holds the failing expectation. */
    static final String XSPEC = """
            <x:description xmlns:x="http://www.jenitennison.com/xslt/xspec" xmlns:f="urn:f"
                           stylesheet="../../main/xsl/add.xsl">
              <x:scenario label="add">
                <x:call function="f:add">
                  <x:param select="1"/><x:param select="2"/>
                </x:call>
                <x:expect label="is four" select="4"/>
              </x:scenario>
            </x:description>
            """;

    @TempDir
    Path tmp;

    Path project;
    Path xsl;
    Path xspec;
    String uri;
    XSpecLanguageServer server;
    final Map<String, List<Diagnostic>> diagnostics = new ConcurrentHashMap<>();
    final List<String> messages = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        project = tmp.resolve("project");
        xsl = project.resolve("src/main/xsl/add.xsl");
        xspec = project.resolve("src/test/xspec/add.xspec");
        Files.createDirectories(xsl.getParent());
        Files.createDirectories(xspec.getParent());
        Files.writeString(xsl, STYLESHEET);
        Files.writeString(xspec, XSPEC);
        uri = XSpecLanguageServer.uri(xspec.toUri().toString()).toString();

        server = new XSpecLanguageServer(tmp.resolve("cache"));
        server.connect(new Client());
        InitializeParams init = new InitializeParams();
        init.setWorkspaceFolders(List.of(new WorkspaceFolder(project.toUri().toString(), "project")));
        server.initialize(init).get();
        server.initialized(new InitializedParams());
        server.drain();
        assertNull(server.setupError());
    }

    @AfterEach
    void tearDown() {
        server.shutdown();
    }

    void open(String text) throws Exception {
        server.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "xspec", 1, text)));
        server.drain();
    }

    void change(String text) throws Exception {
        server.didChange(new DidChangeTextDocumentParams(new VersionedTextDocumentIdentifier(uri, 2),
                List.of(new TextDocumentContentChangeEvent(text))));
        server.drain();
    }

    static String message(Diagnostic d) {
        return d.getMessage().isLeft() ? d.getMessage().getLeft() : d.getMessage().getRight().getValue();
    }

    List<Diagnostic> diagnostics() {
        return diagnostics.getOrDefault(uri, List.of());
    }

    @Test
    void aValidFileHasNoDiagnostics() throws Exception {
        open(XSPEC);
        assertEquals(List.of(), diagnostics());
    }

    @Test
    void schemaErrorsWhileTyping() throws Exception {
        open(XSPEC);
        change(XSPEC.replace("<x:expect label=\"is four\" select=\"4\"/>", "<x:expectt label=\"is four\"/>"));
        Diagnostic d = diagnostics().stream().filter(x -> message(x).contains("expectt")).findFirst()
                .orElseThrow(() -> new AssertionError(diagnostics()));
        assertEquals(6, d.getRange().getStart().getLine());
        assertEquals("xspec", d.getSource());
    }

    @Test
    void compileErrorsInTheStylesheetUnderTest() throws Exception {
        Files.writeString(xsl, STYLESHEET.replace("$a + $b", "$a + $c"));
        open(XSPEC);
        Diagnostic d = diagnostics().stream().filter(x -> message(x).contains("$c")).findFirst()
                .orElseThrow(() -> new AssertionError(diagnostics()));
        assertTrue(message(d).startsWith("add.xsl:7"), message(d));
        // On the stylesheet attribute, which names the file
        assertEquals(1, d.getRange().getStart().getLine());
        assertEquals(xsl.toUri().toString(), d.getRelatedInformation().get(0).getLocation().getUri());
    }

    @Test
    void completesFunctionsOfTheStylesheetUnderTest() throws Exception {
        open(XSPEC.replace("function=\"f:add\"", "function=\"\""));
        List<CompletionItem> items = server.completion(new CompletionParams(new TextDocumentIdentifier(uri),
                new Position(3, 22))).get().getRight().getItems();
        assertEquals(List.of("f:add"), items.stream().map(CompletionItem::getLabel).toList());
        assertEquals("f:add($a as xs:integer, $b as xs:integer) as xs:integer", items.get(0).getDetail());
    }

    @Test
    void completesElementsAndAttributes() throws Exception {
        String text = XSPEC.replace("    <x:expect label=\"is four\" select=\"4\"/>\n", "    <x:\n");
        open(text);
        List<String> elements = server.completion(new CompletionParams(new TextDocumentIdentifier(uri),
                new Position(6, 7))).get().getRight().getItems().stream().map(CompletionItem::getLabel).toList();
        assertTrue(elements.containsAll(List.of("x:expect", "x:scenario", "x:like")), elements.toString());
        assertFalse(elements.contains("x:description"), elements.toString());

        change(XSPEC.replace("<x:expect label=\"is four\" select=\"4\"/>", "<x:expect label=\"is four\" />"));
        List<String> attrs = server.completion(new CompletionParams(new TextDocumentIdentifier(uri),
                new Position(6, 30))).get().getRight().getItems().stream().map(CompletionItem::getLabel).toList();
        assertTrue(attrs.containsAll(List.of("select", "test", "href")), attrs.toString());
        assertFalse(attrs.contains("label"), attrs.toString());
    }

    @Test
    void goesToTheFunctionAndTheStylesheet() throws Exception {
        open(XSPEC);
        List<? extends Location> function = server.definition(new DefinitionParams(new TextDocumentIdentifier(uri),
                new Position(3, 25))).get().getLeft();
        assertEquals(1, function.size());
        assertEquals(xsl.toUri().toString(), function.get(0).getUri());
        assertEquals(3, function.get(0).getRange().getStart().getLine());

        List<? extends Location> file = server.definition(new DefinitionParams(new TextDocumentIdentifier(uri),
                new Position(1, 30))).get().getLeft();
        assertEquals(xsl.toUri().toString(), file.get(0).getUri());
    }

    @Test
    void hoverShowsTheFunctionsSignatureAndDoc() throws Exception {
        open(XSPEC);
        String md = server.hover(new HoverParams(new TextDocumentIdentifier(uri), new Position(3, 25))).get()
                .getContents().getRight().getValue();
        assertTrue(md.contains("f:add($a as xs:integer, $b as xs:integer) as xs:integer"), md);
        assertTrue(md.contains("Adds two numbers."), md);

        String element = server.hover(new HoverParams(new TextDocumentIdentifier(uri), new Position(6, 8))).get()
                .getContents().getRight().getValue();
        assertTrue(element.startsWith("**x:expect**"), element);
    }

    @Test
    void outlineOfScenarios() throws Exception {
        open(XSPEC);
        List<DocumentSymbol> symbols = server.documentSymbol(new DocumentSymbolParams(new TextDocumentIdentifier(uri)))
                .get().stream().map(e -> e.getRight()).toList();
        assertEquals(1, symbols.size());
        assertEquals("add", symbols.get(0).getName());
        assertEquals("is four", symbols.get(0).getChildren().get(0).getName());
    }

    @Test
    void failuresOfTheLastRunAppearOnTheirExpectations() throws Exception {
        open(XSPEC);
        RunRequest request = RunRequest.builder(project, new XSpecSource.Home(tmp.resolve("cache")
                .resolve("xspec-" + Main.xspecVersion()))).htmlReports(false).threads("1").build();
        XSpecSession.run(request, new SilentLog());
        server.refreshReportsNow();
        Diagnostic d = diagnostics().stream().filter(x -> "xspec run".equals(x.getSource())).findFirst()
                .orElseThrow(() -> new AssertionError(diagnostics()));
        assertEquals(6, d.getRange().getStart().getLine());
        assertTrue(message(d).startsWith("Failed: add is four"), message(d));

        // A passing run clears it.
        Files.writeString(xspec, XSPEC.replace("select=\"4\"", "select=\"3\""));
        XSpecSession.run(request, new SilentLog());
        Files.setLastModifiedTime(project.resolve("target/xspec-reports/junit/TEST-add.xml"),
                java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        server.refreshReportsNow();
        assertTrue(diagnostics().stream().noneMatch(x -> "xspec run".equals(x.getSource())),
                diagnostics().toString());
    }

    @Test
    void warningsOfTheEditorExtensionAreShownOnce() {
        server.didChangeConfiguration(options("a", "b"));
        server.didChangeConfiguration(options("a", "b"));
        assertEquals(List.of("a\nb"), messages);

        // Corrected, then wrong again.
        server.didChangeConfiguration(options());
        server.didChangeConfiguration(options("a"));
        assertEquals(List.of("a\nb", "a"), messages);
    }

    private static DidChangeConfigurationParams options(String... warnings) {
        JsonArray list = new JsonArray();
        List.of(warnings).forEach(list::add);
        JsonObject options = new JsonObject();
        options.add("warnings", list);
        return new DidChangeConfigurationParams(options);
    }

    final class Client implements LanguageClient {
        @Override
        public void telemetryEvent(Object object) {
        }

        @Override
        public void publishDiagnostics(PublishDiagnosticsParams p) {
            diagnostics.put(p.getUri(), p.getDiagnostics());
        }

        @Override
        public void showMessage(MessageParams p) {
            messages.add(p.getMessage());
        }

        @Override
        public CompletableFuture<MessageActionItem> showMessageRequest(ShowMessageRequestParams p) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void logMessage(MessageParams p) {
        }
    }

    static final class SilentLog implements RunLog {
        @Override
        public void debug(String message) {
        }

        @Override
        public void debug(String message, Throwable cause) {
        }

        @Override
        public void info(String message) {
        }

        @Override
        public void warn(String message) {
        }

        @Override
        public void error(String message) {
        }

        @Override
        public boolean isDebugEnabled() {
            return false;
        }
    }
}
