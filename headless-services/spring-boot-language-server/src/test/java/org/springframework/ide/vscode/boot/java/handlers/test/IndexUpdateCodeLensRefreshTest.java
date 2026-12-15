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
package org.springframework.ide.vscode.boot.java.handlers.test;

import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Set;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ide.vscode.boot.app.SpringSymbolIndex;
import org.springframework.ide.vscode.boot.java.handlers.IndexUpdateCodeLensRefresh;
import org.springframework.ide.vscode.commons.languageserver.util.SimpleLanguageServer;
import org.springframework.ide.vscode.commons.languageserver.util.SimpleWorkspaceService;
import org.springframework.ide.vscode.commons.protocol.STS4LanguageClient;

/**
 * When {@link IndexUpdateCodeLensRefresh} asks the client to refresh its code lenses after the
 * Spring index got updated.
 *
 * @author Martin Lippert
 */
public class IndexUpdateCodeLensRefreshTest {

	/** Longer than the debounce delay, with some headroom for a busy build machine. */
	private static final long WAIT_MILLIS = 1500;

	private STS4LanguageClient client;
	private SimpleWorkspaceService workspaceService;
	private Consumer<Set<String>> indexUpdated;
	private Runnable shutdown;

	private IndexUpdateCodeLensRefresh refresh;

	@BeforeEach
	@SuppressWarnings("unchecked")
	void setup() {
		client = mock(STS4LanguageClient.class);

		workspaceService = mock(SimpleWorkspaceService.class);
		when(workspaceService.supportsCodeLensRefresh()).thenReturn(true);

		SimpleLanguageServer server = mock(SimpleLanguageServer.class);
		when(server.getClient()).thenReturn(client);
		when(server.getWorkspaceService()).thenReturn(workspaceService);

		SpringSymbolIndex index = mock(SpringSymbolIndex.class);

		refresh = new IndexUpdateCodeLensRefresh(server, index);

		ArgumentCaptor<Consumer<Set<String>>> listener = ArgumentCaptor.forClass(Consumer.class);
		verify(index).onUpdate(listener.capture());
		indexUpdated = listener.getValue();

		ArgumentCaptor<Runnable> shutdownHandler = ArgumentCaptor.forClass(Runnable.class);
		verify(server).onShutdown(shutdownHandler.capture());
		shutdown = shutdownHandler.getValue();
	}

	@AfterEach
	void tearDown() {
		shutdown.run();
	}

	@Test
	void aBurstOfIndexUpdatesRefreshesOnce() {
		refresh.refreshWhen(() -> true);

		for (int i = 0; i < 5; i++) {
			indexUpdated.accept(Set.of());
		}

		verify(client, after(WAIT_MILLIS).times(1)).refreshCodeLenses();
	}

	/**
	 * Several code lens providers share the refresh - turned on for one of them is enough, and the
	 * refresh is still a single one.
	 */
	@Test
	void refreshesWhenAnyConditionHolds() {
		refresh.refreshWhen(() -> false);
		refresh.refreshWhen(() -> true);
		refresh.refreshWhen(() -> true);

		indexUpdated.accept(Set.of());

		verify(client, after(WAIT_MILLIS).times(1)).refreshCodeLenses();
	}

	@Test
	void noRefreshWhenNoConditionHolds() {
		refresh.refreshWhen(() -> false);

		indexUpdated.accept(Set.of());

		verify(client, after(WAIT_MILLIS).never()).refreshCodeLenses();
	}

	@Test
	void noRefreshWhenTheClientDoesNotSupportIt() {
		when(workspaceService.supportsCodeLensRefresh()).thenReturn(false);
		refresh.refreshWhen(() -> true);

		indexUpdated.accept(Set.of());

		verify(client, after(WAIT_MILLIS).never()).refreshCodeLenses();
	}

}
