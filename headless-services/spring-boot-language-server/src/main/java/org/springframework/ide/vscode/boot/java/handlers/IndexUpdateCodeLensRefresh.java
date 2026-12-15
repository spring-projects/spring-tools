/*******************************************************************************
 * Copyright (c) 2026 Broadcom, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Broadcom, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.java.handlers;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.springframework.ide.vscode.boot.app.SpringSymbolIndex;
import org.springframework.ide.vscode.commons.languageserver.util.SimpleLanguageServer;

/**
 * Asks the client to refresh its code lenses once the Spring index got updated - for code lenses
 * that show data the index collected from other files than the one they are shown in (e.g. the web
 * config of a controller, or the listeners of an event). The index gets updated asynchronously, so
 * without a refresh these code lenses would show what the index knew when the client last asked.
 * <p>
 * Indexing can complete many times in short succession (e.g. saving several files in a row, or a
 * burst of file-watcher events from a branch switch), so the actual refresh request is debounced to
 * collapse a burst of updates into a single refresh - also across the code lens providers sharing
 * this.
 *
 * @author Martin Lippert
 */
public class IndexUpdateCodeLensRefresh {

	private static final long REFRESH_DEBOUNCE_MILLIS = 500;

	private final SimpleLanguageServer server;
	private final List<BooleanSupplier> conditions = new CopyOnWriteArrayList<>();

	private final ScheduledExecutorService refreshScheduler = Executors.newSingleThreadScheduledExecutor(
			r -> new Thread(r, "IndexUpdateCodeLensRefresh"));
	private ScheduledFuture<?> pendingRefresh;

	public IndexUpdateCodeLensRefresh(SimpleLanguageServer server, SpringSymbolIndex springSymbolIndex) {
		this.server = server;

		springSymbolIndex.onUpdate(v -> {
			if (isRefreshNeeded() && server.getWorkspaceService().supportsCodeLensRefresh()) {
				scheduleCodeLensRefresh();
			}
		});
		server.onShutdown(refreshScheduler::shutdownNow);
	}

	/**
	 * Refresh the code lenses after an index update as long as the given condition holds - typically
	 * whether the code lenses of the caller are turned on.
	 */
	public void refreshWhen(BooleanSupplier condition) {
		conditions.add(condition);
	}

	private boolean isRefreshNeeded() {
		return conditions.stream().anyMatch(BooleanSupplier::getAsBoolean);
	}

	private synchronized void scheduleCodeLensRefresh() {
		// Cancel the previous, still pending request to debounce the refresh.
		if (pendingRefresh != null) {
			pendingRefresh.cancel(false);
		}
		pendingRefresh = refreshScheduler.schedule(() -> server.getClient().refreshCodeLenses(),
				REFRESH_DEBOUNCE_MILLIS, TimeUnit.MILLISECONDS);
	}

}
