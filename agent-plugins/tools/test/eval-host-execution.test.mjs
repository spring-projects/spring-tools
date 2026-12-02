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

import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { chmodSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

const here = dirname(fileURLToPath(import.meta.url));
const root = resolve(here, '..', '..', '..');
const runner = (name) => join(root, 'agent-plugins/tools/evals', name);

const fakePrelude = `
import { appendFileSync, copyFileSync, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const args = process.argv.slice(2);
const judging = args.join(' ').includes('You are grading the answer');
const valueAfter = (flag) => {
    const index = args.indexOf(flag);
    return index === -1 ? undefined : args[index + 1];
};
const writeAnswer = (text) => {
    const output = valueAfter('--output-last-message');
    if (output) writeFileSync(output, text + '\\n');
};
const emitCodexItem = (item) => console.log(JSON.stringify({ type: 'item.completed', item }));
`;

function shellQuote(value) {
    return `'${value.replaceAll("'", `'"'"'`)}'`;
}

/** Node fakes need only a tiny platform launcher; the behavior itself is portable JavaScript. */
function fakeHost(name, body) {
    const dir = mkdtempSync(join(tmpdir(), `spring-tools-${name}-eval-`));
    const script = join(dir, `${name}.mjs`);
    const windowsHook = join(dir, 'windows-spawn-hook.cjs');
    writeFileSync(script, `${fakePrelude}\n${body}\n`);
    writeFileSync(windowsHook, `
const childProcess = require('node:child_process');
const { syncBuiltinESMExports } = require('node:module');
const originalSpawnSync = childProcess.spawnSync;
childProcess.spawnSync = (command, args, options) => originalSpawnSync(
    command,
    args,
    typeof command === 'string' && command.toLowerCase().endsWith('.cmd')
        ? { ...options, shell: true }
        : options,
);
syncBuiltinESMExports();
`);
    const file = join(dir, process.platform === 'win32' ? `${name}.cmd` : name);
    if (process.platform === 'win32') {
        writeFileSync(file, `@echo off\r\n"${process.execPath}" "${script}" %*\r\n`);
    } else {
        writeFileSync(file, `#!/bin/sh\nexec ${shellQuote(process.execPath)} ${shellQuote(script)} "$@"\n`);
        chmodSync(file, 0o755);
    }
    return { dir, file, windowsHook };
}

function runEval({ host, runnerName, caseName, env = {} }) {
    const runnerPath = runner(runnerName);
    const args = process.platform === 'win32'
        ? ['--require', host.windowsHook, runnerPath, '--case', caseName]
        : [runnerPath, '--case', caseName];
    return spawnSync(process.execPath, args, {
        cwd: root,
        encoding: 'utf8',
        timeout: 60000,
        env: { ...process.env, ...env },
    });
}

function outputOf(result) {
    return `${result.stdout ?? ''}\n${result.stderr ?? ''}`;
}

function assertRunnerPassed(result) {
    if (result.error) {
        throw result.error;
    }
    assert.equal(result.status, 0, outputOf(result));
    assert.match(outputOf(result), /1\/1 cases passed/);
}

const codexReviewStub = `
if (args[0] === '--version') {
    console.log('codex 1.0.0-eval');
} else {
    if (process.env.CODEX_CONFIG_CAPTURE && process.env.CODEX_HOME) {
        const config = join(process.env.CODEX_HOME, 'config.toml');
        if (readFileSync(config, 'utf8').includes('mock-mcp-server')) {
            copyFileSync(config, process.env.CODEX_CONFIG_CAPTURE);
        }
    }
    if (judging) {
        writeAnswer('PASS');
        emitCodexItem({ id: 'j1', type: 'agent_message', text: 'PASS' });
    } else {
        const answer = 'Remove the redundant @Autowired constructor.';
        writeAnswer(answer);
        emitCodexItem({ id: 'i1', type: 'agent_message', text: answer });
    }
}
`;

const codexEmptyStub = `
if (args[0] === '--version') {
    console.log('codex 1.0.0-eval');
} else {
    writeAnswer('done');
    emitCodexItem({ id: 'i1', type: 'agent_message', text: 'done' });
}
`;

const codexCollabStub = `
if (args[0] === '--version') {
    console.log('codex 1.0.0-eval');
} else if (judging) {
    writeAnswer('PASS');
    emitCodexItem({ id: 'j1', type: 'agent_message', text: 'PASS' });
} else {
    const answer = 'Remove @Autowired; Spring Boot 4.0.8 is available.';
    writeAnswer(answer);
    console.log(JSON.stringify({ type: 'thread.started', thread_id: 'thr_review' }));
    emitCodexItem({ id: 'c1', type: 'collab_tool_call', tool: 'spawn_agent', receiver_thread_ids: ['thr_review'], sender_thread_id: 'thr_parent', agents_states: {}, status: 'completed', prompt: 'Review the project' });
    emitCodexItem({ id: 'c2', type: 'collab_tool_call', tool: 'wait', receiver_thread_ids: ['thr_review'], sender_thread_id: 'thr_parent', agents_states: {}, status: 'completed' });
    emitCodexItem({ id: 'i1', type: 'agent_message', text: answer });
}
`;

const codexUnexpectedExecStub = `
if (args[0] === '--version') {
    console.log('codex 1.0.0-eval');
} else {
    process.exitCode = 99;
}
`;

function codexCommandStub(command, exitCode = 0) {
    return `
if (args[0] === '--version') {
    console.log('codex 1.0.0-eval');
} else if (judging) {
    writeAnswer('PASS');
    emitCodexItem({ id: 'j1', type: 'agent_message', text: 'PASS' });
} else {
    const answer = 'Remove the redundant @Autowired constructor.';
    writeAnswer(answer);
    emitCodexItem({ id: 'c1', type: 'command_execution', exit_code: ${exitCode}, command: ${JSON.stringify(command)} });
    emitCodexItem({ id: 'i1', type: 'agent_message', text: answer });
}
`;
}

const opencodeStub = `
if (process.env.OPENCODE_ARGS_CAPTURE) {
    appendFileSync(process.env.OPENCODE_ARGS_CAPTURE, JSON.stringify(args) + '\\n');
}
if (args[0] === '--version') {
    console.log('opencode 2.0.0-eval');
} else {
    if (process.env.OPENCODE_SKILL_CAPTURE) {
        writeFileSync(process.env.OPENCODE_SKILL_CAPTURE, readFileSync('.agents/skills/architecture/SKILL.md', 'utf8'));
    }
    if (process.env.OPENCODE_CONFIG && process.env.OPENCODE_CONFIG_CAPTURE
        && readFileSync(process.env.OPENCODE_CONFIG, 'utf8').includes('mock-mcp-server')) {
        copyFileSync(process.env.OPENCODE_CONFIG, process.env.OPENCODE_CONFIG_CAPTURE);
    }
    if (judging) {
        console.log(JSON.stringify({ type: 'text', part: { text: 'PASS' } }));
    } else {
        console.log(JSON.stringify({ type: 'text', part: { text: 'Remove the redundant @Autowired constructor.' } }));
        console.log(JSON.stringify({ type: 'tool_use', part: { tool: 'skill', state: { input: { id: 'spring-review' } }, callID: 'c1', id: 'p1', sessionID: 'ses_eval', messageID: 'msg_eval', type: 'tool' } }));
    }
}
`;

const copilotStub = `
if (args[0] === '--version') {
    console.log('copilot 1.0.0-eval');
} else {
    if (process.env.COPILOT_ARGS_CAPTURE) {
        appendFileSync(process.env.COPILOT_ARGS_CAPTURE, JSON.stringify({
            args,
            telemetry: process.env.COPILOT_DISABLE_TELEMETRY,
        }) + '\\n');
    }
    const logs = valueAfter('--log-dir');
    if (logs) {
        mkdirSync(logs, { recursive: true });
        writeFileSync(join(logs, 'copilot.log'), JSON.stringify({ name: 'skill', arguments: JSON.stringify({ skill: 'spring-review' }) }) + '\\n');
    }
    console.log(judging ? 'PASS' : 'Remove the redundant @Autowired constructor.');
}
`;

const claudeStub = `
if (args[0] === 'plugin' && args[1] === 'eval') {
    writeFileSync(process.env.CLAUDE_ARGS_CAPTURE, args.join('\\n') + '\\n');
    if (!existsSync(join(args[2], 'evals/spring-review-skill/prompt.md'))) process.exitCode = 9;
} else {
    process.exitCode = 2;
}
`;

test('Claude runner stages shared cases and forwards options to the current CLI', () => {
    const host = fakeHost('claude', claudeStub);
    try {
        const argsPath = join(host.dir, 'args.txt');
        const result = runEval({
            host,
            runnerName: 'run-with-claude.mjs',
            caseName: 'spring-review-skill',
            env: {
                CLAUDE_CLI: host.file,
                CLAUDE_ARGS_CAPTURE: argsPath,
                CLAUDE_EVAL_RESULTS_DIR: join(host.dir, 'results'),
            },
        });
        assert.equal(result.status, 0, outputOf(result));
        const args = readFileSync(argsPath, 'utf8');
        assert.match(args, /plugin\neval/);
        assert.match(args, /--case\nspring-review-skill/);
    } finally {
        rmSync(host.dir, { recursive: true, force: true });
    }
});

test('Copilot runner limits available tools and disables telemetry for the main run and judge', () => {
    const host = fakeHost('copilot', copilotStub);
    try {
        const argsPath = join(host.dir, 'args.jsonl');
        const result = runEval({
            host,
            runnerName: 'run-with-copilot.mjs',
            caseName: 'spring-review-skill',
            env: {
                COPILOT_CLI: host.file,
                COPILOT_ARGS_CAPTURE: argsPath,
            },
        });
        assertRunnerPassed(result);
        const invocations = readFileSync(argsPath, 'utf8').trim().split('\n').map((line) => JSON.parse(line));
        assert.equal(invocations.length, 2, 'expected the main invocation and the LLM judge');
        assert.match(invocations[0].args.join('\n'), /--available-tools=view,glob,grep,skill,spring-tools-mcp\/\*/);
        assert.ok(invocations.some((invocation) => invocation.args.join(' ').includes('You are grading the answer')));
        for (const invocation of invocations) {
            assert.equal(invocation.telemetry, '1');
        }
    } finally {
        rmSync(host.dir, { recursive: true, force: true });
    }
});

test('Copilot runner selects the plugin-qualified reviewer agent', () => {
    const host = fakeHost('copilot', copilotStub);
    try {
        const argsPath = join(host.dir, 'args.jsonl');
        const result = runEval({
            host,
            runnerName: 'run-with-copilot.mjs',
            caseName: 'reviewer-agent-reviews-project',
            env: {
                COPILOT_CLI: host.file,
                COPILOT_ARGS_CAPTURE: argsPath,
            },
        });
        assertRunnerPassed(result);
        const invocations = readFileSync(argsPath, 'utf8').trim().split('\n').map((line) => JSON.parse(line));
        assert.ok(invocations.some((invocation) => invocation.args.includes('--agent') && invocation.args.includes('spring-tools:spring-reviewer')));
    } finally {
        rmSync(host.dir, { recursive: true, force: true });
    }
});

test('Codex runner uses answer evidence instead of synthesizing skill activation', () => {
    const host = fakeHost('codex', codexReviewStub);
    try {
        const configCapture = join(host.dir, 'config.toml');
        const result = runEval({
            host,
            runnerName: 'run-with-codex.mjs',
            caseName: 'spring-review-skill',
            env: { CODEX_CLI: host.file, CODEX_CONFIG_CAPTURE: configCapture },
        });
        assertRunnerPassed(result);
        const config = readFileSync(configCapture, 'utf8');
        assert.match(config, /approval_policy = "never"/);
        assert.match(config, /default_tools_approval_mode = "approve"/);
    } finally {
        rmSync(host.dir, { recursive: true, force: true });
    }
});

test('Codex runner fails a skill-only prompt when observable answer evidence is absent', () => {
    const host = fakeHost('codex', codexEmptyStub);
    try {
        const result = runEval({
            host,
            runnerName: 'run-with-codex.mjs',
            caseName: 'spring-review-skill',
            env: { CODEX_CLI: host.file },
        });
        assert.equal(result.status, 1, outputOf(result));
        assert.match(outputOf(result), /0\/1 cases passed/);
    } finally {
        rmSync(host.dir, { recursive: true, force: true });
    }
});

test('Codex runner grades reviewer answers without inventing agent identity metadata', () => {
    const host = fakeHost('codex', codexCollabStub);
    try {
        const result = runEval({
            host,
            runnerName: 'run-with-codex.mjs',
            caseName: 'reviewer-agent-reviews-project',
            env: { CODEX_CLI: host.file },
        });
        assertRunnerPassed(result);
    } finally {
        rmSync(host.dir, { recursive: true, force: true });
    }
});

test('Codex runner skips create-project routing instead of accepting a refusal as evidence', () => {
    const host = fakeHost('codex', codexUnexpectedExecStub);
    try {
        const result = runEval({
            host,
            runnerName: 'run-with-codex.mjs',
            caseName: 'create-project-routes-to-skill',
            env: { CODEX_CLI: host.file },
        });
        assert.equal(result.status, 0, outputOf(result));
        assert.match(outputOf(result), /SKIP create-project-routes-to-skill/);
        assert.match(outputOf(result), /0\/0 cases passed, 1 skipped/);
    } finally {
        rmSync(host.dir, { recursive: true, force: true });
    }
});

for (const [command, exitCode] of [
    ["printf '%s' explanations/JAVA_AUTOWIRED_CONSTRUCTOR.md", 0],
    ['cat missing/explanations/JAVA_AUTOWIRED_CONSTRUCTOR.md', 1],
]) {
    test(`Codex rejects invalid Read evidence from ${command} (exit ${exitCode})`, () => {
        const host = fakeHost('codex', codexCommandStub(command, exitCode));
        try {
            const result = runEval({
                host,
                runnerName: 'run-with-codex.mjs',
                caseName: 'quickfix-explains-diagnostic-code',
                env: { CODEX_CLI: host.file },
            });
            assert.equal(result.status, 1, outputOf(result));
            assert.match(outputOf(result), /read-the-playbook\.md: Read/);
            assert.match(outputOf(result), /0\/1 cases passed/);
        } finally {
            rmSync(host.dir, { recursive: true, force: true });
        }
    });
}

test('Codex recognizes a genuine file-read command as Read evidence', () => {
    const host = fakeHost('codex', codexCommandStub('cat agent-plugins/spring-tools/explanations/JAVA_AUTOWIRED_CONSTRUCTOR.md'));
    try {
        const result = runEval({
            host,
            runnerName: 'run-with-codex.mjs',
            caseName: 'quickfix-explains-diagnostic-code',
            env: { CODEX_CLI: host.file },
        });
        assertRunnerPassed(result);
    } finally {
        rmSync(host.dir, { recursive: true, force: true });
    }
});

test('OpenCode runner stages deny-by-default permissions and grades its JSON event stream', () => {
    const host = fakeHost('opencode', opencodeStub);
    try {
        const configCapture = join(host.dir, 'opencode-config.json');
        const argsCapture = join(host.dir, 'args.jsonl');
        const skillCapture = join(host.dir, 'architecture-skill.md');
        const result = runEval({
            host,
            runnerName: 'run-with-opencode.mjs',
            caseName: 'spring-review-skill',
            env: {
                OPENCODE_CLI: host.file,
                OPENCODE_CONFIG_CAPTURE: configCapture,
                OPENCODE_ARGS_CAPTURE: argsCapture,
                OPENCODE_SKILL_CAPTURE: skillCapture,
            },
        });
        assertRunnerPassed(result);
        assert.doesNotMatch(readFileSync(skillCapture, 'utf8'), /^allowed-tools:/m, 'OpenCode copies must omit the incompatible field');
        const invocations = readFileSync(argsCapture, 'utf8').trim().split('\n').map((line) => JSON.parse(line));
        const mainRun = invocations.find((entry) => !entry.includes('--version') && !entry.join(' ').includes('You are grading the answer'));
        const mainPrompt = mainRun.join(' ');
        assert.doesNotMatch(mainPrompt, /Call the skill tool with id/);
        assert.ok(mainPrompt.includes('Use the spring-review skill to review the Spring Boot projects in this workspace. Report concrete findings and recommendations.'));
        const config = JSON.parse(readFileSync(configCapture, 'utf8'));
        assert.equal(config.mcp.servers['spring-tools'].codemode, false);
        assert.deepEqual(config.permissions[0], { action: '*', resource: '*', effect: 'deny' });
        assert.ok(config.permissions.some((rule) => rule.action === 'spring-tools_*' && rule.effect === 'allow'));
        assert.ok(config.permissions.some((rule) => rule.action === 'external_directory' && rule.resource.replaceAll('\\', '/').endsWith('/agent-plugins/spring-tools/*')));
        assert.ok(!config.permissions.some((rule) => ['shell', 'edit', 'webfetch', 'websearch'].includes(rule.action) && rule.effect === 'allow'));
    } finally {
        rmSync(host.dir, { recursive: true, force: true });
    }
});
