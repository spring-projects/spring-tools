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

const os = require('os');
const path = require('path');

/**
 * Persistent data shared by the installer and launcher, in host-precedence order.
 * @param {{env?: NodeJS.ProcessEnv, home?: string}} [options]
 */
function resolveDataDir({ env = process.env, home = os.homedir() } = {}) {
    return path.resolve(env.SPRING_TOOLS_DATA_DIR || env.CLAUDE_PLUGIN_DATA || env.PLUGIN_DATA || path.join(home, '.spring-tools', 'data'));
}

module.exports = { resolveDataDir };
