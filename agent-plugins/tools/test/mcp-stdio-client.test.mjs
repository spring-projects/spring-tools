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
import { EventEmitter } from 'node:events';
import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { PassThrough } from 'node:stream';
import { afterEach, test } from 'node:test';
import { startMcpStdioClient } from '../lib/mcp-stdio-client.mjs';

const clients = [];
const roots = [];

afterEach(async () => {
    await Promise.all(clients.splice(0).map((client) => client.close({ timeoutMs: 1000, forceTimeoutMs: 1000 })));
    for (const root of roots.splice(0)) {
        rmSync(root, { recursive: true, force: true });
    }
});

function startFakeClient() {
    const root = mkdtempSync(join(tmpdir(), 'spring-tools-mcp-client-'));
    const pluginDir = join(root, 'plugin');
    const workspace = join(root, 'workspace');
    const dataDir = join(root, 'data');
    mkdirSync(pluginDir, { recursive: true });
    mkdirSync(workspace, { recursive: true });
    mkdirSync(dataDir, { recursive: true });
    writeFileSync(join(pluginDir, 'launcher.js'), `
        const { createInterface } = require('node:readline');
        console.error('fake launcher ready');
        console.log('non-JSON output');
        createInterface({ input: process.stdin }).on('line', (line) => {
            const message = JSON.parse(line);
            if (message.method === 'notifications/initialized') return;
            const result = message.method === 'tools/call'
                ? { content: [{ type: 'text', text: 'called ' + message.params.name }] }
                : { serverInfo: { name: 'fake' }, jarPath: process.env.SPRING_TOOLS_LS_JAR };
            process.stdout.write(JSON.stringify({ jsonrpc: '2.0', id: message.id, result }) + '\\n');
        });
    `);
    const client = startMcpStdioClient({ pluginDir, workspace, dataDir, jarPath: join(root, 'selected.jar') });
    clients.push(client);
    roots.push(root);
    return client;
}

function fakeTimers() {
    let nextId = 1;
    const timers = new Map();
    return {
        setTimeout(callback, timeoutMs) {
            const id = nextId++;
            timers.set(id, { callback, timeoutMs });
            return id;
        },
        clearTimeout(id) {
            timers.delete(id);
        },
        fireNext() {
            const next = timers.entries().next().value;
            assert.ok(next, 'a timer is scheduled');
            const [id, timer] = next;
            timers.delete(id);
            timer.callback();
            return timer.timeoutMs;
        },
        get size() {
            return timers.size;
        },
    };
}

function startSimulatedClient(platform = 'linux') {
    const timers = fakeTimers();
    const child = new EventEmitter();
    const calls = { spawn: [], kill: [], execFile: [], childSignals: [] };
    Object.assign(child, {
        pid: 4321,
        exitCode: null,
        signalCode: null,
        killed: false,
        stdin: new PassThrough(),
        stdout: new PassThrough(),
        stderr: new PassThrough(),
        kill(signal = 'SIGTERM') {
            calls.childSignals.push(signal);
            child.killed = true;
            return true;
        },
    });
    const writes = [];
    child.stdin.on('data', (chunk) => writes.push(String(chunk)));
    let execFileImplementation = async () => {};
    const runtime = {
        platform,
        spawn(...args) {
            calls.spawn.push(args);
            return child;
        },
        kill(...args) {
            calls.kill.push(args);
        },
        async execFile(...args) {
            calls.execFile.push(args);
            return execFileImplementation(...args);
        },
        setTimeout: timers.setTimeout,
        clearTimeout: timers.clearTimeout,
    };
    const client = startMcpStdioClient({ pluginDir: '/plugin', workspace: '/workspace', dataDir: '/data', jarPath: '/selected.jar', runtime });
    return {
        client,
        child,
        calls,
        timers,
        writes,
        setExecFileImplementation(implementation) {
            execFileImplementation = implementation;
        },
        emitExit(code = 0, signal = null) {
            child.exitCode = code;
            child.signalCode = signal;
            child.emit('exit', code, signal);
        },
        respond(message) {
            child.stdout.write(`${JSON.stringify({ jsonrpc: '2.0', ...message })}\n`);
        },
    };
}

function flushPromises() {
    return new Promise((resolvePromise) => setImmediate(resolvePromise));
}

test('MCP stdio client exchanges requests and tool calls while preserving transport diagnostics', async () => {
    const client = startFakeClient();
    const initialized = await client.request('initialize', {});
    assert.equal(initialized.result.serverInfo.name, 'fake');
    assert.equal(initialized.result.jarPath, join(roots.at(-1), 'selected.jar'));
    client.notify('notifications/initialized', {});
    const called = await client.call('getProjectList');
    assert.equal(called.text, 'called getProjectList');
    assert.deepEqual(client.strayStdout, ['non-JSON output']);
    assert.match(client.stderr, /fake launcher ready/);
});

test('MCP stdio client rejects JSON-RPC response errors and settles the request', async () => {
    const fake = startSimulatedClient();
    const response = fake.client.request('initialize', {});
    fake.respond({ id: 1, error: { code: -32601, message: 'method not found' } });
    await assert.rejects(response, /initialize request failed: method not found/);
    assert.equal(fake.timers.size, 0);

    fake.respond({ id: 1, result: { late: true } });
    const next = fake.client.request('tools/list', {});
    fake.respond({ id: 2, result: { tools: [] } });
    assert.deepEqual((await next).result.tools, []);
});

test('MCP stdio client rejects pending requests when the launcher exits early', async () => {
    const fake = startSimulatedClient();
    const response = fake.client.request('initialize', {});
    fake.emitExit(17);
    await assert.rejects(response, /MCP launcher exited with code 17/);
    assert.equal(await fake.client.childExited, 17);
    assert.equal(fake.timers.size, 0);
});

test('MCP stdio client rejects pending requests on a launcher error', async () => {
    const fake = startSimulatedClient();
    const response = fake.client.request('initialize', {});
    fake.child.emit('error', new Error('spawn failed'));
    await assert.rejects(response, /MCP launcher failed: spawn failed/);
    assert.equal(fake.timers.size, 0);
});

test('MCP stdio client rejects post-exit requests and notifications without writing', async () => {
    const fake = startSimulatedClient();
    fake.emitExit(0);
    await fake.client.childExited;
    await assert.rejects(fake.client.request('initialize', {}), /MCP launcher exited with code 0/);
    assert.throws(() => fake.client.notify('notifications/initialized', {}), /MCP launcher exited with code 0/);
    assert.deepEqual(fake.writes, []);
});

test('MCP stdio client deletes timed out requests, clears timers, and ignores late responses', async () => {
    const fake = startSimulatedClient();
    const response = fake.client.request('hang', {}, 25);
    assert.equal(fake.timers.fireNext(), 25);
    await assert.rejects(response, /timeout waiting for hang \(id 1\)/);
    assert.equal(fake.timers.size, 0);

    fake.respond({ id: 1, result: { late: true } });
    const next = fake.client.request('initialize', {});
    fake.respond({ id: 2, result: { serverInfo: { name: 'fake' }, jarPath: process.env.SPRING_TOOLS_LS_JAR } });
    assert.equal((await next).result.serverInfo.name, 'fake');
});

test('MCP stdio client handles stdin EPIPE without an uncaught error', async () => {
    const fake = startSimulatedClient();
    const response = fake.client.request('initialize', {});
    const epipe = Object.assign(new Error('write EPIPE'), { code: 'EPIPE' });
    fake.child.stdin.emit('error', epipe);
    await assert.rejects(response, /MCP launcher stdin write failed: write EPIPE/);
    assert.equal(fake.timers.size, 0);

    fake.respond({ id: 1, result: { late: true } });
    await assert.rejects(fake.client.request('tools/list', {}), /stdin write failed: write EPIPE/);
    assert.throws(() => fake.client.notify('notifications/initialized', {}), /stdin write failed: write EPIPE/);
});

test('MCP stdio client rejects all pending requests when a stdin write throws', async () => {
    const fake = startSimulatedClient();
    const first = fake.client.request('initialize', {});
    fake.child.stdin.write = () => {
        throw Object.assign(new Error('write EPIPE'), { code: 'EPIPE' });
    };
    const second = fake.client.request('tools/list', {});
    await assert.rejects(Promise.all([first, second]), /MCP launcher stdin write failed: write EPIPE/);
    assert.equal(fake.timers.size, 0);
    assert.equal(fake.writes.length, 1);
});

test('MCP stdio client close awaits graceful launcher exit and clears its timer', async () => {
    const fake = startSimulatedClient();
    let closed = false;
    const closing = fake.client.close({ timeoutMs: 100, forceTimeoutMs: 50 }).then(() => { closed = true; });
    assert.deepEqual(fake.calls.childSignals, ['SIGTERM']);
    await flushPromises();
    assert.equal(closed, false);

    fake.emitExit(0);
    await closing;
    assert.equal(fake.timers.size, 0);
    assert.deepEqual(fake.calls.kill, []);
});

test('MCP stdio client POSIX close timeout kills only the launcher process group and awaits exit', async () => {
    const fake = startSimulatedClient('linux');
    assert.equal(fake.calls.spawn[0][2].detached, true);
    let closed = false;
    const closing = fake.client.close({ timeoutMs: 100, forceTimeoutMs: 50 }).then(() => { closed = true; });
    assert.equal(fake.timers.fireNext(), 100);
    await flushPromises();
    assert.deepEqual(fake.calls.kill, [[-fake.child.pid, 'SIGKILL']]);
    assert.equal(fake.timers.size, 1);
    await flushPromises();
    assert.equal(closed, false);

    fake.emitExit(null, 'SIGKILL');
    await closing;
    assert.equal(fake.timers.size, 0);
    assert.deepEqual(fake.calls.execFile, []);
});

test('MCP stdio client simulated Windows close cleans the process tree without signal forwarding', async () => {
    const fake = startSimulatedClient('win32');
    const closing = fake.client.close({ timeoutMs: 100, forceTimeoutMs: 50 });
    await flushPromises();
    assert.deepEqual(fake.calls.execFile, [[
        'taskkill',
        ['/pid', String(fake.child.pid), '/T'],
        { windowsHide: true, timeout: 100 },
    ]]);
    assert.deepEqual(fake.calls.childSignals, [], 'Windows cleanup must not rely on launcher signal forwarding');

    fake.emitExit(0);
    await closing;
    assert.equal(fake.timers.size, 0);
    assert.equal(fake.calls.execFile.length, 1, 'graceful tree cleanup must not need the forced fallback');
    assert.deepEqual(fake.calls.kill, []);
});

test('MCP stdio client simulated Windows close timeout forces taskkill tree cleanup and awaits exit', async () => {
    const fake = startSimulatedClient('win32');
    assert.equal(fake.calls.spawn[0][2].detached, false);
    let closed = false;
    const closing = fake.client.close({ timeoutMs: 100, forceTimeoutMs: 50 }).then(() => { closed = true; });
    await flushPromises();
    assert.equal(fake.timers.fireNext(), 100);
    await flushPromises();
    assert.deepEqual(fake.calls.execFile, [
        ['taskkill', ['/pid', String(fake.child.pid), '/T'], { windowsHide: true, timeout: 100 }],
        ['taskkill', ['/pid', String(fake.child.pid), '/T', '/F'], { windowsHide: true, timeout: 50 }],
    ]);
    await flushPromises();
    assert.equal(closed, false);

    fake.emitExit(null, 'SIGKILL');
    await closing;
    assert.equal(fake.timers.size, 0);
    assert.deepEqual(fake.calls.kill, []);
});

test('MCP stdio client initial Windows taskkill rejection still reaches forced cleanup', async () => {
    const fake = startSimulatedClient('win32');
    let attempts = 0;
    fake.setExecFileImplementation(async () => {
        attempts++;
        if (attempts === 1) throw Object.assign(new Error('taskkill timed out'), { code: 'ETIMEDOUT' });
    });
    const closing = fake.client.close({ timeoutMs: 100, forceTimeoutMs: 50 });
    await flushPromises();
    assert.deepEqual(fake.calls.execFile.map(([command, args]) => [command, args]), [
        ['taskkill', ['/pid', String(fake.child.pid), '/T']],
        ['taskkill', ['/pid', String(fake.child.pid), '/T', '/F']],
    ]);

    fake.emitExit(null, 'SIGKILL');
    await closing;
    assert.equal(fake.timers.size, 0);
});

test('MCP stdio client pending initial Windows taskkill cannot block forced cleanup', async () => {
    const fake = startSimulatedClient('win32');
    let attempts = 0;
    fake.setExecFileImplementation(async () => {
        attempts++;
        if (attempts === 1) return new Promise(() => {});
    });
    const closing = fake.client.close({ timeoutMs: 100, forceTimeoutMs: 50 });
    await flushPromises();
    assert.equal(fake.timers.size, 1, 'the child-exit wait must start with the initial taskkill');
    assert.equal(fake.timers.fireNext(), 100);
    await flushPromises();
    assert.equal(fake.calls.execFile.length, 2, 'a pending initial attempt must not suppress /T /F');

    fake.emitExit(null, 'SIGKILL');
    await closing;
    assert.equal(fake.timers.size, 0);
});

test('MCP stdio client early launcher exit with pending initial taskkill still reaches forced cleanup', async () => {
    const fake = startSimulatedClient('win32');
    let attempts = 0;
    fake.setExecFileImplementation(async () => {
        attempts++;
        if (attempts === 1) return new Promise(() => {});
    });
    const closing = fake.client.close({ timeoutMs: 100, forceTimeoutMs: 50 });
    await flushPromises();
    fake.emitExit(0);
    await flushPromises();
    assert.equal(fake.calls.execFile.length, 1);
    assert.equal(fake.timers.fireNext(), 100);
    await flushPromises();
    assert.deepEqual(fake.calls.execFile.map(([command, args]) => [command, args]), [
        ['taskkill', ['/pid', String(fake.child.pid), '/T']],
        ['taskkill', ['/pid', String(fake.child.pid), '/T', '/F']],
    ]);
    await closing;
    assert.equal(fake.timers.size, 0);
});

test('MCP stdio client pending forced Windows taskkill still settles at the forced deadline', async () => {
    const fake = startSimulatedClient('win32');
    let attempts = 0;
    fake.setExecFileImplementation(async () => {
        attempts++;
        if (attempts === 2) return new Promise(() => {});
    });
    const closing = fake.client.close({ timeoutMs: 100, forceTimeoutMs: 50 });
    await flushPromises();
    assert.equal(fake.timers.fireNext(), 100);
    await flushPromises();
    assert.equal(fake.calls.execFile.length, 2);
    assert.equal(fake.timers.size, 1, 'the forced exit wait must start with /T /F');
    assert.equal(fake.timers.fireNext(), 50);
    await assert.rejects(closing, /timeout waiting for MCP launcher 4321 to exit after forced cleanup/);
    assert.equal(fake.timers.size, 0);
});

test('MCP stdio client close remains bounded when forced cleanup does not produce an exit', async () => {
    const fake = startSimulatedClient('win32');
    const closing = fake.client.close({ timeoutMs: 100, forceTimeoutMs: 50 });
    await flushPromises();
    assert.equal(fake.timers.fireNext(), 100);
    await flushPromises();
    assert.equal(fake.calls.execFile.length, 2);
    assert.equal(fake.timers.fireNext(), 50);
    await assert.rejects(closing, /timeout waiting for MCP launcher 4321 to exit after forced cleanup/);
    assert.equal(fake.timers.size, 0);
});

test('Windows cleanup reports a forced taskkill failure after launcher exit', async () => {
    const fake = startSimulatedClient('win32');
    let failForced;
    fake.setExecFileImplementation((command, args) => {
        if (args.includes('/F')) return new Promise((resolve, reject) => { failForced = reject; });
    });
    const closing = fake.client.close({ timeoutMs: 100, forceTimeoutMs: 50 });
    fake.timers.fireNext();
    await flushPromises();
    fake.emitExit(0);
    await flushPromises();
    failForced(new Error('tree cleanup failed'));
    await assert.rejects(closing, /tree cleanup failed/);
    assert.equal(fake.timers.size, 0);
});
