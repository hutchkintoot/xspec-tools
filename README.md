# XSpec Tools

A language server for [XSpec](https://github.com/xspec/xspec) files, for any editor that speaks LSP. It checks
XSpec files with the same code as the [XSpec runner](https://github.com/hutchkintoot/xspec-runner-maven-plugin)
(its `xspec-runner-core` library), and shows the results of the last run where the failures are.

The [XSpec extension for Zed](https://github.com/hutchkintoot/zed-xspec) downloads it from the
[releases](https://github.com/hutchkintoot/xspec-tools/releases).

## Usage

`xspec-tools-<version>-all.jar` needs Java 21 or later. It bundles XSpec 4.1.2 and Saxon-HE 12.9, the version
[xslt-tools](https://github.com/hutchkintoot/xslt-tools) uses. The language server reads the stylesheets under
test with xslt-tools.

```sh
java -jar xspec-tools-<version>-all.jar lsp         # the language server, on stdin and stdout
java -jar xspec-tools-<version>-all.jar --version
```

The jar does not run tests. Run them with the `xspec-runner` command or the Maven plugin, from the
[XSpec runner](https://github.com/hutchkintoot/xspec-runner-maven-plugin) project. The language server then shows
their results.

## Features

The language server, `xspec-ls`, gives for `.xspec` files:

- **Diagnostics** from XSpec's RELAX NG schema as you type, and from XSpec's and Saxon's compilers when a file
  is opened or saved. Errors in the stylesheet under test show too, on the attribute that names it.
- **Results of the last run**: failed expectations appear on their `x:expect`. They are read from the JUnit
  reports in `target/xspec-reports/junit` (anywhere below the workspace), whatever ran the tests: `mvn verify`,
  the command or an editor task. If several folders have a report of the same test file, the newest counts. Only
  reports from XSpec runner 0.10.0 on name their files.
- **Completion and hover** for XSpec's elements and attributes, and for the functions, named templates and modes
  of the stylesheet under test and the helper stylesheets in `x:call/@function`, `x:call/@template` and
  `x:context/@mode`, with their signatures and documentation.
- **Go to definition** from `@stylesheet`, `@schematron`, `@query-at` and `@href` to the file, from function,
  template and mode names to their declaration, and from `x:like` to the shared scenario.
- An **outline** of the scenarios and expectations.

Includes, imports and `@href` values are followed through the project's XML catalogs. The server finds them as
xslt-tools does (`.zed/xslt.json` or `.xslt/scenarios.json`, else `XML_CATALOG_FILES`).

Initialization options:

| Option | Default | |
|---|---|---|
| `validateDelayMs` | `300` | Wait after a change before validating |
| `loadExtensions` | `false` | Run the project's Saxon initializers (from the same files) when compiling tests. Off by default, as it runs the project's code as soon as an XSpec file is opened |
| `reportsDirectories` | | More reports folders to read results from (their `junit/` folder), for `-o` or `reportsDirectory` |
| `warnings` | | Messages to show the user, for an editor extension that checks its own settings |

The server unpacks the bundled XSpec in `$XDG_CACHE_HOME/xspec-tools` (else `~/.cache/xspec-tools`), and
compiles tests there.

## History

Up to 0.11.0, the language server was the `lsp` module of the XSpec runner project. Its jar was released
there, and it also ran tests (`java -jar xspec-tools.jar [runner options]`), with an `xspec-runner` launcher
for it. From 0.12.0 it is released here, and it is only the language server.

## Building

```sh
./mvnw verify   # tests, and target/xspec-tools-<version>-all.jar
```

`xspec-runner-core` comes from Maven Central. Only the types listed in its `package-info.java` are used: that
project keeps them compatible between minor releases.

## Releasing

1. In a pull request, set the version in `pom.xml`
   (`./mvnw versions:set -DnewVersion=0.12.0 -DgenerateBackupPoms=false`) and merge it.
2. Tag the merge and push the tag: `git tag -a v0.12.0 -m "Release 0.12.0" && git push origin v0.12.0`.
   The Release workflow builds and tests it, then attaches `xspec-tools-<version>-all.jar` and its `.sha256` to
   the tag's GitHub release. If there is no release yet, it creates a draft: write the notes there and publish
   it.
3. In another pull request, move `pom.xml` to the next `-SNAPSHOT` version.

## Licence

MIT, see [LICENSE](LICENSE).
