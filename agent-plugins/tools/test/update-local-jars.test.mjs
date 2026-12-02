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
import { chmodSync, copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

const here = dirname(fileURLToPath(import.meta.url));
const repoRoot = resolve(here, '..', '..', '..');
const script = join(repoRoot, 'agent-plugins', 'update-local-jars.sh');
const installedJar = join('agent-plugins', 'spring-tools', 'language-server', 'spring-boot-language-server-standalone-exec.jar');
const options = process.platform === 'win32' ? { skip: 'The local build helper requires Bash' } : {};

function runWithArtifacts(artifacts) {
    const root = mkdtempSync(join(tmpdir(), 'spring tools jar case '));
    const agentPlugins = join(root, 'agent-plugins');
    const services = join(root, 'headless-services');
    mkdirSync(agentPlugins, { recursive: true });
    mkdirSync(services, { recursive: true });
    copyFileSync(script, join(agentPlugins, 'update-local-jars.sh'));
    writeFileSync(join(services, 'mvnw'), `#!/usr/bin/env node
const fs = require('fs');
const path = require('path');
const target = path.join(process.cwd(), 'spring-boot-language-server-standalone', 'target');
fs.mkdirSync(target, { recursive: true });
for (const name of JSON.parse(process.env.TEST_ARTIFACTS)) {
    fs.writeFileSync(path.join(target, name), name);
}
`);
    chmodSync(join(services, 'mvnw'), 0o755);
    const result = spawnSync('bash', [join(agentPlugins, 'update-local-jars.sh')], {
        cwd: root,
        encoding: 'utf8',
        env: { ...process.env, TEST_ARTIFACTS: JSON.stringify(artifacts) },
    });
    return { root, result, installed: join(root, installedJar) };
}

test('update-local-jars fails clearly when Maven produces no executable JAR', options, () => {
    const { root, result, installed } = runWithArtifacts([]);
    try {
        assert.equal(result.status, 1, result.stderr);
        assert.match(result.stderr, /Could not find the standalone executable JAR/);
        assert.equal(existsSync(installed), false);
    } finally {
        rmSync(root, { recursive: true, force: true });
    }
});

test('update-local-jars copies exactly one executable JAR from a path with spaces', options, () => {
    const { root, result, installed } = runWithArtifacts(['built-standalone-exec.jar']);
    try {
        assert.equal(result.status, 0, result.stderr);
        assert.equal(readFileSync(installed, 'utf8'), 'built-standalone-exec.jar');
    } finally {
        rmSync(root, { recursive: true, force: true });
    }
});

test('update-local-jars rejects multiple executable JARs instead of choosing arbitrarily', options, () => {
    const { root, result, installed } = runWithArtifacts(['old-standalone-exec.jar', 'new-standalone-exec.jar']);
    try {
        assert.equal(result.status, 1, result.stderr);
        assert.match(result.stderr, /Expected exactly one standalone executable JAR, found 2/);
        assert.match(result.stderr, /old-standalone-exec\.jar/);
        assert.match(result.stderr, /new-standalone-exec\.jar/);
        assert.equal(existsSync(installed), false);
    } finally {
        rmSync(root, { recursive: true, force: true });
    }
});
