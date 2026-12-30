# AGENTS.md

Guidance for AI coding agents working in this repository.

## Repository Overview

Spring Tools provides Spring Boot tooling for Eclipse, VS Code, Eclipse Theia, and AI agents. Its core uses the Language Server Protocol (LSP): Java language servers run as separate processes with thin IDE clients.

## Directory Structure

```text
.
├── headless-services/                 # Java language servers (Maven)
│   ├── commons/                       # Shared libraries and LSP infrastructure
│   ├── spring-boot-language-server/   # Spring Boot LS with JDT LS
│   ├── spring-boot-language-server-standalone/ # Standalone LS with Jandex, without JDT LS
│   ├── manifest-yaml-language-server/ # Cloud Foundry manifests
│   ├── concourse-language-server/     # Concourse CI pipelines
│   ├── bosh-language-server/          # BOSH configuration
│   ├── jdt-ls-extension/              # JDT LS extensions
│   └── xml-ls-extension/              # XML LS extension
├── eclipse-extensions/                # Eclipse plugins (Tycho/Maven)
├── eclipse-language-servers/          # Eclipse LSP4E integration (Tycho/Maven)
├── eclipse-distribution/              # Packaged Eclipse distribution (Tycho/Maven)
├── vscode-extensions/                 # VS Code extensions (npm)
│   ├── vscode-spring-boot/            # Main Spring Boot extension
│   ├── vscode-{concourse,manifest-yaml,bosh}/
│   ├── commons-vscode/                # Shared TypeScript utilities
│   └── boot-dev-pack/                 # Spring Boot extension pack
├── nodejs-packages/                   # Shared Node.js utilities
└── agent-plugins/                     # Standalone LS + MCP for AI agents
    ├── spring-tools/                  # Plugin, skills, hooks, agents, explanations/<CODE>.md
    ├── tools/                         # Checkers, tests, smoke test, behavioral evals
    ├── research-notes/                # TODO_quickfixes.md coverage table
    └── update-local-jars.sh           # Build and copy the standalone LS JAR
```

## Build and Test

### Java Language Servers (Maven)

```bash
cd headless-services
./mvnw clean install                   # Full build and tests
./mvnw clean install -DskipTests=true  # Skip tests
./mvnw clean install -pl spring-boot-language-server -am  # One module and dependencies
./mvnw test                            # All tests
./mvnw test -pl spring-boot-language-server -Dtest=BootLanguageServerTest
./mvnw test -pl spring-boot-language-server -Dtest=BootLanguageServerTest#myTestMethod
```

- Aggregator: `headless-services/pom.xml`; commons parent: `headless-services/commons/pom.xml`.
- Source/target compatibility is Java 25; CI uses JDK 25.
- Main entry point: `org.springframework.ide.vscode.boot.app.BootLanguageServerBootApp`.

### Eclipse (Tycho/Maven)

```bash
cd eclipse-language-servers
./mvnw -Pe439 clean install             # Eclipse 2026-03 (4.39)
./mvnw -Pe440 clean install             # Eclipse 2026-06 (4.40)

cd ../eclipse-distribution
./mvnw -Pe439 -Psnapshot clean package
```

### VS Code Extensions (npm)

Build each extension independently. For the Spring Boot extension:

```bash
cd vscode-extensions/vscode-spring-boot
./scripts/preinstall.sh    # First time: commons-vscode and the LS JAR
npm install
npm run compile            # Other scripts: watch, lint, test
npm run vsce-package       # Pre-release: vsce-pre-release-package
```

`preinstall.sh` packs `commons-vscode`, builds the language-server fat JAR, and extracts it into `language-server/`.

## Agent Plugin

The plugin runs the **standalone** LS (Maven/Gradle classpath + Jandex, no JDT LS). Build its local JAR with:

```bash
./agent-plugins/update-local-jars.sh
```

### Architecture and Host Adapters

- `launcher.js` starts MCP over stdio; `install.js` is the installer CLI/public facade. Cohesive runtime code lives in `spring-tools/lib/`.
- Claude Code: `.claude-plugin/` and `hooks/`.
- Copilot CLI and Codex: portable `plugin.json`, `mcp.json`, and `skills/`; Copilot-specific adapters live in `com.github.copilot/`.
- OpenCode: `opencode/`; Codex catalog: `.agents/plugins/marketplace.json`.
- Runtime and tools require Node.js 22+; CI uses Node 26 LTS. JavaScript uses four spaces and `// @ts-check`; tests use `node:test` with `*.test.mjs`.
- Portable skills follow the Agent Skills specification: front matter uses only `name`, `description`, `license`, `compatibility`, `metadata`, and the space-separated scalar `allowed-tools`.

Every diagnostic code needs an `explanations/<CODE>.md` playbook and a row in `research-notes/TODO_quickfixes.md`. Every MCP tool (`boot/mcp/*Tools.java`) must be reachable through a skill or hook and have a behavioral eval with a mock. After changing the shared `spring-review` skill, regenerate reviewer adapters with `agent-plugins/tools/sync-agent-adapters.mjs --write`.

Run relevant checks from the repository root:

```bash
npm install --prefix agent-plugins/tools
npm --prefix agent-plugins/tools run check       # Playbooks, TODO table, plugin config
node agent-plugins/tools/check-plugin-config.mjs --cross-host
npm --prefix agent-plugins/tools run check:links # External playbook links
npm --prefix agent-plugins/tools run typecheck
npm --prefix agent-plugins/tools test
node agent-plugins/tools/sync-agent-adapters.mjs --check
node agent-plugins/tools/check-eval-runners.mjs --runners --docs --workflow
```

After changing installer/launcher code, hooks, or the standalone LS, rebuild the JAR and run `node agent-plugins/tools/smoke/mcp-smoke.mjs` with Java 25+.

## Language Server Notes

- Full Spring Boot LS uses JDT LS for Java type resolution; the standalone variant uses the project classpath and Jandex.
- In the plugin, `-Dlanguageserver.enabled=false` disables LSP transport. Diagnostics come from `SpringIndexerJava`, `SpringIndexerConfigFiles` (`application*`, `bootstrap*`, `*.factories`), and build-file version validation.

For IDE debugging, start the full LS on port 5007:

```bash
cd headless-services
./mvnw clean install -DskipTests -pl spring-boot-language-server -am
java -Dlanguageserver.standalone=true -jar spring-boot-language-server/target/*-exec.jar
```

For VS Code, set `CONNECT_TO_LS: true` in `lib/Main.ts` and launch the extension workbench. For Eclipse, start a runtime workbench with `-Dboot-java-ls-port=5007`.

### Key Commons Modules

| Module | Purpose |
|---|---|
| `commons-language-server` | Base LSP infrastructure |
| `commons-java` | Java AST parsing and analysis |
| `commons-rewrite` | OpenRewrite integration |
| `commons-maven` / `commons-gradle` | Project model analysis |
| `commons-yaml` | Shared YAML parsing |
| `language-server-test-harness` | LSP test utilities |
| `jpql` | JPQL query validation |

Prefer JDT-based quick fixes in new code; OpenRewrite recipes remain in `commons-rewrite`, with tests in `commons-rewrite-test`.

## CI and Contribution Conventions

- Workflows live in `.github/workflows/`: `snapshot-all.yml` builds nightly artifacts; `multiplatform-ls-build.yml` builds headless services; `agent-plugin-check.yml` checks the agent plugin; `release-standalone-ls.yml` publishes the standalone LS to `cdn.spring.io/spring-tools`.
- Java/Eclipse versions use `X.Y.Z-SNAPSHOT`; VS Code extensions use `X.Y.Z` in `package.json`.
- Add EPL headers and `@author` to new Java classes. Every changed source file must include the current year in its copyright statement.
- Run `./nohttp.sh` to enforce HTTPS in source URLs.
- Use a one-line commit subject referencing `GH-XXXX` and omit co-authored trailers. Follow the commit requirements in [CONTRIBUTING.adoc](CONTRIBUTING.adoc).
- Sign off commits
