package io.github.hutchkintoot.xspec.lsp;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.util.Properties;

/**
 * {@code java -jar xspec-tools.jar lsp} starts the XSpec language server on stdin and stdout. Anything else runs
 * the XSpec runner, as {@code xspec-runner} would ({@code --help} lists its options).
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("lsp")) {
            // stdout carries the protocol: anything else printed there (by Saxon, an initializer...) goes to stderr
            PrintStream protocol = System.out;
            System.setOut(System.err);
            XSpecLanguageServer.launch(System.in, protocol);
            return;
        }
        io.github.hutchkintoot.xspec.runner.cli.Main.main(args);
    }

    private static Properties properties;

    private static synchronized Properties properties() {
        if (properties == null) {
            properties = new Properties();
            try (InputStream in = io.github.hutchkintoot.xspec.runner.cli.Main.class
                    .getResourceAsStream("cli.properties")) {
                if (in != null) {
                    properties.load(in);
                }
            } catch (IOException e) {
                // versions are shown as unknown
            }
        }
        return properties;
    }

    static String version() {
        return properties().getProperty("version", "?");
    }

    static String xspecVersion() {
        return properties().getProperty("xspec.version", "?");
    }
}
