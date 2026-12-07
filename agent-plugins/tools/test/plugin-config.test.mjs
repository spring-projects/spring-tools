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
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

import { stagePlugin } from '../evals/run-with-claude.mjs';
import {
    CODEX_CATALOG_PATH,
    COPILOT_DIR,
    HOOK_SERVER,
    MCP_SCHEMA,
    OPENCODE_MCP_TOOL_ACTION,
    PLUGIN_DIR,
    PLUGIN_SCHEMA,
    SCOPED_TOOL_PREFIX,
    checkAgent,
    checkAgentPluginManifest,
    checkCodexHookSurface,
    checkCodexMarketplace,
    checkCopilotAgent,
    checkCopilotHooks,
    checkEvals,
    checkHooks,
    checkManifest,
    checkOpenCodeAgent,
    checkOpenCodeConfig,
    checkRuntimeTools,
    checkSkill,
    collectMcpTools,
    parseAllowedTools,
    parseFrontMatter,
    skillToolNames,
    uncoveredTools,
} from '../lib/plugin-config.mjs';
import { copilotAgentId, countToolMatches, toolGradePasses } from '../lib/eval-grading.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const repoRoot = join(here, '..', '..', '..');
const pluginDir = join(repoRoot, PLUGIN_DIR);
const evalsDir = join(here, '..', 'evals');
const tools = collectMcpTools(repoRoot);
const skillsDir = join(pluginDir, 'skills');
const skillNames = readdirSync(skillsDir);
const skillText = (name) => readFileSync(join(skillsDir, name, 'SKILL.md'), 'utf8');
const agentsDir = join(pluginDir, 'agents');
const agentFiles = readdirSync(agentsDir).filter((file) => file.endsWith('.md'));
const agentNames = agentFiles.map((file) => file.replace(/\.md$/, ''));

test('the language server exposes the MCP tools the plugin relies on', () => {
    for (const name of ['getProjectList', 'getProjectDiagnostics', 'fileChanged', 'fileDeleted', 'refreshWorkspace', 'getSpringBootVersion']) {
        assert.ok(tools.has(name), `MCP tool ${name} not found in the language server sources`);
    }
    assert.deepEqual(tools.get('fileChanged'), ['filePath']);
    assert.deepEqual(tools.get('getProjectDiagnostics'), ['projectName']);
});

test('runtime MCP parity detects a substituted tool even when the tool count matches', () => {
    const names = [...tools.keys()];
    assert.deepEqual(checkRuntimeTools(tools, names), []);
    const removed = names.pop();
    names.push('unknownTool');
    assert.deepEqual(checkRuntimeTools(tools, names), [
        `missing MCP tool: ${removed}`,
        'unexpected MCP tool: unknownTool',
    ]);
});

test('hooks.json only calls existing MCP tools through the plugin-scoped server with matching parameters', () => {
    const hooks = JSON.parse(readFileSync(join(pluginDir, 'hooks', 'hooks.json'), 'utf8'));
    assert.deepEqual(checkHooks(hooks, tools, repoRoot), []);
    assert.equal(hooks.hooks.PostToolUse[0].hooks[0].server, HOOK_SERVER);
});

test('hooks.json pre-downloads the JAR at session start and refreshes the index after commands that rewrite the tree', () => {
    const hooks = JSON.parse(readFileSync(join(pluginDir, 'hooks', 'hooks.json'), 'utf8'));
    const start = hooks.hooks.SessionStart.flatMap((group) => group.hooks);
    assert.equal(start.length, 1);
    assert.equal(start[0].type, 'command');
    assert.equal(start[0].command, 'node');
    assert.deepEqual(start[0].args, ['${CLAUDE_PLUGIN_ROOT}/install.js', '--if-missing']);
    assert.ok(start[0].timeout >= 300, 'the first-run download needs more than the default hook budget on slow links');

    const post = hooks.hooks.PostToolUse.flatMap((group) => group.hooks);
    const refreshRules = post.filter((hook) => hook.tool === 'refreshWorkspace').map((hook) => hook.if);
    for (const rule of ['Bash(git *)', 'Bash(rm *)', 'Bash(mv *)', 'Bash(tar *)', 'Bash(unzip *)', 'PowerShell(git *)', 'PowerShell(Remove-Item *)']) {
        assert.ok(refreshRules.includes(rule), `${rule} should trigger refreshWorkspace`);
    }
    const fileRules = post.filter((hook) => hook.tool === 'fileChanged').map((hook) => hook.if);
    for (const extension of ['java', 'kt', 'xml', 'properties', 'yml', 'yaml', 'factories', 'gradle', 'kts']) {
        assert.ok(fileRules.includes(`Edit(*.${extension})`), `edits of *.${extension} should trigger fileChanged`);
    }
    assert.ok(post.filter((hook) => hook.tool === 'fileChanged').every((hook) => hook.input.filePath === '${tool_input.file_path}'));
});

test('every skill has a SKILL.md whose name matches its directory and whose tools exist', () => {
    for (const dirName of skillNames) {
        const file = join(skillsDir, dirName, 'SKILL.md');
        assert.ok(existsSync(file), `${dirName} has no SKILL.md`);
        assert.deepEqual(checkSkill(dirName, readFileSync(file, 'utf8'), tools, skillNames), [], dirName);
    }
});

test('every MCP tool of the language server is reachable through a skill or a hook', () => {
    const hooks = JSON.parse(readFileSync(join(pluginDir, 'hooks', 'hooks.json'), 'utf8'));
    assert.deepEqual(uncoveredTools(tools, skillNames.map(skillText), hooks), []);
    assert.ok(tools.size >= 26, `expected the full tool inventory, found ${tools.size}`);
    assert.ok(skillNames.length >= 9, `expected at least 9 skills, found ${skillNames.length}`);
});

test('the analysis skills grant exactly the tools their body walks through', () => {
    const expectations = {
        beans: ['getProjectList', 'getBeanDetails', 'findBeansByType', 'getBeanUsageInfo'],
        endpoints: ['getProjectList', 'getRequestMappings', 'findRequestMappingsByMethod'],
        architecture: ['getProjectList', 'getLogicalStructure', 'getStructureDependencies', 'getStereotypesList', 'findComponentsByStereotype', 'getListOfComponentsAndTheirStereotypes',
            'captureLogicalStructureBaseline', 'getLogicalStructureChanges', 'getLogicalStructureBaselineHistory', 'clearLogicalStructureBaseline'],
        'spring-versions': ['getProjectList', 'getSpringBootVersion', 'getLatestReleaseInformation', 'getLatestBootVersionsFromMavenRepo', 'getReleases', 'getGenerations', 'getUpcomingReleases'],
        'project-info': ['getProjectList', 'getJavaVersion', 'getSpringBootVersion', 'getResolvedProjectClasspath'],
        refresh: ['refreshWorkspace', 'fileChanged', 'fileDeleted'],
    };
    for (const [skill, expected] of Object.entries(expectations)) {
        const text = skillText(skill);
        assert.deepEqual(skillToolNames(text).sort(), [...expected].sort(), skill);
        for (const name of expected) {
            assert.ok(text.includes(`\`${name}\``), `${skill} body should explain when to use ${name}`);
        }
    }
    // Skills that ask questions of the index must not be allowed to change files.
    for (const skill of ['beans', 'endpoints', 'architecture', 'spring-versions', 'project-info']) {
        const allowed = parseAllowedTools(parseFrontMatter(skillText(skill))['allowed-tools']);
        assert.ok(!allowed.some((rule) => /^(Edit|Write|Bash|NotebookEdit)\b/.test(rule)), `${skill} must stay read-only`);
    }
});

test('the spring-versions skill separates workspace project names from Spring IO slugs', () => {
    const text = skillText('spring-versions');
    assert.match(text, /spring-boot.*spring-framework/s, 'names the Spring IO slugs');
    assert.match(text, /getLatestBootVersionsFromMavenRepo[\s\S]*Gradle/, 'documents the Maven-only limitation');
});

test('agents/ ships a read-only Spring reviewer whose MCP grant is scoped to the plugin server', () => {
    assert.ok(agentFiles.includes('spring-reviewer.md'));
    for (const file of agentFiles) {
        const text = readFileSync(join(agentsDir, file), 'utf8');
        assert.deepEqual(checkAgent(file, text, tools), [], file);
    }
    const reviewer = parseFrontMatter(readFileSync(join(agentsDir, 'spring-reviewer.md'), 'utf8'));
    const granted = String(reviewer.tools).split(',').map((tool) => tool.trim());
    assert.ok(granted.includes(`${SCOPED_TOOL_PREFIX}*`), 'the reviewer needs every plugin MCP tool');
    assert.ok(!granted.some((tool) => /^(Edit|Write|Bash|NotebookEdit)$/.test(tool)), 'a reviewer must not edit or run commands');
    assert.ok(reviewer.description.length <= 250, 'agent descriptions are shown in the agent list; keep them short');
});

test('negative control: a malformed plugin agent is detected', () => {
    const errors = checkAgent('spring-reviewer.md', readFileSync(join(here, 'fixtures', 'bad-agent.md'), 'utf8'), tools);
    assert.match(errors.join('\n'), /name 'spring-review' differs from file name 'spring-reviewer'/);
    assert.match(errors.join('\n'), /too short description/);
    assert.match(errors.join('\n'), /'hooks' is ignored for agents shipped in a plugin/);
    assert.match(errors.join('\n'), /MCP tool 'mcp__spring-tools-mcp__getProjectList' is not scoped/);
    assert.match(errors.join('\n'), /unknown MCP tool 'getDiagnostics'/);
    assert.match(errors.join('\n'), /body mentions MCP tool 'getDiagnostics'/);
});

test('negative control: a tool nobody grants shows up as uncovered', () => {
    const extended = new Map(tools);
    extended.set('getSomethingNew', ['projectName']);
    const hooks = JSON.parse(readFileSync(join(pluginDir, 'hooks', 'hooks.json'), 'utf8'));
    assert.deepEqual(uncoveredTools(extended, skillNames.map(skillText), hooks), ['getSomethingNew']);
    assert.deepEqual(uncoveredTools(new Map([['fileChanged', ['filePath']]]), [], hooks), [], 'hooks count as coverage');
});

test('check-plugin-config.mjs reports the inventory it validated', (t) => {
    const result = spawnSync(process.execPath, [join(here, '..', 'check-plugin-config.mjs'), '--cross-host'], { encoding: 'utf8' });
    if (result.error?.code === 'EPERM') {
        t.skip('sandbox denies child process creation');
        return;
    }
    assert.equal(result.status, 0, result.stderr);
    assert.match(result.stdout, /^plugin config OK \(\d+ tools, \d+ skills, \d+ agent\(s\) with Copilot copies, \d+ eval case\(s\), every tool covered by a skill or hook and behavioral eval\)/);
});

test('every MCP tool has positive behavioral eval coverage', () => {
    assert.deepEqual(checkEvals(evalsDir, tools, skillNames, agentNames), []);
});

test('mcp-tools-covered grades every MCP tool', () => {
    const gradersDir = join(here, '..', 'evals', 'mcp-tools-covered', 'graders');
    const gradedTools = new Set(readdirSync(gradersDir).map((file) =>
        parseFrontMatter(readFileSync(join(gradersDir, file), 'utf8')).tool));
    const missing = [...tools.keys()].filter((name) => !gradedTools.has(`${SCOPED_TOOL_PREFIX}${name}`));
    assert.deepEqual(missing, []);
});

test('eval staging combines the plugin and its external cases without changing the published plugin', () => {
    const tempDir = mkdtempSync(join(tmpdir(), 'spring-tools-eval-test-'));
    try {
        const stagedPlugin = join(tempDir, 'plugin');
        stagePlugin(stagedPlugin);
        assert.ok(existsSync(join(stagedPlugin, '.claude-plugin', 'plugin.json')));
        assert.ok(existsSync(join(stagedPlugin, 'skills', 'spring-review', 'SKILL.md')));
        assert.ok(existsSync(join(stagedPlugin, 'evals', 'validate-finds-spring-problems', 'prompt.md')));
        assert.ok(existsSync(join(stagedPlugin, 'evals', 'mocks', 'spring-tools-mcp', '_tools.json')));
        assert.ok(!existsSync(join(stagedPlugin, 'evals', 'results')));
        assert.ok(!existsSync(join(pluginDir, 'evals', 'validate-finds-spring-problems', 'prompt.md')));
    } finally {
        rmSync(tempDir, { recursive: true, force: true });
    }
});

test('the quickfix skill reads explanations by diagnostic code and may look up the Spring Boot version', () => {
    const text = readFileSync(join(pluginDir, 'skills', 'quickfix', 'SKILL.md'), 'utf8');
    const front = parseFrontMatter(text);
    assert.equal(front.arguments, undefined);
    assert.equal(front['argument-hint'], undefined);
    assert.ok(text.includes('${CLAUDE_PLUGIN_ROOT}/explanations/<CODE>.md'));
    assert.ok(text.includes('`../../explanations/<CODE>.md` relative to this skill directory'));
    assert.ok(!/\$ARGUMENTS\[/.test(text), 'quickfix should use the named placeholders only');
    assert.ok(parseAllowedTools(front['allowed-tools']).includes(`${SCOPED_TOOL_PREFIX}getSpringBootVersion`));
});

test('the validate skill pre-approves quickfix invocations that carry arguments', () => {
    const front = parseFrontMatter(readFileSync(join(pluginDir, 'skills', 'validate', 'SKILL.md'), 'utf8'));
    const allowed = parseAllowedTools(front['allowed-tools']);
    assert.ok(allowed.includes('Skill(spring-tools:quickfix *)'));
    assert.ok(!allowed.includes('Skill(spring-tools:quickfix)'), 'the exact-match form only covers an argument-less call');
});

test('the create-spring-boot-project skill only grants the start.spring.io lookup and registers the new project', () => {
    const text = readFileSync(join(pluginDir, 'skills', 'create-spring-boot-project', 'SKILL.md'), 'utf8');
    const allowed = parseAllowedTools(parseFrontMatter(text)['allowed-tools']);
    assert.ok(allowed.includes('Bash(curl -sS https://start.spring.io)'));
    assert.ok(!allowed.some((rule) => /^Bash\(curl -sS \*\)$/.test(rule)), 'no blanket curl grant');
    assert.ok(text.includes('curl -sS https://start.spring.io | grep'), 'the body must use exactly the granted lookup command');
    assert.ok(allowed.includes(`${SCOPED_TOOL_PREFIX}refreshWorkspace`));
    assert.match(text, /refreshWorkspace/);
});

test('plugin.json and the local marketplace are consistent with the plugin directory', () => {
    const pluginJson = JSON.parse(readFileSync(join(pluginDir, '.claude-plugin', 'plugin.json'), 'utf8'));
    const marketplace = JSON.parse(readFileSync(join(repoRoot, 'agent-plugins', '.claude-plugin', 'marketplace.json'), 'utf8'));
    assert.deepEqual(checkManifest(pluginJson, marketplace, repoRoot), []);
});

const agentPluginManifest = () => JSON.parse(readFileSync(join(pluginDir, 'plugin.json'), 'utf8'));
const agentPluginMcp = () => JSON.parse(readFileSync(join(pluginDir, 'mcp.json'), 'utf8'));
const claudeManifest = () => JSON.parse(readFileSync(join(pluginDir, '.claude-plugin', 'plugin.json'), 'utf8'));

test('the Agent Plugins manifests Copilot reads stay within the closed schema and in sync with the Claude manifest', () => {
    const manifest = agentPluginManifest();
    const mcp = agentPluginMcp();
    assert.deepEqual(checkAgentPluginManifest(manifest, mcp, claudeManifest(), repoRoot), []);
    assert.equal(manifest.$schema, PLUGIN_SCHEMA);
    assert.equal(mcp.$schema, MCP_SCHEMA);
    // Copilot expands ${PLUGIN_ROOT} in args only, so the command has to be a bare executable.
    assert.equal(mcp.mcpServers['spring-tools-mcp'].command, 'node');
    assert.ok(mcp.mcpServers['spring-tools-mcp'].args.some((argument) => argument === '${PLUGIN_ROOT}/launcher.js'));
});

test('negative control: schema violations and drift between the two manifests are reported', () => {
    const claude = claudeManifest();
    const broken = { ...agentPluginManifest(), displayName: 'Spring Tools', version: '9.9.9', author: 'Spring Tools' };
    const errors = checkAgentPluginManifest(broken, agentPluginMcp(), claude, repoRoot);
    assert.ok(errors.some((error) => error.includes("'displayName' is not allowed")));
    assert.ok(errors.some((error) => error.includes('version differs')));
    assert.ok(errors.some((error) => error.includes('author must be an object')));
    const badMcp = { $schema: MCP_SCHEMA, mcpServers: { 'spring-tools-mcp': { type: 'stdio', command: '${PLUGIN_ROOT}/node', args: ['launcher.js'], env: { PLUGIN_ROOT: '/x' } } } };
    const mcpErrors = checkAgentPluginManifest(agentPluginManifest(), badMcp, claude, repoRoot);
    assert.ok(mcpErrors.some((error) => error.includes("command must be 'node'")));
    assert.ok(mcpErrors.some((error) => error.includes('${PLUGIN_ROOT}/launcher.js')));
    assert.ok(mcpErrors.some((error) => error.includes("must not redefine 'PLUGIN_ROOT'")));
});

test('the Copilot hooks only use command hooks with both shells and existing scripts', () => {
    const hooks = JSON.parse(readFileSync(join(pluginDir, COPILOT_DIR, 'hooks', 'hooks.json'), 'utf8'));
    assert.deepEqual(checkCopilotHooks(hooks, repoRoot), []);
    assert.ok(hooks.hooks.sessionStart[0].bash.includes('install.js'));
});

test('negative control: Claude hook spellings in the Copilot hooks file are rejected', () => {
    const pascalCase = { version: 1, hooks: { SessionStart: [{ type: 'command', bash: 'node x.js', powershell: 'node x.js' }] } };
    assert.ok(checkCopilotHooks(pascalCase, null).some((error) => error.includes("unknown event 'SessionStart'")));
    const mcpTool = { version: 1, hooks: { postToolUse: [{ type: 'mcp_tool', tool: 'fileChanged' }] } };
    assert.ok(checkCopilotHooks(mcpTool, null).some((error) => error.includes("only runs 'command' hooks")));
    const missingShell = { version: 1, hooks: { sessionStart: [{ type: 'command', bash: 'node x.js' }] } };
    assert.ok(checkCopilotHooks(missingShell, null).some((error) => error.includes('powershell')));
    const missingScript = { version: 1, hooks: { sessionStart: [{ type: 'command', bash: 'node "$PLUGIN_ROOT/nope.js"', powershell: 'node "$env:PLUGIN_ROOT/nope.js"' }] } };
    assert.ok(checkCopilotHooks(missingScript, repoRoot).some((error) => error.includes('nope.js')));
});

test('the Copilot agent copies keep the instructions of their Claude originals', () => {
    const copilotAgentsDir = join(pluginDir, COPILOT_DIR, 'agents');
    const copies = readdirSync(copilotAgentsDir).filter((file) => file.endsWith('.agent.md'));
    assert.deepEqual(copies.sort(), agentFiles.map((file) => file.replace(/\.md$/, '.agent.md')).sort());
    for (const file of copies) {
        const claudeText = readFileSync(join(agentsDir, file.replace(/\.agent\.md$/, '.md')), 'utf8');
        assert.deepEqual(checkCopilotAgent(file, readFileSync(join(copilotAgentsDir, file), 'utf8'), claudeText), []);
        // Copilot supports `tools` as an allowlist, but not Claude-only `model` metadata.
        assert.deepEqual(Object.keys(parseFrontMatter(readFileSync(join(copilotAgentsDir, file), 'utf8'))), ['name', 'description', 'tools']);
    }
});

test('negative control: a drifted or over-specified Copilot agent copy is reported', () => {
    const claudeText = readFileSync(join(agentsDir, 'spring-reviewer.md'), 'utf8');
    const drifted = '---\nname: spring-reviewer\ndescription: Something else entirely that is long enough.\nmodel: inherit\n---\n\nDo something different.\n';
    const errors = checkCopilotAgent('spring-reviewer.agent.md', drifted, claudeText);
    assert.ok(errors.some((error) => error.includes("'model' is not supported by Copilot custom agents")));
    assert.ok(errors.some((error) => error.includes('description differs')));
    assert.ok(errors.some((error) => error.includes('instructions differ')));
    assert.ok(checkCopilotAgent('ghost.agent.md', '---\nname: ghost\ndescription: x\n---\n\nbody\n', undefined).some((error) => error.includes('no matching agents/ghost.md')));
});

test('negative control: a misspelled MCP tool name in a hook is detected', () => {
    const hooks = JSON.parse(readFileSync(join(here, 'fixtures', 'bad-hooks.json'), 'utf8'));
    const errors = checkHooks(hooks, tools, repoRoot);
    assert.match(errors.join('\n'), /unknown MCP tool 'fileChangd'/);
    assert.match(errors.join('\n'), /server must be 'plugin:spring-tools:spring-tools-mcp'/);
    assert.match(errors.join('\n'), /input 'path' is not a parameter of fileChanged\(filePath\)/);
    assert.match(errors.join('\n'), /skips mcp_tool hooks on SessionStart/);
    assert.match(errors.join('\n'), /does not exist in the plugin directory/);
    assert.match(errors.join('\n'), /path placeholders belong in exec-form 'args'/);
});

test('negative control: a skill with an unscoped or unknown tool and a wrong name is detected', () => {
    const text = readFileSync(join(here, 'fixtures', 'bad-skill.md'), 'utf8');
    const errors = checkSkill('validate', text, tools, skillNames);
    assert.match(errors.join('\n'), /name 'validat' differs from directory name/);
    assert.match(errors.join('\n'), /MCP tool 'mcp__spring-tools-mcp__getProjectList' is not scoped/);
    assert.match(errors.join('\n'), /unknown MCP tool 'getDiagnostics'/);
    assert.match(errors.join('\n'), /skill reference 'Skill\(spring-tools:nope\)' points to a missing skill/);
    assert.match(errors.join('\n'), /skill reference 'Skill\(quickfix\)' must look like/);
    assert.match(errors.join('\n'), /body mentions MCP tool 'getDiagnostics' which does not exist/);
});

test('Agent Skills allowed-tools uses portable fields and space-separated parenthesized rules', () => {
    const allowedTools = `Read Bash(echo "hello world" && printf done) Skill(spring-tools:quickfix *) ${SCOPED_TOOL_PREFIX}getProjectList`;
    const text = `---
name: portable-example
description: A portable skill used to verify the Agent Skills front matter contract.
license: EPL-1.0
compatibility: Requires the Spring Tools MCP server.
metadata:
  owner: spring-tools
allowed-tools: ${allowedTools}
---

Use the project list.
`;
    assert.deepEqual(parseAllowedTools(allowedTools), [
        'Read',
        'Bash(echo "hello world" && printf done)',
        'Skill(spring-tools:quickfix *)',
        `${SCOPED_TOOL_PREFIX}getProjectList`,
    ]);
    assert.deepEqual(checkSkill('portable-example', text, tools, ['portable-example', 'quickfix']), []);
    assert.deepEqual(skillToolNames(text), ['getProjectList']);
});

test('negative control: Agent Skills sequences, comma separators and unknown front matter are rejected', () => {
    const portable = `---
name: portable-example
description: A portable skill used to verify invalid front matter forms.
allowed-tools: Read Skill(spring-tools:quickfix *)
---
`;
    for (const allowedTools of ['allowed-tools:\n  - Read\n  - Skill(spring-tools:quickfix *)', 'allowed-tools: [Read, Skill(spring-tools:quickfix *)]']) {
        const text = portable.replace('allowed-tools: Read Skill(spring-tools:quickfix *)', allowedTools);
        assert.match(checkSkill('portable-example', text, tools, ['portable-example', 'quickfix']).join('\n'), /space-separated string, not a YAML sequence/);
    }
    assert.throws(() => parseAllowedTools('Read, Glob'), /separated by spaces, not commas/);

    const unknownFields = portable.replace('allowed-tools:', 'arguments: [code]\nargument-hint: diagnostic\nallowed-tools:');
    const errors = checkSkill('portable-example', unknownFields, tools, ['portable-example', 'quickfix']).join('\n');
    assert.match(errors, /field 'arguments' is not portable/);
    assert.match(errors, /field 'argument-hint' is not portable/);
});

test('OpenCode install instructions preserve unrelated skills and backups', {
    skip: process.platform === 'win32' && spawnSync('bash', ['--version']).status !== 0 && 'requires Bash',
}, () => {
    const readme = readFileSync(join(repoRoot, 'agent-plugins/spring-tools/README.md'), 'utf8');
    const commands = readme.match(/```sh\n(mkdir -p \.agents\/skills[\s\S]*?)\n```/)[1];
    const workspace = mkdtempSync(join(tmpdir(), 'spring-tools-opencode-install-'));
    try {
        const unrelated = join(workspace, '.agents', 'skills', 'other');
        mkdirSync(unrelated, { recursive: true });
        writeFileSync(join(unrelated, 'SKILL.md'), 'allowed-tools: Read');
        writeFileSync(join(unrelated, 'SKILL.md.bak'), 'prior backup');
        const installed = spawnSync('bash', ['-ec', commands], {
            cwd: workspace, env: { ...process.env, SPRING_TOOLS_PLUGIN_ROOT: pluginDir }, encoding: 'utf8',
        });
        assert.equal(installed.status, 0, installed.stderr);
        assert.equal(readFileSync(join(unrelated, 'SKILL.md'), 'utf8'), 'allowed-tools: Read');
        assert.equal(readFileSync(join(unrelated, 'SKILL.md.bak'), 'utf8'), 'prior backup');
        const skill = readFileSync(join(workspace, '.agents', 'skills', 'architecture', 'SKILL.md'), 'utf8');
        assert.doesNotMatch(skill, /^allowed-tools:/m);
    } finally {
        rmSync(workspace, { recursive: true, force: true });
    }
});

test('the Claude plugin references its packaged icon', () => {
    const manifest = JSON.parse(readFileSync(join(pluginDir, '.claude-plugin', 'plugin.json'), 'utf8'));
    assert.equal(manifest.icon, './.claude-plugin/icon.png');
    assert.equal(existsSync(join(pluginDir, '.claude-plugin', 'icon.png')), true);
});

test('the OpenCode adapter uses the V2 MCP and permission grammar', () => {
    const config = JSON.parse(readFileSync(join(pluginDir, 'opencode', 'opencode.jsonc'), 'utf8'));
    assert.deepEqual(checkOpenCodeConfig(config), []);
    const reviewer = readFileSync(join(pluginDir, 'opencode', 'agents', 'spring-reviewer.md'), 'utf8');
    assert.deepEqual(checkOpenCodeAgent('agents/spring-reviewer.md', reviewer), []);
    assert.equal(OPENCODE_MCP_TOOL_ACTION, 'spring-tools_*');
    assert.match(reviewer, /action: external_directory/);
});

test('negative control: deprecated OpenCode V1 grammar is detected', () => {
    const config = {
        mcp: {
            'spring-tools': { type: 'local', command: [], enabled: true, timeout: 120000 },
        },
    };
    const configErrors = checkOpenCodeConfig(config).join('\n');
    assert.match(configErrors, /V1 mcp\.spring-tools is deprecated/);
    assert.match(configErrors, /no mcp\.servers\.spring-tools entry/);

    const reviewer = `---
description: Reviews Spring Boot projects with Spring Tools diagnostics, bean wiring, endpoints and architecture. Read-only reviewer subagent.
mode: subagent
permission:
  read: allow
  "spring-tools_*": allow
---
Body
`;
    const agentErrors = checkOpenCodeAgent('agents/spring-reviewer.md', reviewer).join('\n');
    assert.match(agentErrors, /V1 'permission' map is deprecated/);
    assert.match(agentErrors, /no V2 'permissions' rule list/);
    assert.match(agentErrors, /must deny all actions/);
});

test('negative control: OpenCode reviewer permissions stay ordered and read-only', () => {
    const reviewer = readFileSync(join(pluginDir, 'opencode', 'agents', 'spring-reviewer.md'), 'utf8');
    const denyAll = '  - action: "*"\n    resource: "*"\n    effect: deny\n';
    const denyLast = reviewer.replace(denyAll, '').replace('---\nYou are a Spring Boot reviewer.', `${denyAll}---\nYou are a Spring Boot reviewer.`);
    assert.match(checkOpenCodeAgent('agents/spring-reviewer.md', denyLast).join('\n'), /first permission rule must deny all actions/);

    const editable = reviewer.replace('  - action: read\n', '  - action: edit\n    resource: "*"\n    effect: allow\n  - action: read\n');
    assert.match(checkOpenCodeAgent('agents/spring-reviewer.md', editable).join('\n'), /only read-only allow rules/);
});

test('Claude, Copilot and OpenCode reviewer adapters share the portable spring-review instructions', () => {
    const shared = skillText('spring-review').replace(/^---\r?\n[\s\S]*?\r?\n---\r?\n/, '').trim();
    const adapters = [
        readFileSync(join(agentsDir, 'spring-reviewer.md'), 'utf8'),
        readFileSync(join(pluginDir, COPILOT_DIR, 'agents', 'spring-reviewer.agent.md'), 'utf8'),
        readFileSync(join(pluginDir, 'opencode', 'agents', 'spring-reviewer.md'), 'utf8'),
    ];
    for (const text of adapters) {
        assert.equal(text.replace(/^---\r?\n[\s\S]*?\r?\n---\r?\n/, '').trim(), shared);
    }
});

test('snapshot workflow updates the portable and Claude plugin manifest versions together', () => {
    const workflow = readFileSync(join(repoRoot, '.github', 'workflows', 'snapshot-standalone-ls.yml'), 'utf8');
    assert.match(workflow, /jq --arg v "\$version" '\.version = \$v' agent-plugins\/spring-tools\/\.claude-plugin\/plugin\.json/);
    assert.match(workflow, /jq --arg v "\$version" '\.version = \$v' agent-plugins\/spring-tools\/plugin\.json/);
    assert.match(workflow, /git add agent-plugins\/spring-tools\/\.claude-plugin\/plugin\.json agent-plugins\/spring-tools\/plugin\.json/);
});

test('standalone release defaults to publishing and rejects other distributions before checkout', () => {
    const workflow = readFileSync(join(repoRoot, '.github/workflows/release-standalone-ls.yml'), 'utf8');
    assert.equal(workflow.match(/default: release$/gm)?.length, 2);
    const firstStep = workflow.split('    steps:\n')[1].split('      - name: Checkout')[0];
    assert.match(firstStep, /DIST: \$\{\{ inputs\.dist \}\}/);
    const guard = firstStep.split('        run: |\n')[1];
    for (const dist of ['release', 'pre', 'snapshot', '']) {
        const result = spawnSync('bash', ['-c', guard], { env: { ...process.env, DIST: dist } });
        assert.equal(result.status, dist === 'release' ? 0 : 1, `dist=${dist}`);
    }
});

test('standalone release initializes the marketplace only when S3 reports NoSuchKey', (t) => {
    const workflow = readFileSync(join(repoRoot, '.github', 'workflows', 'release-standalone-ls.yml'), 'utf8');
    const download = workflow.split('      - name: Update Marketplace JSON\n        run: |\n')[1].split('          version=')[0];
    const cwd = mkdtempSync(join(tmpdir(), 'spring-marketplace-'));
    t.after(() => rmSync(cwd, { recursive: true, force: true }));
    const script = `
        aws() {
            [[ "$*" == 's3api get-object --bucket cdn --key spring-tools/release/claude-plugins/marketplace.json ./marketplace.json' ]] || return 2
            if [[ -n "$S3_ERROR" ]]; then
                printf '%s\\n' "$S3_ERROR" >&2
                return 254
            fi
            printf '%s\\n' '{"plugins":[{"name":"existing-plugin"}]}' > ./marketplace.json
        }
        ${download}
        cat ./marketplace.json
    `;
    const run = (error) => spawnSync('bash', ['-e', '-c', script], {
        cwd, encoding: 'utf8', env: { ...process.env, AWS_S3_BUCKET: 'cdn/spring-tools', S3_ERROR: error },
    });
    const existing = run('');
    assert.equal(existing.status, 0, existing.stderr);
    assert.deepEqual(JSON.parse(existing.stdout).plugins, [{ name: 'existing-plugin' }]);
    const missing = run('An error occurred (NoSuchKey) when calling the GetObject operation: Key does not exist');
    assert.equal(missing.status, 0, missing.stderr);
    assert.deepEqual(JSON.parse(missing.stdout).plugins, []);
    for (const error of ['(AccessDenied) when calling the GetObject operation', 'Could not connect to the endpoint URL']) {
        const failed = run(error);
        assert.equal(failed.status, 1);
        assert.equal(failed.stdout, '');
        assert.equal(failed.stderr.trim(), error);
    }
});

test('agent plugin checks run for publishing workflow changes', () => {
    const workflow = readFileSync(join(repoRoot, '.github', 'workflows', 'agent-plugin-check.yml'), 'utf8');
    for (const name of ['release-standalone-ls.yml', 'snapshot-standalone-ls.yml']) {
        const trigger = `      - '.github/workflows/${name}'`;
        assert.equal(workflow.split(trigger).length - 1, 2, `${name} must trigger both push and pull-request checks`);
    }
});

test('the portable manifest explicitly disables Codex hook discovery', () => {
    const portable = JSON.parse(readFileSync(join(pluginDir, 'plugin.json'), 'utf8'));
    assert.deepEqual(checkCodexHookSurface(portable), []);
});

test('negative control: missing Codex hook override is detected', () => {
    const portable = JSON.parse(readFileSync(join(pluginDir, 'plugin.json'), 'utf8'));
    delete portable.extensions;
    assert.match(checkCodexHookSurface(portable).join('\n'), /extensions\.com\.openai must be defined/);

    portable.extensions = { 'com.openai': { hooks: './hooks/hooks.json' } };
    assert.match(checkCodexHookSurface(portable).join('\n'), /empty object so Codex does not load Claude-only hooks/);
});

test('negative control: Codex catalog rejects missing, duplicate and stale entries', () => {
    const entry = { name: 'spring-tools', source: { source: 'local', path: `./${PLUGIN_DIR}` } };
    assert.match(checkCodexMarketplace({ plugins: [] }, repoRoot).join('\n'), /no plugin named 'spring-tools'/);
    assert.match(checkCodexMarketplace({ plugins: [entry, entry] }, repoRoot).join('\n'), /exactly one/);
    const invalidSources = [
        { source: { source: 'local', path: './missing-plugin' }, error: /source\.path must resolve to agent-plugins\/spring-tools/ },
        { source: { source: 'git', path: `./${PLUGIN_DIR}` }, error: /must be a local plugin source/ },
    ];
    for (const { source, error } of invalidSources) {
        assert.match(checkCodexMarketplace({ plugins: [{ ...entry, source }] }, repoRoot).join('\n'), error);
    }
});

test('negative control: Codex catalog detects a missing or differently named portable manifest', () => {
    const root = mkdtempSync(join(tmpdir(), 'codex-catalog-'));
    const catalog = { plugins: [{ name: 'spring-tools', source: { source: 'local', path: `./${PLUGIN_DIR}` } }] };
    try {
        assert.match(checkCodexMarketplace(catalog, root).join('\n'), /no portable plugin.json/);
        mkdirSync(join(root, PLUGIN_DIR), { recursive: true });
        writeFileSync(join(root, PLUGIN_DIR, 'plugin.json'), JSON.stringify({ name: 'other-plugin' }));
        assert.match(checkCodexMarketplace(catalog, root).join('\n'), /name differs/);
    } finally {
        rmSync(root, { recursive: true, force: true });
    }
});

test('the Codex catalog points at the published plugin directory', () => {
    const catalog = JSON.parse(readFileSync(join(repoRoot, CODEX_CATALOG_PATH), 'utf8'));
    assert.deepEqual(checkCodexMarketplace(catalog, repoRoot), []);
});

test('negative control: a broken Codex catalog is detected', () => {
    const catalog = JSON.parse(readFileSync(join(repoRoot, CODEX_CATALOG_PATH), 'utf8'));
    catalog.plugins[0].source.path = './somewhere-else';
    catalog.plugins[0].policy.authentication = 'NEVER';
    const errors = checkCodexMarketplace(catalog, repoRoot).join('\n');
    assert.match(errors, /source\.path must resolve to agent-plugins\/spring-tools/);
    assert.match(errors, /policy\.authentication must be ON_INSTALL or ON_USE/);

    delete catalog.interface;
    delete catalog.plugins[0].policy;
    delete catalog.plugins[0].category;
    const missingMetadata = checkCodexMarketplace(catalog, repoRoot).join('\n');
    assert.match(missingMetadata, /interface\.displayName is required/);
    assert.match(missingMetadata, /policy\.installation must be/);
    assert.match(missingMetadata, /category is required/);
});

test('the eval suite mocks every MCP tool and keeps diagnostic recordings complete and portable', () => {
    const mocks = readdirSync(join(evalsDir, 'mocks', 'spring-tools-mcp'));
    assert.ok(mocks.includes('_tools.json'));
    assert.equal(mocks.filter((file) => file.endsWith('.md')).length, tools.size);
    // The validate and reviewer cases get a diagnostics recording that contains a Java diagnostic.
    for (const name of ['validate-finds-spring-problems', 'reviewer-agent-reviews-project']) {
        const override = readFileSync(join(evalsDir, name, 'mocks', 'spring-tools-mcp', 'getProjectDiagnostics.md'), 'utf8');
        assert.match(override, /JAVA_AUTOWIRED_CONSTRUCTOR/);
        assert.match(override, /expect:\n\s+projectName: sf7-validation/);
    }
    // Recordings must not leak the machine they were taken on.
    for (const file of mocks.filter((file) => file.endsWith('.md'))) {
        assert.doesNotMatch(readFileSync(join(evalsDir, 'mocks', 'spring-tools-mcp', file), 'utf8'), /\/tmp\/|\/home\//, `${file} contains a local path`);
    }
});

test('diagnostic-driven review cases include the required constructor finding', () => {
    for (const name of ['validate-finds-spring-problems', 'spring-review-skill', 'reviewer-agent-reviews-project']) {
        const recording = join(evalsDir, name, 'mocks', 'spring-tools-mcp', 'getProjectDiagnostics.md');
        assert.ok(existsSync(recording), `${name} needs a diagnostic override to satisfy its grader`);
        assert.match(readFileSync(recording, 'utf8'), /JAVA_AUTOWIRED_CONSTRUCTOR/, `${name} must include the expected constructor finding`);
    }
});

test('negative control: a broken eval suite and negative-only Agent coverage are rejected', () => {
    const dir = mkdtempSync(join(tmpdir(), 'spring-tools-evals-'));
    try {
        mkdirSync(join(dir, 'mocks', 'spring-tools-mcp'), { recursive: true });
        writeFileSync(join(dir, 'mocks', 'spring-tools-mcp', 'getEverything.md'), 'nope\n');
        writeFileSync(join(dir, 'mocks', 'spring-tools-mcp', '_tools.json'), JSON.stringify({ tools: [{ name: 'getProjectList' }] }));
        mkdirSync(join(dir, 'no-graders'));
        writeFileSync(join(dir, 'no-graders', 'prompt.md'), '---\nmax_turns: 5\n---\n\nHello\n');
        mkdirSync(join(dir, 'bad-refs', 'graders'), { recursive: true });
        writeFileSync(join(dir, 'bad-refs', 'prompt.md'), 'Do the thing\n');
        writeFileSync(join(dir, 'bad-refs', 'graders', 'tool.md'), `---\ntype: tool_used\ntool: ${SCOPED_TOOL_PREFIX}getNothing\n---\n`);
        writeFileSync(join(dir, 'bad-refs', 'graders', 'skill.md'), '---\ntype: tool_used\ntool: Skill\ninput_match: \'"skill"\\s*:\\s*"(?:[\\w-]+:)?nonexistent"\'\n---\n');
        writeFileSync(join(dir, 'bad-refs', 'graders', 'agent.md'), '---\ntype: tool_used\ntool: Agent\ninput_match: ghost-agent\n---\n');
        writeFileSync(join(dir, 'bad-refs', 'graders', 'negative-agent.md'), '---\ntype: tool_used\ntool: Agent\ninput_match: spring-reviewer\nmin: 0\nmax: 0\n---\n');
        writeFileSync(join(dir, 'bad-refs', 'graders', 'untyped.md'), 'PASS if anything.\n');
        const errors = checkEvals(dir, tools, ['validate'], ['spring-reviewer']);
        const expect = (pattern) => assert.ok(errors.some((error) => pattern.test(error)), `expected an error matching ${pattern}, got:\n${errors.join('\n')}`);
        expect(/mock getEverything\.md answers unknown tool/);
        expect(/_tools\.json differs/);
        expect(/tools without a suite-wide mock/);
        expect(/no-graders: no graders/);
        expect(/getNothing' does not exist/);
        expect(/skill 'nonexistent' does not exist/);
        expect(/agent 'ghost-agent' does not exist/);
        expect(/untyped\.md: no type/);
        expect(/skill 'validate' has no case/);
        expect(/agent 'spring-reviewer' has no case/);
    } finally {
        rmSync(dir, { recursive: true, force: true });
    }
});

test('the mock MCP server enforces exact, wildcard and allowed-array argument constraints', (t) => {
    const dir = mkdtempSync(join(tmpdir(), 'spring-tools-mock-expect-'));
    const server = join(here, '..', 'evals', 'mock-mcp-server.mjs');
    try {
        writeFileSync(join(dir, 'findBeans.md'), `---
expect:
  projectName: sf7-validation
  typeName: string
  project: [spring-boot, spring-framework]
---
recorded response
`);
        writeFileSync(join(dir, '_tools.json'), JSON.stringify({ tools: [{
            name: 'findBeans',
            inputSchema: {
                type: 'object',
                additionalProperties: false,
                properties: {
                    projectName: { type: 'string' },
                    typeName: { type: 'string' },
                    project: { type: 'string' },
                },
                required: ['projectName', 'typeName', 'project'],
            },
        }] }));
        const requests = [
            { id: 1, arguments: { projectName: 'sf7-validation', typeName: 'com.example.Controller', project: 'spring-boot' } },
            { id: 2, arguments: { projectName: 'wrong-project', typeName: 'com.example.Controller', project: 'spring-boot' } },
            { id: 3, arguments: { projectName: 'sf7-validation', project: 'spring-boot' } },
            { id: 4, arguments: { projectName: 'sf7-validation', typeName: 42, project: 'spring-framework' } },
            { id: 5, arguments: { projectName: 'sf7-validation', typeName: 'com.example.Controller', project: 'spring-data-jpa' } },
            { id: 6, arguments: { projectName: 'sf7-validation', typeName: 'com.example.Controller', project: 'spring-framework' } },
            { id: 7, arguments: { projectName: 'sf7-validation', typeName: 'com.example.Controller', project: 'spring-boot', unexpected: true } },
        ].map(({ id, arguments: args }) => ({ jsonrpc: '2.0', id, method: 'tools/call', params: { name: 'findBeans', arguments: args } }));
        const result = spawnSync(process.execPath, [server], {
            encoding: 'utf8',
            input: `${requests.map((request) => JSON.stringify(request)).join('\n')}\n`,
            env: { ...process.env, EVAL_MOCK_DIRS: dir },
        });
        if (result.error?.code === 'EPERM') {
            t.skip('sandbox denies child process creation');
            return;
        }
        assert.equal(result.status, 0, result.stderr);
        const replies = new Map(result.stdout.trim().split('\n').map((line) => {
            const reply = JSON.parse(line);
            return [reply.id, reply.result];
        }));
        for (const id of [1, 6]) {
            assert.equal(replies.get(id).isError, undefined);
            assert.equal(replies.get(id).content[0].text, 'recorded response');
        }
        assert.equal(replies.get(2).isError, true);
        assert.match(replies.get(2).content[0].text, /projectName.*expected "sf7-validation".*wrong-project/);
        assert.equal(replies.get(3).isError, true);
        assert.match(replies.get(3).content[0].text, /missing argument 'typeName'.*any string/);
        assert.equal(replies.get(4).isError, true);
        assert.match(replies.get(4).content[0].text, /typeName.*expected any string.*42/);
        assert.equal(replies.get(5).isError, true);
        assert.match(replies.get(5).content[0].text, /project.*spring-boot.*spring-framework.*spring-data-jpa/);
        assert.equal(replies.get(7).isError, true);
        assert.match(replies.get(7).content[0].text, /unexpected argument 'unexpected'/);
    } finally {
        rmSync(dir, { recursive: true, force: true });
    }
});

test('the mock MCP server rejects tool names that could traverse out of its mock directory', (t) => {
    const server = join(here, '..', 'evals', 'mock-mcp-server.mjs');
    const result = spawnSync(process.execPath, [server], {
        encoding: 'utf8',
        input: `${JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name: '../../etc/passwd', arguments: {} } })}\n`,
        env: { ...process.env, EVAL_MOCK_DIRS: join(here, 'fixtures') },
    });
    if (result.error?.code === 'EPERM') {
        t.skip('sandbox denies child process creation');
        return;
    }
    assert.equal(result.status, 0, result.stderr);
    const reply = JSON.parse(result.stdout.trim());
    assert.equal(reply.result.isError, true);
    assert.equal(reply.result.content[0].text, 'invalid tool name');
});

test('Copilot eval tool graders honor positive and negative occurrence bounds', () => {
    const trace = [
        { tool: 'spring-tools-mcp-getProjectList', input: '{}' },
        { tool: 'skill', input: '{"skill":"spring-tools:validate"}' },
    ];
    assert.equal(countToolMatches({ tool: 'mcp__plugin_spring-tools_spring-tools-mcp__getProjectList' }, trace), 1);
    assert.equal(toolGradePasses({ type: 'tool_used', tool: 'mcp__plugin_spring-tools_spring-tools-mcp__getProjectList' }, trace), true);
    assert.equal(toolGradePasses({ type: 'tool_used', tool: 'Skill', min: 0, max: 0 }, trace), false);
    assert.equal(toolGradePasses({ type: 'tool_used', tool: 'Skill', input_match: 'nope', min: 0, max: 0 }, trace), true);
    assert.equal(toolGradePasses({ type: 'tool_used', tool: 'Skill', min: 2, max: 3 }, trace), false);
});

test('Copilot evals select custom agents using the plugin-qualified, file-derived ID', () => {
    assert.equal(copilotAgentId('spring-reviewer'), 'spring-tools:spring-reviewer');
    assert.equal(copilotAgentId('spring-tools:spring-reviewer'), 'spring-tools:spring-reviewer');
    assert.equal(copilotAgentId('spring-reviewer --evil'), undefined);
});

test('generated reviewer adapters are current', () => {
    const result = spawnSync(process.execPath, [join(repoRoot, 'agent-plugins/tools/sync-agent-adapters.mjs'), '--check'], { encoding: 'utf8' });
    assert.equal(result.status, 0, result.stderr);
});
