package io.github.hutchkintoot.xspec.lsp;

import java.io.IOException;
import java.net.URL;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.hutchkintoot.xslt.core.Catalogs;
import io.github.hutchkintoot.xslt.core.Extensions;
import io.github.hutchkintoot.xspec.runner.Problem;
import io.github.hutchkintoot.xspec.runner.SaxonEnvironment;
import io.github.hutchkintoot.xspec.runner.XSpecDistribution;
import io.github.hutchkintoot.xspec.runner.XSpecRunner;
import io.github.hutchkintoot.xspec.runner.XSpecTest;
import net.sf.saxon.s9api.SaxonApiException;

/**
 * Compiles XSpec files without running them ({@link XSpecRunner#check}), with the bundled XSpec, the project's
 * catalogs and, when allowed, its Saxon initializers. One Saxon processor per set of catalogs and extensions, as
 * XSpec's own stylesheets are compiled once per processor.
 */
final class Checker {

    private final XSpecDistribution xspec;
    private final Path work;
    private final Map<String, SaxonEnvironment> envs = new ConcurrentHashMap<>();

    Checker(XSpecDistribution xspec, Path work) {
        this.xspec = xspec;
        this.work = work;
    }

    /** Unpacks the XSpec bundled with the runner into {@code cache} (once per version). */
    static XSpecDistribution bundledXSpec(Path cache) throws IOException {
        URL zip = io.github.hutchkintoot.xspec.runner.cli.Main.class.getResource("xspec.zip");
        if (zip == null) {
            throw new IOException("The bundled XSpec is missing from the jar");
        }
        String version = Main.xspecVersion();
        return XSpecDistribution.unpack(zip, "bundled XSpec " + version, cache.resolve("xspec-" + version));
    }

    XSpecDistribution xspec() {
        return xspec;
    }

    /**
     * @param extensions the project's extensions to load, or {@code null} not to run the project's code
     */
    List<Problem> check(Path file, Catalogs catalogs, Extensions extensions) throws SaxonApiException {
        SaxonEnvironment env = env(catalogs, extensions);
        Path dir = work.resolve(Integer.toHexString(file.toAbsolutePath().normalize().toString().hashCode()));
        XSpecRunner runner = new XSpecRunner(env, new XSpecRunner.Options(dir, dir.resolve("reports"), false, false,
                false, null, null));
        String name = file.getFileName().toString();
        return runner.check(new XSpecTest(file.toAbsolutePath().normalize(), name, "check"));
    }

    /** The folder intermediate files of checks go to. */
    Path work() {
        return work;
    }

    private SaxonEnvironment env(Catalogs catalogs, Extensions extensions) throws SaxonApiException {
        String key = catalogs.files + "|" + (extensions == null ? "-" : System.identityHashCode(extensions));
        SaxonEnvironment env = envs.get(key);
        if (env != null) {
            return env;
        }
        env = new SaxonEnvironment(xspec, new SaxonEnvironment.Settings(true, catalogs.files, List.of(), null,
                SaxonEnvironment.Edition.HE, null));
        if (extensions != null && !extensions.isEmpty()) {
            try {
                extensions.applyTo(env.processor());
            } catch (Extensions.ExtensionsException e) {
                throw new SaxonApiException("Cannot load the project's extensions: " + e.getMessage(), e);
            }
        }
        if (envs.size() > 8) {
            envs.clear();
        }
        envs.put(key, env);
        return env;
    }
}
