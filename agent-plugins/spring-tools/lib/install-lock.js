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
const { randomUUID } = require('crypto');

const LOCK_STALE_MS = 30 * 60 * 1000;
const LOCK_WAIT_MAX_MS = 20 * 60 * 1000;
const LOCK_POLL_MS = 500;

/**
 * @param {unknown} error
 * @returns {string | undefined}
 */
function errorCode(error) {
    return typeof error === 'object' && error !== null && 'code' in error && typeof error.code === 'string'
        ? error.code
        : undefined;
}

/**
 * @param {number} ms
 * @returns {Promise<void>}
 */
function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
}

/**
 * Unlinks a lock only while it still has the exact contents observed by its owner or stale-lock
 * recoverer. In particular, an old release callback must never remove a replacement lock.
 * @param {string} lockPath
 * @param {string} ownedContents
 * @returns {boolean} whether this call removed the lock
 */
function unlinkOwnedLock(lockPath, ownedContents) {
    try {
        if (fs.readFileSync(lockPath, 'utf8') !== ownedContents) {
            return false;
        }
        fs.unlinkSync(lockPath);
        return true;
    } catch (error) {
        if (errorCode(error) === 'ENOENT') {
            return false;
        }
        throw error;
    }
}

/** @param {number} pid */
function ownerIsAlive(pid) {
    try {
        process.kill(pid, 0);
        return true;
    } catch (error) {
        if (errorCode(error) === 'EPERM') return true;
        if (errorCode(error) === 'ESRCH') return false;
        throw error;
    }
}

/**
 * A nonempty directory cannot be replaced by rename. Its unique child lets multiple
 * waiters reap a dead recoverer without ever unlinking the next recoverer's marker.
 * @param {string} directory
 * @param {string | undefined} marker
 */
function removeRecoveryClaim(directory, marker) {
    if (marker) {
        fs.rmSync(path.join(directory, marker), { force: true });
    }
    try {
        fs.rmdirSync(directory);
    } catch (error) {
        if (!['ENOENT', 'ENOTEMPTY', 'EEXIST'].includes(errorCode(error) ?? '')) throw error;
    }
}

/**
 * Serialize the content check and unlink across stale-lock recoverers. Ordinary
 * installers continue using the same lock file as earlier plugin releases.
 * @param {string} lockPath
 * @param {string} observedContents
 */
function recoverStaleLock(lockPath, observedContents) {
    const directory = lockPath + '.recovery';
    const marker = process.pid + '-' + randomUUID();
    const staging = directory + '.' + marker;
    fs.mkdirSync(staging);
    try {
        fs.writeFileSync(path.join(staging, marker), '');
        try {
            fs.renameSync(staging, directory);
        } catch (error) {
            if (!['EEXIST', 'ENOTEMPTY', 'EPERM', 'EACCES'].includes(errorCode(error) ?? '')) throw error;
            let entries;
            try {
                entries = fs.readdirSync(directory);
            } catch (readError) {
                if (errorCode(readError) === 'ENOENT') return false;
                throw readError;
            }
            const [owner] = entries;
            if (!owner || (entries.length === 1 && /^\d+-[a-f0-9-]+$/.test(owner)
                    && !ownerIsAlive(Number(owner.split('-')[0])))) {
                removeRecoveryClaim(directory, owner);
            }
            return false;
        }
        try {
            return unlinkOwnedLock(lockPath, observedContents);
        } finally {
            removeRecoveryClaim(directory, marker);
        }
    } finally {
        fs.rmSync(staging, { recursive: true, force: true });
    }
}

/**
 * Creates <jar>.lock exclusively; waits while another installer holds it, breaks stale locks.
 * @param {string} lockPath
 */
async function acquireLock(lockPath) {
    const started = Date.now();
    for (;;) {
        const ownedContents = `${process.pid} ${randomUUID()} ${new Date().toISOString()} ${os.hostname()}\n`;
        try {
            fs.writeFileSync(lockPath, ownedContents, { flag: 'wx' });
            return () => { try { unlinkOwnedLock(lockPath, ownedContents); } catch { /* already gone */ } };
        } catch (error) {
            if (errorCode(error) !== 'EEXIST') {
                throw error;
            }
        }
        try {
            const lock = fs.statSync(lockPath);
            const observedContents = fs.readFileSync(lockPath, 'utf8');
            const lockFields = observedContents.trim().split(/\s+/);
            const ownerPid = Number(lockFields[0]);
            const ownerHost = lockFields[3];
            if (ownerHost && ownerHost !== os.hostname()) {
                throw new Error(`Lock ${lockPath} belongs to host ${ownerHost}; shared install directories are not supported. Configure SPRING_TOOLS_DATA_DIR separately per host.`);
            }
            const hasOwnerPid = Number.isSafeInteger(ownerPid) && ownerPid > 0;
            const stale = hasOwnerPid ? !ownerIsAlive(ownerPid) : Date.now() - lock.mtimeMs > LOCK_STALE_MS;
            if (stale && recoverStaleLock(lockPath, observedContents)) {
                continue;
            }
        } catch (lockError) {
            if (errorCode(lockError) !== 'ENOENT') {
                throw lockError;
            }
        }
        if (Date.now() - started > LOCK_WAIT_MAX_MS) {
            throw new Error(`Gave up waiting for another installer holding ${lockPath}`);
        }
        await sleep(LOCK_POLL_MS);
    }
}

/**
 * @param {string} dir
 * @param {string} jarName
 */
function removeStalePartials(dir, jarName) {
    for (const entry of fs.readdirSync(dir)) {
        if (entry.startsWith(jarName) && entry.endsWith('.part')) {
            try { fs.unlinkSync(path.join(dir, entry)); } catch { /* best effort */ }
        }
    }
}

module.exports = { acquireLock, removeStalePartials };
