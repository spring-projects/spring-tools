/*******************************************************************************
 * Copyright (c) 2026 Broadcom
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Broadcom - initial API and implementation
 *******************************************************************************/

// Unit tests for the pure parts of launcher.js (Java selection, JVM arguments). The end-to-end
// behaviour against a real JVM is covered by tools/smoke/mcp-smoke.mjs.

import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';
import { test } from 'node:test';

const require = createRequire(import.meta.url);
const here = dirname(fileURLToPath(import.meta.url));
const pluginRoot = join(here, '..', '..', 'spring-tools');
const launcher = require(join(pluginRoot, 'launcher.js'));
const { defaultInstallDir, pluginVersion } = require(join(pluginRoot, 'install.js'));
const { MIN_JAVA_MAJOR, SERVER_INSTRUCTIONS, serverInstructions, parseJavaMajor, javaCandidates, pickJava, splitOpts, watchEnabled, buildJavaArgs, resolveProjectDir, resolveDataDir } = launcher;
const TOO_OLD_JAVA_MAJOR = MIN_JAVA_MAJOR - 1;

test('parses the major version from java -version output of old and new JDKs', () => {
    assert.equal(parseJavaMajor('openjdk version "21.0.2" 2024-01-16\nOpenJDK Runtime Environment'), 21);
    assert.equal(parseJavaMajor('java version "1.8.0_392"\nJava(TM) SE Runtime Environment'), 8);
    assert.equal(parseJavaMajor('openjdk version "25" 2025-09-16'), 25);
    assert.equal(parseJavaMajor('openjdk version "17.0.10" 2024-01-16 LTS'), 17);
    assert.equal(parseJavaMajor(''), null);
    assert.equal(parseJavaMajor('bash: java: command not found'), null);
});

test('persistent data directory prefers explicit and host-provided locations then falls back to the user home', () => {
    assert.equal(resolveDataDir({ env: { SPRING_TOOLS_DATA_DIR: '/custom/data', CLAUDE_PLUGIN_DATA: '/claude' }, home: '/home/test' }), resolve('/custom/data'));
    assert.equal(resolveDataDir({ env: { CLAUDE_PLUGIN_DATA: '/claude', PLUGIN_DATA: '/plugin' }, home: '/home/test' }), resolve('/claude'));
    assert.equal(resolveDataDir({ env: { PLUGIN_DATA: '/plugin' }, home: '/home/test' }), resolve('/plugin'));
    assert.equal(resolveDataDir({ env: { SPRING_TOOLS_DATA_DIR: 'relative/data' }, home: '/home/test' }), join(process.cwd(), 'relative/data'));
    assert.equal(resolveDataDir({ env: {}, home: '/home/test' }), resolve('/home/test/.spring-tools/data'));
});

test('installer and launcher share data-directory precedence and versioned JAR placement', () => {
    const environments = [
        { SPRING_TOOLS_DATA_DIR: '/custom/data', CLAUDE_PLUGIN_DATA: '/claude', PLUGIN_DATA: '/plugin' },
        { CLAUDE_PLUGIN_DATA: '/claude', PLUGIN_DATA: '/plugin' },
        { PLUGIN_DATA: '/plugin' },
        {},
    ];
    for (const env of environments) {
        const dataDir = resolveDataDir({ env, home: '/home/test' });
        assert.equal(defaultInstallDir(pluginRoot, env, '/home/test'), join(dataDir, 'language-server', pluginVersion(pluginRoot)));
    }
});

test('candidates are tried most specific first: SPRING_TOOLS_JAVA, JAVA_HOME, then PATH', () => {
    const all = javaCandidates({ SPRING_TOOLS_JAVA: '/opt/jdk/bin/java', JAVA_HOME: '/usr/lib/jvm/jdk' }, 'linux');
    assert.deepEqual(all.map((c) => c.source), ['SPRING_TOOLS_JAVA', 'JAVA_HOME', 'PATH']);
    assert.equal(all[1].java, join('/usr/lib/jvm/jdk', 'bin', 'java'));
    assert.deepEqual(javaCandidates({}, 'linux').map((c) => c.java), ['java']);
    assert.ok(javaCandidates({ JAVA_HOME: 'C:\\jdk' }, 'win32')[0].java.endsWith('java.exe'));
});

test('picks the first candidate that meets the minimum Java version and skips older or broken ones', () => {
    const javaHome = javaCandidates({ JAVA_HOME: '/old' }, process.platform)[0].java;
    const versions = { [javaHome]: `openjdk version "${TOO_OLD_JAVA_MAJOR}.0.10"`, java: `openjdk version "${MIN_JAVA_MAJOR}.0.1"`, '/new/bin/java': `openjdk version "${MIN_JAVA_MAJOR + 1}"` };
    const probe = (java) => (java in versions ? { output: versions[java] } : { output: '', error: 'ENOENT' });
    const picked = pickJava(javaCandidates({ JAVA_HOME: '/old', SPRING_TOOLS_JAVA: '/missing/java' }, process.platform), probe);
    assert.equal(picked.java, 'java');
    assert.equal(picked.major, MIN_JAVA_MAJOR);
    assert.deepEqual(picked.tried.map((t) => [t.source, t.major, t.error ?? null]), [
        ['SPRING_TOOLS_JAVA', null, 'ENOENT'],
        ['JAVA_HOME', TOO_OLD_JAVA_MAJOR, null],
        ['PATH', MIN_JAVA_MAJOR, null],
    ]);
    assert.equal(pickJava(javaCandidates({ SPRING_TOOLS_JAVA: '/new/bin/java' }, 'linux'), probe).major, MIN_JAVA_MAJOR + 1);
});

test('negative control: no usable Java yields no pick but a full record of what was tried', () => {
    const picked = pickJava(javaCandidates({ JAVA_HOME: '/old' }, 'linux'), () => ({ output: `openjdk version "${TOO_OLD_JAVA_MAJOR}.0.1"` }));
    assert.equal(picked.java, null);
    assert.equal(picked.tried.length, 2);
    assert.ok(picked.tried.every((t) => t.major === TOO_OLD_JAVA_MAJOR && t.major < MIN_JAVA_MAJOR));
});

test('splits SPRING_TOOLS_JAVA_OPTS like a shell would', () => {
    assert.deepEqual(splitOpts(undefined), []);
    assert.deepEqual(splitOpts('  -Xmx2g   -XX:+UseZGC '), ['-Xmx2g', '-XX:+UseZGC']);
    assert.deepEqual(splitOpts('-Dfoo="a b" -Dbar=\'c d\''), ['-Dfoo=a b', '-Dbar=c d']);
});

test('JVM arguments put user options after the defaults so they win, and end with -jar <path>', () => {
    const args = buildJavaArgs({ jarPath: '/p/ls.jar', dataDir: '/data', projectDir: '/proj', extraOpts: ['-Xmx2g'] });
    assert.ok(args.indexOf('-Xmx1024m') < args.indexOf('-Xmx2g'));
    assert.deepEqual(args.slice(-2), ['-jar', '/p/ls.jar']);
    assert.ok(args.includes('-Dspring.ai.mcp.server.stdio=true'));
    assert.ok(args.includes('-Dlanguageserver.enabled=false'));
    assert.ok(args.includes('-Dlanguageserver.standalone.project-dir=/proj'));
    assert.ok(args.includes(`-Dlogging.file.name=${join('/data', 'boot-ls.log')}`));
    assert.ok(args.includes(`-Dspring.ai.mcp.server.instructions=${serverInstructions()}`));
});

test('the file watcher is on by default and SPRING_TOOLS_LS_WATCH=false turns it off', () => {
    const base = { jarPath: '/p/ls.jar', dataDir: '/data', projectDir: '/proj' };
    assert.ok(buildJavaArgs(base).includes('-Dlanguageserver.standalone.filewatcher.enabled=true'));
    assert.ok(buildJavaArgs({ ...base, watch: false }).includes('-Dlanguageserver.standalone.filewatcher.enabled=false'));
    for (const value of [undefined, '', 'true', 'yes', '1']) {
        assert.equal(watchEnabled(value), true, `watchEnabled(${JSON.stringify(value)})`);
    }
    for (const value of ['false', 'FALSE', ' 0 ', 'no', 'off']) {
        assert.equal(watchEnabled(value), false, `watchEnabled(${JSON.stringify(value)})`);
    }
    // The property must precede user options so SPRING_TOOLS_JAVA_OPTS can still override it.
    const args = buildJavaArgs({ ...base, extraOpts: ['-Dlanguageserver.standalone.filewatcher.enabled=false'] });
    assert.ok(args.indexOf('-Dlanguageserver.standalone.filewatcher.enabled=true') < args.lastIndexOf('-Dlanguageserver.standalone.filewatcher.enabled=false'));
});

test('server instructions name entry-point tools, use host-neutral skill guidance, and stay under 2 KB', () => {
    for (const tool of ['getProjectList', 'getProjectDiagnostics', 'fileChanged', 'refreshWorkspace', 'getBeanDetails', 'getRequestMappings']) {
        assert.ok(SERVER_INSTRUCTIONS.includes(tool), `${tool} should be mentioned`);
    }
    // Each host-neutral skill name must map to an installed skill in this package.
    for (const skill of ['quickfix', 'validate']) {
        assert.ok(existsSync(join(pluginRoot, 'skills', skill, 'SKILL.md')), `skill ${skill} referenced by the instructions is missing`);
    }
    assert.ok(SERVER_INSTRUCTIONS.includes('watches'), 'clients should know they need not notify the server about every edit');
    assert.ok(!SERVER_INSTRUCTIONS.includes('/spring-tools:'), 'host-specific slash invocations do not work on every client');
    assert.ok(SERVER_INSTRUCTIONS.includes('explanations/<CODE>.md'));
    assert.ok(Buffer.byteLength(SERVER_INSTRUCTIONS, 'utf8') < 2048);
    assert.ok(!/["\n]/.test(SERVER_INSTRUCTIONS), 'quotes and newlines would complicate argv quoting on Windows');
});

test('the instructions carry the absolute playbook directory for clients that do not expand path placeholders', () => {
    const instructions = serverInstructions('/plugins/spring-tools');
    assert.ok(instructions.startsWith(SERVER_INSTRUCTIONS));
    assert.ok(instructions.includes(join('/plugins/spring-tools', 'explanations')));
    assert.ok(instructions.includes('<CODE>.md'));
    assert.ok(Buffer.byteLength(serverInstructions(pluginRoot), 'utf8') < 2048);
    assert.ok(!/["\n]/.test(instructions));
    // The directory must really exist, otherwise every client is pointed at a dangling path.
    assert.ok(existsSync(join(pluginRoot, 'explanations')));
});

test('the project directory falls back from the explicit override down to the Copilot session state', () => {
    const root = mkdtempSync(join(tmpdir(), 'spring-tools-projectdir-'));
    try {
        const plugin = join(root, 'plugin');
        const workspace = join(root, 'workspace');
        const other = join(root, 'other');
        const home = join(root, 'home');
        const session = join(home, '.copilot', 'session-state', 'sess-1');
        for (const dir of [plugin, workspace, other, session]) {
            mkdirSync(dir, { recursive: true });
        }
        writeFileSync(join(session, 'workspace.yaml'), `version: 1\ncwd: ${workspace}\nmodel: gpt\n`);
        const resolve = (env, cwd) => resolveProjectDir({ env, cwd, pluginRoot: plugin, home });

        // An explicit override always wins, even over a perfectly good working directory.
        assert.deepEqual(resolve({ SPRING_TOOLS_PROJECT_DIR: other, CLAUDE_PROJECT_DIR: workspace }, workspace), { dir: other, source: 'SPRING_TOOLS_PROJECT_DIR', detected: true });
        // Claude Code exports the project directory; Copilot does not but starts the server in the plugin.
        assert.deepEqual(resolve({ CLAUDE_PROJECT_DIR: workspace }, plugin), { dir: workspace, source: 'CLAUDE_PROJECT_DIR', detected: true });
        assert.deepEqual(resolve({}, workspace), { dir: workspace, source: 'working directory', detected: true });
        assert.deepEqual(resolve({ COPILOT_AGENT_SESSION_ID: 'sess-1' }, plugin), { dir: workspace, source: 'Copilot session state', detected: true });
        assert.deepEqual(resolve({ PWD: workspace }, plugin), { dir: workspace, source: 'PWD', detected: true });

        assert.throws(() => resolve({ SPRING_TOOLS_PROJECT_DIR: join(root, 'gone'), PWD: workspace }, plugin), /SPRING_TOOLS_PROJECT_DIR is not an existing directory/);

        // Nothing usable: never index the plugin itself, and say that the detection failed.
        assert.deepEqual(resolve({ CLAUDE_PROJECT_DIR: join(root, 'gone'), PWD: plugin, COPILOT_AGENT_SESSION_ID: 'nope' }, plugin), { dir: plugin, source: 'working directory', detected: false });
        // A session id must not be able to escape the session-state directory.
        assert.equal(resolve({ COPILOT_AGENT_SESSION_ID: '../../..' }, plugin).detected, false);
    } finally {
        rmSync(root, { recursive: true, force: true });
    }
});

test('Copilot workspace YAML decodes quoted cwd scalars, comments, escapes and CRLF', () => {
    const root = mkdtempSync(join(tmpdir(), 'spring-tools-copilot-yaml-'));
    try {
        const plugin = join(root, 'plugin');
        const home = join(root, 'home');
        const single = join(root, "single # it's workspace");
        const double = join(root, 'double # workspace ✓');
        const plain = join(root, 'plain#workspace');
        mkdirSync(plugin, { recursive: true });
        const cases = [
            {
                id: 'single',
                workspace: single,
                yaml: `version: 1\r\ncwd: '${single.replaceAll("'", "''")}' # quoted workspace\r\nmodel: gpt\r\n`,
            },
            {
                id: 'double',
                workspace: double,
                yaml: `version: 1\ncwd: ${JSON.stringify(double).replace('double ', 'double\\ ').replace('#', '\\x23').replace('✓', '\\U00002713')}\n`,
            },
            {
                id: 'plain',
                workspace: plain,
                yaml: `version: 1\r\ncwd: ${plain} # plain scalar comment\r\n`,
            },
        ];
        for (const { id, workspace, yaml } of cases) {
            mkdirSync(workspace, { recursive: true });
            const session = join(home, '.copilot', 'session-state', id);
            mkdirSync(session, { recursive: true });
            writeFileSync(join(session, 'workspace.yaml'), yaml);
            assert.deepEqual(
                resolveProjectDir({ env: { COPILOT_AGENT_SESSION_ID: id }, cwd: plugin, pluginRoot: plugin, home }),
                { dir: workspace, source: 'Copilot session state', detected: true },
            );
        }
        const invalid = join(home, '.copilot', 'session-state', 'invalid');
        mkdirSync(invalid, { recursive: true });
        writeFileSync(join(invalid, 'workspace.yaml'), `cwd: "${single}\n`);
        assert.equal(resolveProjectDir({ env: { COPILOT_AGENT_SESSION_ID: 'invalid' }, cwd: plugin, pluginRoot: plugin, home }).detected, false);
    } finally {
        rmSync(root, { recursive: true, force: true });
    }
});

test('the launcher fails fast with an actionable message when no supported Java runtime is available', (t) => {
    const emptyBin = mkdtempSync(join(tmpdir(), 'spring-tools-nojava-'));
    try {
        const result = spawnSync(process.execPath, [join(pluginRoot, 'launcher.js')], {
            encoding: 'utf8',
            timeout: 30000,
            env: { PATH: emptyBin, HOME: emptyBin, CLAUDE_PROJECT_DIR: emptyBin, CLAUDE_PLUGIN_DATA: emptyBin },
        });
        if (result.error?.code === 'EPERM') {
            t.skip('sandbox denies child process creation');
            return;
        }
        assert.equal(result.status, 1);
        assert.match(result.stderr, new RegExp(`No Java ${MIN_JAVA_MAJOR}\\+ runtime found`));
        assert.match(result.stderr, /JAVA_HOME or SPRING_TOOLS_JAVA/);
        assert.equal(result.stdout, '', 'stdout is the MCP channel and must stay silent');
    } finally {
        rmSync(emptyBin, { recursive: true, force: true });
    }
});

test('launcher SIGHUP and SIGTERM both terminate the fake child JVM with SIGTERM', { skip: process.platform === 'win32' ? 'POSIX signal regression' : false }, async (t) => {
    for (const signal of ['SIGHUP', 'SIGTERM']) {
        await t.test(signal, async () => {
            const root = mkdtempSync(join(tmpdir(), 'spring-tools-signal-'));
            const fakeJava = join(root, 'fake-java.cjs');
            const ready = join(root, 'java-ready');
            const received = join(root, 'java-signal');
            const jar = join(root, 'server.jar');
            const workspace = join(root, 'workspace');
            mkdirSync(workspace);
            writeFileSync(jar, 'fake');
            writeFileSync(fakeJava, `#!/usr/bin/env node
const fs = require('fs');
if (process.argv.includes('-version')) {
    console.error('openjdk version "${MIN_JAVA_MAJOR}.0.1"');
    process.exit(0);
}
fs.writeFileSync(process.env.FAKE_JAVA_READY, String(process.pid));
process.on('SIGTERM', () => {
    fs.writeFileSync(process.env.FAKE_JAVA_SIGNAL, 'SIGTERM');
    process.exit(0);
});
setInterval(() => {}, 1000);
`);
            chmodSync(fakeJava, 0o755);
            const child = spawn(process.execPath, [join(pluginRoot, 'launcher.js')], {
                cwd: pluginRoot,
                env: {
                    PATH: process.env.PATH || '',
                    HOME: root,
                    SPRING_TOOLS_JAVA: fakeJava,
                    SPRING_TOOLS_LS_JAR: jar,
                    SPRING_TOOLS_PROJECT_DIR: workspace,
                    SPRING_TOOLS_DATA_DIR: root,
                    FAKE_JAVA_READY: ready,
                    FAKE_JAVA_SIGNAL: received,
                },
                stdio: ['ignore', 'pipe', 'pipe'],
            });
            let stderr = '';
            child.stderr.setEncoding('utf8');
            child.stderr.on('data', (chunk) => { stderr += chunk; });
            const closed = new Promise((resolve) => child.once('close', (code, closeSignal) => resolve({ code, closeSignal })));
            let javaPid;
            let watchdog;
            try {
                const deadline = Date.now() + 10000;
                while (!existsSync(ready)) {
                    if (Date.now() > deadline) throw new Error(`fake JVM did not start: ${stderr}`);
                    await delay(25);
                }
                javaPid = Number(readFileSync(ready, 'utf8'));
                assert.ok(Number.isSafeInteger(javaPid) && javaPid > 0);
                assert.equal(child.kill(signal), true);
                const exit = await Promise.race([
                    closed,
                    new Promise((_, reject) => {
                        watchdog = setTimeout(() => reject(new Error(`launcher did not exit after ${signal}: ${stderr}`)), 10000);
                        watchdog.unref();
                    }),
                ]);
                assert.deepEqual(exit, { code: 0, closeSignal: null }, stderr);
                assert.equal(readFileSync(received, 'utf8'), 'SIGTERM');
            } finally {
                clearTimeout(watchdog);
                if (child.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
                if (javaPid && !existsSync(received)) {
                    try { process.kill(javaPid, 'SIGKILL'); } catch { /* fake JVM already exited */ }
                }
                rmSync(root, { recursive: true, force: true });
            }
        });
    }
});

test('a cached plugin without a workspace exits before downloading and keeps MCP stdout clean', () => {
    const result = spawnSync(process.execPath, [join(pluginRoot, 'launcher.js')], {
        cwd: pluginRoot,
        encoding: 'utf8',
        timeout: 10000,
        env: { PATH: process.env.PATH, PWD: pluginRoot },
    });
    assert.equal(result.status, 1, result.stderr);
    assert.match(result.stderr, /refusing to index the plugin directory/);
    assert.match(result.stderr, /SPRING_TOOLS_PROJECT_DIR/);
    assert.equal(result.stdout, '');
    assert.doesNotMatch(result.stderr, /Downloading/);
});
