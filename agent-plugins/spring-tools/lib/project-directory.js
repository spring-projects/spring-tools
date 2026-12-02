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
// @ts-check
'use strict';

const fs = require('fs');
const os = require('os');
const path = require('path');
const { resolveDataDir } = require('./data-directory');

const PLUGIN_ROOT = path.resolve(__dirname, '..');

/** @param {string} dir */
function isDirectory(dir) {
    try {
        return fs.statSync(dir).isDirectory();
    } catch {
        return false;
    }
}

/**
 * An absolute, existing directory that is not the plugin's own root (which is never a workspace).
 * @param {string | null | undefined} dir
 * @param {string} pluginRoot
 * @returns {dir is string}
 */
function usableProjectDir(dir, pluginRoot) {
    return !!dir && path.isAbsolute(dir) && path.resolve(dir) !== path.resolve(pluginRoot) && isDirectory(dir);
}

/** @param {string} remainder */
function validQuotedScalarRemainder(remainder) {
    const lineEnd = remainder.endsWith('\r') ? remainder.slice(0, -1) : remainder;
    return /^[ \t]*$/.test(lineEnd) || /^[ \t]+#.*$/.test(lineEnd);
}

/**
 * Decode the double-quoted YAML escapes that can occur in a workspace path. This is deliberately
 * a scalar decoder, not a general-purpose YAML parser.
 * @param {string} value
 * @returns {string | null}
 */
function decodeDoubleQuotedScalar(value) {
    let decoded = '';
    for (let index = 1; index < value.length; index++) {
        const char = value[index];
        if (char === '"') {
            return validQuotedScalarRemainder(value.slice(index + 1)) ? decoded : null;
        }
        if (char !== '\\') {
            decoded += char;
            continue;
        }
        if (++index >= value.length) {
            return null;
        }
        const escape = value[index];
        switch (escape) {
            case '0': decoded += '\0'; break;
            case 'a': decoded += '\x07'; break;
            case 'b': decoded += '\b'; break;
            case 't': case '\t': decoded += '\t'; break;
            case 'n': decoded += '\n'; break;
            case 'v': decoded += '\v'; break;
            case 'f': decoded += '\f'; break;
            case 'r': decoded += '\r'; break;
            case 'e': decoded += '\x1b'; break;
            case ' ': decoded += ' '; break;
            case '"': decoded += '"'; break;
            case '/': decoded += '/'; break;
            case '\\': decoded += '\\'; break;
            case 'N': decoded += '\u0085'; break;
            case '_': decoded += '\u00a0'; break;
            case 'L': decoded += '\u2028'; break;
            case 'P': decoded += '\u2029'; break;
            case 'x': case 'u': case 'U': {
                const digits = escape === 'x' ? 2 : escape === 'u' ? 4 : 8;
                const hex = value.slice(index + 1, index + 1 + digits);
                if (!new RegExp(`^[0-9A-Fa-f]{${digits}}$`).test(hex)) {
                    return null;
                }
                const codePoint = Number.parseInt(hex, 16);
                if (codePoint > 0x10ffff) {
                    return null;
                }
                decoded += String.fromCodePoint(codePoint);
                index += digits;
                break;
            }
            default:
                return null;
        }
    }
    return null;
}

/**
 * @param {string} value
 * @returns {string | null}
 */
function decodeSingleQuotedScalar(value) {
    let decoded = '';
    for (let index = 1; index < value.length; index++) {
        if (value[index] !== "'") {
            decoded += value[index];
            continue;
        }
        if (value[index + 1] === "'") {
            decoded += "'";
            index++;
            continue;
        }
        return validQuotedScalarRemainder(value.slice(index + 1)) ? decoded : null;
    }
    return null;
}

/**
 * @param {string} value
 * @returns {string | null}
 */
function decodeCwdScalar(value) {
    if (value.startsWith("'")) {
        return decodeSingleQuotedScalar(value);
    }
    if (value.startsWith('"')) {
        return decodeDoubleQuotedScalar(value);
    }
    const line = value.endsWith('\r') ? value.slice(0, -1) : value;
    let comment = line.length;
    for (let index = 0; index < line.length; index++) {
        if (line[index] === '#' && (index === 0 || /[ \t]/.test(line[index - 1]))) {
            comment = index;
            break;
        }
    }
    return line.slice(0, comment).trim() || null;
}

/**
 * GitHub Copilot CLI starts plugin MCP servers with the plugin root as working directory and passes
 * no workspace path, but it records the session's directory before starting them.
 * @param {NodeJS.ProcessEnv} env
 * @param {string} home
 */
function copilotWorkspaceDir(env, home) {
    const session = env.COPILOT_AGENT_SESSION_ID;
    // A session id is a single path segment; anything else would escape the session-state directory.
    if (!session || !/^[\w.-]+$/.test(session) || session === '.' || session === '..') {
        return null;
    }
    try {
        const state = fs.readFileSync(path.join(home, '.copilot', 'session-state', session, 'workspace.yaml'), 'utf8');
        const scalar = /^cwd:[ \t]*(.*)$/m.exec(state)?.[1];
        return scalar === undefined ? null : decodeCwdScalar(scalar);
    } catch {
        return null;
    }
}

/**
 * Workspace the language server should index. Claude Code exports CLAUDE_PROJECT_DIR; Copilot CLI
 * runs it in the plugin directory, so the workspace has to be recovered from session state. Other
 * plugin hosts may also change the MCP process cwd, so prefer the inherited PWD to that fallback.
 * @param {{env?: NodeJS.ProcessEnv, cwd?: string, pluginRoot?: string, home?: string}} [options]
 * @returns {{dir: string, source: string, detected: boolean}}
 */
function resolveProjectDir({ env = process.env, cwd = process.cwd(), pluginRoot = PLUGIN_ROOT, home = os.homedir() } = {}) {
    const override = env.SPRING_TOOLS_PROJECT_DIR;
    if (override) {
        const dir = path.resolve(cwd, override);
        if (!isDirectory(dir)) {
            throw new Error(`SPRING_TOOLS_PROJECT_DIR is not an existing directory: ${dir}`);
        }
        return { dir, source: 'SPRING_TOOLS_PROJECT_DIR', detected: true };
    }
    const candidates = [
        { dir: env.CLAUDE_PROJECT_DIR, source: 'CLAUDE_PROJECT_DIR' },
        { dir: copilotWorkspaceDir(env, home), source: 'Copilot session state' },
        { dir: env.PWD, source: 'PWD' },
        { dir: cwd, source: 'working directory' },
    ];
    for (const candidate of candidates) {
        if (usableProjectDir(candidate.dir, pluginRoot)) {
            return { dir: path.resolve(candidate.dir), source: candidate.source, detected: true };
        }
    }
    return { dir: path.resolve(cwd), source: 'working directory', detected: false };
}

module.exports = { resolveDataDir, resolveProjectDir };
