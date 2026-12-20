package io.github.hutchkintoot.xspec.lsp;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.util.Properties;

/**
 * {@code java -jar xspec-tools.jar lsp} starts the XSpec language server on stdin and stdout. To run XSpec tests,
 * use the xspec-runner command or the Maven plugin.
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
        if (args.length == 1 && (args[0].equals("-V") || args[0].equals("--version"))) {
            System.out.println("xspec-tools " + version() + " (XSpec " + xspecVersion() + ")");
            return;
        }
        System.err.println("""
                Usage: java -jar xspec-tools.jar lsp        start the XSpec language server on stdin and stdout
                       java -jar xspec-tools.jar --version  print the version
                To run XSpec tests, use xspec-runner or the Maven plugin: \
                https://github.com/hutchkintoot/xspec-runner-maven-plugin""");
        System.exit(2);
    }

    private static Properties properties;

    private static synchronized Properties properties() {
        if (properties == null) {
            properties = new Properties();
            try (InputStream in = Main.class.getResourceAsStream("xspec-tools.properties")) {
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
