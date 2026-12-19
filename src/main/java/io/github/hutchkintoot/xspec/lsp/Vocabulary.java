package io.github.hutchkintoot.xspec.lsp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The XSpec elements and their attributes and children, for completion and hover. Written from XSpec's schema
 * ({@code src/schemas/xspec.rnc}); the schema itself decides what is valid.
 */
final class Vocabulary {

    static final String NS = "http://www.jenitennison.com/xslt/xspec";

    record Attr(String name, String doc, List<String> values) {

        Attr(String name, String doc) {
            this(name, doc, List.of());
        }
    }

    record Element(String name, String doc, List<Attr> attrs, List<String> children) {}

    private static final List<String> BOOLEAN = List.of("yes", "no");

    private static final Attr LABEL = new Attr("label", "Describes the scenario or expectation. Shown in reports.");
    private static final Attr PENDING = new Attr("pending",
            "Leaves this untested but reported as pending; the value says why.");
    private static final Attr EXPAND_TEXT = new Attr("expand-text", "Works like XSLT's expand-text.", BOOLEAN);
    private static final Attr AS = new Attr("as", "Sequence type of the value.");
    private static final Attr SELECT = new Attr("select", "XPath expression giving the value.");
    private static final Attr HREF = new Attr("href", "Location of an XML document to use as the value.");
    private static final Attr NAME = new Attr("name", "Name of the parameter or variable.");
    private static final List<Attr> SELECTION = List.of(AS, SELECT, HREF);

    private static final List<String> SCHEMATRON_EXPECTS = List.of("expect-assert", "expect-not-assert",
            "expect-report", "expect-not-report", "expect-valid", "expect-rule");

    private static final List<Attr> SCHEMATRON_EXPECT_ATTRS = List.of(PENDING,
            new Attr("label", "Describes the expectation."),
            new Attr("id", "Id of the assert or report, or of its rule or pattern."),
            new Attr("role", "Role of the assert or report, or of its rule (error, warning, info...)."),
            new Attr("location", "XPath of the place in the context document the assert or report is about."),
            new Attr("count", "How many times the assert or report is expected."));

    static final Map<String, Element> ELEMENTS = new LinkedHashMap<>();

    private static void add(String name, String doc, List<Attr> attrs, List<String> children) {
        ELEMENTS.put(name, new Element(name, doc, attrs, children));
    }

    static {
        add("description", "The root of an XSpec file: the tests of one stylesheet, query or Schematron schema.",
                List.of(new Attr("stylesheet", "The XSLT stylesheet under test."),
                        new Attr("query", "Namespace URI of the XQuery library module under test."),
                        new Attr("query-at", "Location of the XQuery library module under test."),
                        new Attr("schematron", "The Schematron schema under test."),
                        new Attr("xproc", "The XProc step or library under test."),
                        new Attr("xslt-version", "XSLT version of the compiled tests (default 3.0)."),
                        new Attr("xquery-version", "XQuery version of the compiled tests (default 3.1)."),
                        new Attr("run-as", "How the stylesheet under test is run.", List.of("import", "external")),
                        new Attr("measure-time", "Time each scenario.", BOOLEAN),
                        new Attr("result-file-threshold",
                                "Save results with more nodes than this as separate files (default inf)."),
                        new Attr("preserve-space", "Elements whose whitespace-only text is kept."),
                        new Attr("threads", "Threads to run the scenarios with (Saxon-EE only)."),
                        new Attr("version", "Version of the tests."), EXPAND_TEXT),
                List.of("helper", "import", "param", "variable", "scenario", "pending"));
        add("helper", "A stylesheet or query module that the tests import in addition to the one under test.",
                List.of(new Attr("stylesheet", "A helper stylesheet."),
                        new Attr("query", "Namespace URI of a helper XQuery module."),
                        new Attr("query-at", "Location of a helper XQuery module."),
                        new Attr("package-name", "An XSLT package to use."),
                        new Attr("package-version", "Version of the XSLT package.")),
                List.of());
        add("import", "Brings in all the scenarios of another XSpec file.",
                List.of(new Attr("href", "The XSpec file to import.")), List.of());
        add("scenario", "The environment in which a piece of processing takes place, and the expectations of it. "
                + "If any scenario has a focus attribute, the scenarios without one are pending.",
                List.of(LABEL, PENDING, new Attr("focus", "Runs only focused scenarios; the value says why."),
                        new Attr("shared", "A shared scenario only runs where an x:like pulls it in.", BOOLEAN),
                        new Attr("catch", "Catch errors into $x:result?err.", BOOLEAN),
                        new Attr("threads", "Threads to run the child scenarios with (Saxon-EE only)."),
                        EXPAND_TEXT),
                concat(List.of("label", "param", "variable", "context", "call", "like", "expect", "pending",
                        "scenario"), SCHEMATRON_EXPECTS));
        add("pending", "Leaves the scenarios and expectations in it untested, but reported as pending.",
                List.of(LABEL, EXPAND_TEXT), concat(List.of("label", "scenario", "expect"), SCHEMATRON_EXPECTS));
        add("like", "Pulls a shared scenario, named by its label, into this one.", List.of(LABEL),
                List.of("label"));
        add("label", "The label of a scenario or expectation, as an element.", List.of(), List.of());
        add("context", "The context item that templates are applied to, or that the function or template is "
                + "called with.",
                concat(List.of(new Attr("mode", "The mode templates are applied in."), EXPAND_TEXT), SELECTION),
                List.of("param", "text"));
        add("call", "Calls a function, a named template or an XProc step, with the parameters in it.",
                List.of(new Attr("function", "The function to call."),
                        new Attr("template", "The named template to call."),
                        new Attr("step", "The XProc step to call."),
                        new Attr("call-as", "How the function is found.", List.of("module-function", "variable")),
                        EXPAND_TEXT),
                List.of("param", "input", "option"));
        add("expect", "An expectation: a boolean test, or the result it should be equal to.",
                concat(List.of(LABEL, PENDING, new Attr("test", "XPath that must be true, or whose result is "
                        + "compared with the expected one."),
                        new Attr("result-type", "Data type of the actual result."),
                        new Attr("port", "Output port of the XProc step."), EXPAND_TEXT), SELECTION),
                List.of("text"));
        add("param", "A parameter: of the stylesheet (under x:description or x:scenario), or passed to the "
                + "function, template or templates applied.",
                concat(List.of(NAME, new Attr("tunnel", "A tunnel parameter.", BOOLEAN),
                        new Attr("position", "Position of the function argument."),
                        new Attr("static", "A static stylesheet parameter.", BOOLEAN), EXPAND_TEXT), SELECTION),
                List.of("text"));
        add("variable", "A variable for the scenarios and expectations that follow.",
                concat(List.of(NAME, EXPAND_TEXT), SELECTION), List.of("text"));
        add("text", "Text that is kept even when it is whitespace only, like xsl:text.", List.of(EXPAND_TEXT),
                List.of());
        add("input", "An input of the XProc step.",
                concat(List.of(new Attr("port", "Name of the input port."), EXPAND_TEXT), SELECTION),
                List.of("text"));
        add("option", "An option of the XProc step.", concat(List.of(NAME, EXPAND_TEXT), SELECTION),
                List.of("text"));
        add("expect-assert", "Schematron: an assert is thrown. Its text, if any, must match the message.",
                SCHEMATRON_EXPECT_ATTRS, List.of());
        add("expect-not-assert", "Schematron: an assert is not thrown.", SCHEMATRON_EXPECT_ATTRS.subList(0, 5),
                List.of());
        add("expect-report", "Schematron: a report is thrown. Its text, if any, must match the message.",
                SCHEMATRON_EXPECT_ATTRS, List.of());
        add("expect-not-report", "Schematron: a report is not thrown.", SCHEMATRON_EXPECT_ATTRS.subList(0, 5),
                List.of());
        add("expect-valid", "Schematron: the context passes validation (warnings and information allowed).",
                List.of(PENDING), List.of());
        add("expect-rule", "Schematron: a rule fires.",
                List.of(PENDING, new Attr("label", "Describes the expectation."),
                        new Attr("id", "Id of the rule."), new Attr("context", "The rule's context attribute."),
                        new Attr("count", "How many times the rule fires.")),
                List.of());
    }

    private Vocabulary() {
    }

    private static <T> List<T> concat(List<T> a, List<T> b) {
        return java.util.stream.Stream.concat(a.stream(), b.stream()).toList();
    }

    static Element element(String localName) {
        return ELEMENTS.get(localName);
    }

    static Attr attr(String element, String attr) {
        Element e = ELEMENTS.get(element);
        if (e == null) {
            return null;
        }
        return e.attrs().stream().filter(a -> a.name().equals(attr)).findFirst().orElse(null);
    }

    /** Markdown for hover and completion. */
    static String doc(Element e) {
        StringBuilder sb = new StringBuilder("**x:").append(e.name()).append("**\n\n").append(e.doc());
        if (!e.attrs().isEmpty()) {
            sb.append("\n\n");
            for (Attr a : e.attrs()) {
                sb.append("- `").append(a.name()).append("`: ").append(a.doc());
                if (!a.values().isEmpty()) {
                    sb.append(" (").append(String.join(" | ", a.values())).append(')');
                }
                sb.append('\n');
            }
        }
        return sb.toString().strip();
    }
}
