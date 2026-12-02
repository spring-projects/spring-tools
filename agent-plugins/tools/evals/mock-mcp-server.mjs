#!/usr/bin/env node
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

// Stdio MCP server that replays the recorded responses in evals/mocks instead of starting the
// language server. Claude Code mocks MCP servers itself during `claude plugin eval`; the Copilot,
// Codex and OpenCode runners point their staged host configuration at this script instead.
//
//   EVAL_MOCK_DIRS   os.delimiter separated mock directories, searched in order
//   EVAL_TRACE       file the tool calls are appended to (one JSON object per line)
//   EVAL_INSTRUCTIONS  optional server instructions to report from `initialize`

import { appendFileSync, existsSync, readFileSync } from 'node:fs';
import { delimiter, join } from 'node:path';

const mockDirs = (process.env.EVAL_MOCK_DIRS ?? '').split(delimiter).filter(Boolean);
const tracePath = process.env.EVAL_TRACE;

/** First mock file for `name` in the configured directories, or null. */
function findMock(name) {
    // Tool names become file names below. Refuse arbitrary names so a malformed MCP request
    // cannot make this local replay server read files outside the selected mock directories.
    if (typeof name !== 'string' || !/^[A-Za-z][A-Za-z0-9]*$/.test(name)) {
        return null;
    }
    for (const dir of mockDirs) {
        const file = join(dir, `${name}.md`);
        if (existsSync(file)) {
            return readFileSync(file, 'utf8');
        }
    }
    return null;
}

function findToolInputSchema(name) {
    for (const dir of mockDirs) {
        const file = join(dir, '_tools.json');
        if (!existsSync(file)) continue;
        const tools = JSON.parse(readFileSync(file, 'utf8')).tools;
        const tool = tools.find((entry) => entry.name === name);
        if (tool) return tool.inputSchema ?? null;
    }
    return null;
}

function parseScalar(raw) {
    const value = raw.trim();
    if (value.startsWith('"')) {
        const parsed = JSON.parse(value);
        if (typeof parsed !== 'string') {
            throw new Error(`expected a scalar, found ${value}`);
        }
        return parsed;
    }
    if (value.startsWith("'")) {
        if (value.length < 2 || !value.endsWith("'")) {
            throw new Error(`unterminated quoted scalar ${value}`);
        }
        return value.slice(1, -1).replaceAll("''", "'");
    }
    if (/^(?:null|~)$/i.test(value)) return null;
    if (/^(?:true|false)$/i.test(value)) return value.toLowerCase() === 'true';
    if (/^-?(?:0|[1-9]\d*)(?:\.\d+)?(?:e[+-]?\d+)?$/i.test(value)) return Number(value);
    if (!value) throw new Error('empty expected scalar');
    return value;
}

function parseAllowedValues(raw) {
    const value = raw.trim();
    if (!value.startsWith('[') || !value.endsWith(']')) {
        return null;
    }
    const items = [];
    let current = '';
    let quote;
    for (let i = 1; i < value.length - 1; i++) {
        const character = value[i];
        if (quote) {
            current += character;
            if (character === '\\' && quote === '"' && i + 1 < value.length - 1) {
                current += value[++i];
            } else if (character === quote) {
                quote = undefined;
            }
        } else if (character === '"' || character === "'") {
            quote = character;
            current += character;
        } else if (character === ',') {
            items.push(parseScalar(current));
            current = '';
        } else {
            current += character;
        }
    }
    if (quote) {
        throw new Error(`unterminated quote in allowed array ${value}`);
    }
    if (current.trim() || items.length) {
        items.push(parseScalar(current));
    }
    return items;
}

/** Parse the small YAML subset emitted by record-mocks.mjs for argument constraints. */
function parseRecordedMock(text) {
    const frontMatter = text.match(/^---\r?\n([\s\S]*?)\r?\n---\r?\n/);
    if (!frontMatter) {
        return { body: text, expectations: null };
    }
    const lines = frontMatter[1].split(/\r?\n/);
    const expectIndex = lines.findIndex((line) => /^expect:\s*$/.test(line));
    const expectations = expectIndex === -1 ? null : {};
    if (expectations) {
        for (let i = expectIndex + 1; i < lines.length; i++) {
            const line = lines[i];
            if (!line.trim() || /^\s*#/.test(line)) continue;
            const entry = line.match(/^\s+([A-Za-z_][\w-]*):\s*(.*?)\s*$/);
            if (!entry) throw new Error(`invalid expect entry '${line}'`);
            const [, key, raw] = entry;
            expectations[key] = raw === 'string'
                ? { wildcard: true }
                : { values: parseAllowedValues(raw) ?? [parseScalar(raw)] };
        }
    }
    return { body: text.slice(frontMatter[0].length), expectations };
}

function formatExpectation(constraint) {
    return constraint.wildcard ? 'any string' : constraint.values.map((value) => JSON.stringify(value)).join(' or ');
}

function argumentMismatch(expectations, args, inputSchema) {
    if (inputSchema?.type === 'object' && (!args || typeof args !== 'object' || Array.isArray(args))) {
        return 'expected an argument object';
    }
    if (inputSchema?.additionalProperties === false && args && typeof args === 'object' && !Array.isArray(args)) {
        const properties = inputSchema.properties ?? {};
        const unexpected = Object.keys(args).find((key) => !Object.hasOwn(properties, key));
        if (unexpected) return `unexpected argument '${unexpected}'`;
    }
    if (!expectations) return null;
    if (!args || typeof args !== 'object' || Array.isArray(args)) {
        return 'expected an argument object';
    }
    for (const [key, constraint] of Object.entries(expectations)) {
        if (!Object.hasOwn(args, key)) {
            return `missing argument '${key}' (expected ${formatExpectation(constraint)})`;
        }
        const actual = args[key];
        if (constraint.wildcard && typeof actual !== 'string') {
            return `argument '${key}' expected any string, received ${JSON.stringify(actual)}`;
        }
        if (!constraint.wildcard && !constraint.values.some((expected) => Object.is(expected, actual))) {
            return `argument '${key}' expected ${formatExpectation(constraint)}, received ${JSON.stringify(actual)}`;
        }
    }
    return null;
}

function send(message) {
    process.stdout.write(`${JSON.stringify(message)}\n`);
}

function trace(entry) {
    if (tracePath) {
        appendFileSync(tracePath, `${JSON.stringify(entry)}\n`);
    }
}

function handle(request) {
    const { id, method, params } = request;
    if (method === 'initialize') {
        return {
            protocolVersion: params?.protocolVersion ?? '2024-11-05',
            capabilities: { tools: { listChanged: false } },
            serverInfo: { name: 'spring-tools-mcp', version: '0.0.0-eval' },
            ...(process.env.EVAL_INSTRUCTIONS ? { instructions: process.env.EVAL_INSTRUCTIONS } : {}),
        };
    }
    if (method === 'ping') {
        return {};
    }
    if (method === 'tools/list') {
        for (const dir of mockDirs) {
            const file = join(dir, '_tools.json');
            if (existsSync(file)) {
                return JSON.parse(readFileSync(file, 'utf8'));
            }
        }
        throw new Error(`no recorded tools/list (_tools.json) in ${mockDirs.join(delimiter)}`);
    }
    if (method === 'tools/call') {
        const name = params?.name;
        trace({ tool: name, input: JSON.stringify(params?.arguments ?? {}) });
        if (typeof name !== 'string' || !/^[A-Za-z][A-Za-z0-9]*$/.test(name)) {
            return { isError: true, content: [{ type: 'text', text: 'invalid tool name' }] };
        }
        const mock = findMock(name);
        if (mock === null) {
            return { isError: true, content: [{ type: 'text', text: `no recorded response for ${name}` }] };
        }
        const recorded = parseRecordedMock(mock);
        const mismatch = argumentMismatch(recorded.expectations, params?.arguments ?? {}, findToolInputSchema(name));
        if (mismatch) {
            return { isError: true, content: [{ type: 'text', text: `${name} argument mismatch: ${mismatch}` }] };
        }
        return { content: [{ type: 'text', text: recorded.body.trim() }] };
    }
    if (method?.startsWith('notifications/')) {
        return null;
    }
    const error = new Error(`unsupported method ${method}`);
    error.code = -32601;
    throw error;
}

let buffer = '';
process.stdin.setEncoding('utf8');
process.stdin.on('data', (chunk) => {
    buffer += chunk;
    let newline;
    while ((newline = buffer.indexOf('\n')) !== -1) {
        const line = buffer.slice(0, newline).trim();
        buffer = buffer.slice(newline + 1);
        if (!line) {
            continue;
        }
        let request;
        try {
            request = JSON.parse(line);
        } catch {
            continue;
        }
        try {
            const result = handle(request);
            if (request.id !== undefined && result !== null) {
                send({ jsonrpc: '2.0', id: request.id, result });
            }
        } catch (error) {
            if (request.id !== undefined) {
                send({ jsonrpc: '2.0', id: request.id, error: { code: error.code ?? -32603, message: error.message } });
            }
        }
    }
});
