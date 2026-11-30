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

import { execFile, spawn } from 'node:child_process';
import { join, resolve } from 'node:path';
import { createInterface } from 'node:readline';

const DEFAULT_CLOSE_TIMEOUT_MS = 10000;
const DEFAULT_FORCE_TIMEOUT_MS = 5000;

function executeFile(file, args, options) {
    return new Promise((resolvePromise, reject) => {
        execFile(file, args, options, (error) => error ? reject(error) : resolvePromise());
    });
}

function errorMessage(error) {
    return error instanceof Error ? error.message : String(error);
}

function hasExited(child) {
    return child.exitCode !== null || child.signalCode !== null;
}

/** Starts launcher.js and provides its newline-delimited JSON-RPC stdio interface. */
export function startMcpStdioClient({ pluginDir, workspace, dataDir, jarPath, inheritStderr = false, runtime = {} }) {
    const processes = {
        spawn,
        platform: process.platform,
        kill: (pid, signal) => process.kill(pid, signal),
        execFile: executeFile,
        setTimeout,
        clearTimeout,
        ...runtime,
    };
    const child = processes.spawn(process.execPath, [join(pluginDir, 'launcher.js')], {
        env: {
            ...process.env,
            SPRING_TOOLS_LS_JAR: resolve(jarPath),
            SPRING_TOOLS_PROJECT_DIR: workspace,
            SPRING_TOOLS_DATA_DIR: dataDir,
            CLAUDE_PROJECT_DIR: workspace,
            CLAUDE_PLUGIN_DATA: dataDir,
            CLAUDE_PLUGIN_ROOT: pluginDir,
        },
        stdio: ['pipe', 'pipe', inheritStderr ? 'inherit' : 'pipe'],
        // A private POSIX process group lets forced cleanup target only this launcher and its descendants.
        detached: processes.platform !== 'win32',
    });
    let resolveChildExited;
    const childExited = new Promise((resolvePromise) => { resolveChildExited = resolvePromise; });
    const pending = new Map();
    const strayStdout = [];
    let nextId = 1;
    let stderr = '';
    let terminalError;
    let closePromise;

    function settleRequest(id, outcome) {
        const entry = pending.get(id);
        if (!entry) return;
        pending.delete(id);
        processes.clearTimeout(entry.timer);
        if (outcome.error) {
            entry.reject(outcome.error);
        } else {
            entry.resolve(outcome.message);
        }
    }

    function rejectPending(error) {
        terminalError ??= error;
        for (const id of [...pending.keys()]) {
            settleRequest(id, { error: terminalError });
        }
    }

    function transportFailure(prefix, cause) {
        return new Error(`${prefix}: ${errorMessage(cause)}`, { cause });
    }

    function responseError(method, error) {
        const detail = error && typeof error === 'object' && 'message' in error
            ? error.message
            : JSON.stringify(error);
        return new Error(`${method} request failed: ${detail}`);
    }

    function writeMessage(message) {
        if (terminalError) throw terminalError;
        try {
            child.stdin.write(`${JSON.stringify(message)}\n`, (error) => {
                if (error) rejectPending(transportFailure('MCP launcher stdin write failed', error));
            });
        } catch (error) {
            const failure = transportFailure('MCP launcher stdin write failed', error);
            rejectPending(failure);
            throw failure;
        }
    }

    if (!inheritStderr) {
        child.stderr.on('data', (chunk) => { stderr += chunk; });
    }
    child.stdin.on('error', (error) => {
        rejectPending(transportFailure('MCP launcher stdin write failed', error));
    });
    child.on('error', (error) => {
        rejectPending(transportFailure('MCP launcher failed', error));
    });
    child.once('exit', (code, signal) => {
        const status = signal ? `signal ${signal}` : `code ${code}`;
        rejectPending(new Error(`MCP launcher exited with ${status}`));
        resolveChildExited(code);
    });
    createInterface({ input: child.stdout }).on('line', (line) => {
        if (!line.trim()) return;
        let message;
        try {
            message = JSON.parse(line);
        } catch {
            strayStdout.push(line);
            return;
        }
        if (!message || typeof message !== 'object' || message.id === undefined || !pending.has(message.id)) return;
        const entry = pending.get(message.id);
        if (message.error !== undefined) {
            settleRequest(message.id, { error: responseError(entry.method, message.error) });
        } else {
            settleRequest(message.id, { message });
        }
    });

    function request(method, params, timeoutMs = 120000) {
        const id = nextId++;
        if (terminalError) return Promise.reject(terminalError);
        return new Promise((resolvePromise, reject) => {
            const timer = processes.setTimeout(() => {
                settleRequest(id, { error: new Error(`timeout waiting for ${method} (id ${id})`) });
            }, timeoutMs);
            pending.set(id, { method, timer, resolve: resolvePromise, reject });
            writeMessage({ jsonrpc: '2.0', id, method, params });
        });
    }

    function notify(method, params) {
        writeMessage({ jsonrpc: '2.0', method, params });
    }

    async function call(name, toolArgs = {}) {
        const response = await request('tools/call', { name, arguments: toolArgs });
        return {
            response,
            text: (response.result?.content ?? []).map((content) => content.text ?? JSON.stringify(content)).join('\n'),
        };
    }

    async function waitForCleanup(cleanup, timeoutMs) {
        let timer;
        const deadline = new Promise((resolvePromise) => {
            timer = processes.setTimeout(() => resolvePromise(false), timeoutMs);
        });
        try {
            const finished = Promise.all([cleanup, childExited]).then(() => true);
            return await Promise.race([finished, deadline]);
        } finally {
            processes.clearTimeout(timer);
        }
    }

    async function terminateProcessTree(timeoutMs, force = true) {
        if (!Number.isInteger(child.pid)) return;
        if (processes.platform === 'win32') {
            const args = ['/pid', String(child.pid), '/T'];
            if (force) args.push('/F');
            await processes.execFile('taskkill', args, {
                windowsHide: true,
                timeout: timeoutMs,
            });
            return;
        }
        try {
            processes.kill(-child.pid, 'SIGKILL');
        } catch (error) {
            if (error.code !== 'ESRCH') throw error;
            if (!hasExited(child)) child.kill('SIGKILL');
        }
    }

    async function closeClient({ timeoutMs = DEFAULT_CLOSE_TIMEOUT_MS, forceTimeoutMs = DEFAULT_FORCE_TIMEOUT_MS } = {}) {
        rejectPending(new Error('MCP client closed'));
        if (!Number.isInteger(child.pid)) return;
        if (hasExited(child)) {
            await childExited;
            return;
        }
        let initialCleanupError;
        try {
            const cleanup = processes.platform === 'win32'
                ? terminateProcessTree(timeoutMs, false)
                : child.kill('SIGTERM');
            if (await waitForCleanup(cleanup, timeoutMs)) return;
        } catch (error) {
            initialCleanupError = error;
        }
        if (await waitForCleanup(terminateProcessTree(forceTimeoutMs), forceTimeoutMs)) return;
        throw new Error(`timeout waiting for MCP launcher ${child.pid} to exit after forced cleanup`, { cause: initialCleanupError });
    }

    function close(options) {
        closePromise ??= closeClient(options);
        return closePromise;
    }

    return {
        child,
        childExited,
        request,
        notify,
        call,
        close,
        strayStdout,
        get stderr() { return stderr; },
    };
}
