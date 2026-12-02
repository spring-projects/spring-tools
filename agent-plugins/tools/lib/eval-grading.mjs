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

import { MCP_SERVER_NAME, OPENCODE_MCP_TOOL_PREFIX, PLUGIN_NAME, SCOPED_TOOL_PREFIX, SCOPED_TOOL_WILDCARD } from './plugin-config.mjs';

const BASE_TOOL_ALIASES = { Read: ['view'], Skill: ['skill'], Glob: ['glob'], Grep: ['grep'], Bash: ['bash'], Agent: ['agent'] };

// Each host reports its own tool names. Runner-side normalization maps the host events to these
// names; the extra aliases keep graders written for Claude/Copilot portable across hosts.
const HOST_TOOL_ALIASES = {
    claude: {},
    copilot: {},
    codex: { Bash: ['exec'] },
    opencode: { Read: ['view', 'read'], Bash: ['bash', 'shell'], Agent: ['agent', 'subagent', 'task'] },
};

/** Copilot selects plugin-provided agents by the plugin-qualified, file-derived id. */
export function copilotAgentId(inputMatch) {
    if (typeof inputMatch !== 'string') return undefined;
    const match = /^([\w-]+)(?::([\w-]+))?$/.exec(inputMatch);
    if (!match) return undefined;
    return `${match[2] ? match[1] : PLUGIN_NAME}:${match[2] ?? match[1]}`;
}

/** Strip OpenCode's normalized server prefix from a native MCP tool name. */
export function normalizeOpenCodeMcpTool(tool, mcpToolNames) {
    if (mcpToolNames.has(tool) || typeof tool !== 'string' || !tool.startsWith(OPENCODE_MCP_TOOL_PREFIX)) {
        return tool;
    }
    const suffix = tool.slice(OPENCODE_MCP_TOOL_PREFIX.length);
    return mcpToolNames.has(suffix) ? suffix : tool;
}

function isSpringToolsMcpTool(tool) {
    return typeof tool === 'string' && (
        tool.startsWith(`${MCP_SERVER_NAME}-`)
        || tool.startsWith(SCOPED_TOOL_PREFIX)
        || tool.startsWith(OPENCODE_MCP_TOOL_PREFIX)
    );
}

/** Count trace entries matching a grader's tool name and optional JSON-input pattern. */
export function countToolMatches(grader, trace, host = 'copilot') {
    const aliases = { ...BASE_TOOL_ALIASES, ...(HOST_TOOL_ALIASES[host] ?? {}) };
    const scopedTool = grader.tool.startsWith(SCOPED_TOOL_PREFIX)
        ? grader.tool.slice(SCOPED_TOOL_PREFIX.length)
        : undefined;
    const wanted = scopedTool
        ? [`${MCP_SERVER_NAME}-${scopedTool}`, grader.tool, `${OPENCODE_MCP_TOOL_PREFIX}${scopedTool}`]
        : (aliases[grader.tool] ?? [grader.tool]);
    const pattern = grader.input_match ? new RegExp(grader.input_match) : null;
    return trace.filter((entry) => {
        const toolMatches = grader.tool === SCOPED_TOOL_WILDCARD
            ? isSpringToolsMcpTool(entry.tool)
            : wanted.includes(entry.tool);
        return toolMatches && (!pattern || pattern.test(entry.input));
    }).length;
}

/** Apply the eval grader's inclusive min/max occurrence bounds (default: at least one). */
export function toolGradePasses(grader, trace, host = 'copilot') {
    const count = countToolMatches(grader, trace, host);
    const min = grader.min === undefined ? 1 : Number(grader.min);
    const max = grader.max === undefined ? Number.POSITIVE_INFINITY : Number(grader.max);
    return Number.isFinite(min) && min >= 0 && !Number.isNaN(max) && max >= min && count >= min && count <= max;
}

/** Prefer the mock server's authoritative MCP trace over duplicate MCP entries in Copilot's logs. */
export function combineToolTraces(logEntries, mockEntries, mcpToolNames) {
    const isMcpToolLogEntry = (tool) => {
        const candidates = [
            tool,
            tool.startsWith(`${MCP_SERVER_NAME}-`) ? tool.slice(MCP_SERVER_NAME.length + 1) : null,
            tool.split('__').at(-1),
        ];
        return candidates.some((candidate) => mcpToolNames.has(candidate));
    };
    return [
        ...logEntries.filter((entry) => !isMcpToolLogEntry(entry.tool)),
        ...mockEntries.map((entry) => ({ ...entry, tool: `${MCP_SERVER_NAME}-${entry.tool}` })),
    ];
}
