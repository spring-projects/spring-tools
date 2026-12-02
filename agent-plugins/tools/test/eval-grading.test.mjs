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
import { test } from 'node:test';

import { combineToolTraces, countToolMatches, normalizeOpenCodeMcpTool, toolGradePasses } from '../lib/eval-grading.mjs';

test('MCP calls from Copilot logs are not counted twice when the mock server traced them', () => {
    const trace = combineToolTraces(
        [
            { tool: 'spring-tools-mcp-getProjectList', input: '{"page":1}' },
            { tool: 'view', input: '{"file_path":"README.md"}' },
        ],
        [{ tool: 'getProjectList', input: '{"page":1}' }],
        new Set(['getProjectList']),
    );

    assert.equal(countToolMatches({
        tool: 'mcp__plugin_spring-tools_spring-tools-mcp__getProjectList',
    }, trace), 1);
    assert.equal(trace.filter((entry) => entry.tool === 'view').length, 1);
});

test('OpenCode V2 MCP names preserve hyphens and normalize to shared tool names', () => {
    const tools = new Set(['getProjectList', 'getJavaVersion']);
    assert.equal(normalizeOpenCodeMcpTool('spring-tools_getProjectList', tools), 'getProjectList');
    assert.equal(normalizeOpenCodeMcpTool('spring-tools_getJavaVersion', tools), 'getJavaVersion');
    assert.equal(normalizeOpenCodeMcpTool('spring_tools_getProjectList', tools), 'spring_tools_getProjectList');
    assert.equal(normalizeOpenCodeMcpTool('read', tools), 'read');
});

test('OpenCode tool names satisfy the portable graders', () => {
    const trace = [
        { tool: 'read', input: 'explanations/JAVA_AUTOWIRED_CONSTRUCTOR.md' },
        { tool: 'subagent', input: '{"subagent_type":"spring-reviewer"}' },
    ];

    assert.equal(toolGradePasses({ tool: 'Read', input_match: 'JAVA_AUTOWIRED_CONSTRUCTOR\\.md' }, trace, 'opencode'), true);
    assert.equal(toolGradePasses({ tool: 'Agent', input_match: 'spring-reviewer' }, trace, 'opencode'), true);
    assert.equal(toolGradePasses({ tool: 'Agent', input_match: 'spring-reviewer' }, trace), false);
});

test('the plugin MCP wildcard rejects every Spring Tools invocation across host trace formats', () => {
    const noMcpCalls = {
        tool: 'mcp__plugin_spring-tools_spring-tools-mcp__*',
        min: 0,
        max: 0,
    };
    assert.equal(toolGradePasses(noMcpCalls, []), true);
    assert.equal(toolGradePasses(noMcpCalls, [{ tool: 'view', input: 'README.md' }]), true);
    assert.equal(toolGradePasses(noMcpCalls, [{ tool: 'other-mcp-getJavaVersion', input: '{}' }]), true);

    const springToolsCalls = [
        'spring-tools-mcp-getProjectList',
        'spring-tools-mcp-getJavaVersion',
        'mcp__plugin_spring-tools_spring-tools-mcp__getProjectDiagnostics',
        'spring-tools_getReleases',
    ];
    for (const tool of springToolsCalls) {
        assert.equal(toolGradePasses(noMcpCalls, [{ tool, input: '{}' }]), false, tool);
        assert.equal(toolGradePasses({ tool: noMcpCalls.tool }, [{ tool, input: '{}' }]), true, `${tool} is a positive control`);
    }
});
