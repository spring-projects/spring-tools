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
package org.springframework.ide.vscode.boot.java.requestmapping.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.List;

import org.eclipse.lsp4j.WorkspaceSymbol;
import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.java.livehover.v2.SpringProcessLiveData;
import org.springframework.ide.vscode.boot.java.livehover.v2.SpringProcessLiveDataProvider;
import org.springframework.ide.vscode.boot.java.requestmapping.LiveAppURLSymbolProvider;
import org.springframework.ide.vscode.project.harness.MockRequestMapping;
import org.springframework.ide.vscode.project.harness.SpringProcessLiveDataBuilder;

/**
 * @author Abd Alrahman Qaroot
 */
public class LiveAppURLSymbolProviderTest {

	@Test
	void locationUriOfPathWithUriTemplateIsValid() {
		assertSymbol("/{repository}/{id}/{property}", null,
				"http://127.0.0.1:8080/{repository}/{id}/{property}",
				"http://127.0.0.1:8080/%7Brepository%7D/%7Bid%7D/%7Bproperty%7D");
	}

	@Test
	void locationUriOfPatternPathIsValid() {
		assertSymbol("/files/{name:[a-z]+}/100%", "/",
				"http://127.0.0.1:8080//files/{name:[a-z]+}/100%",
				"http://127.0.0.1:8080//files/%7Bname:%5Ba-z%5D+%7D/100%25");
	}

	@Test
	void locationUriOfPlainPathIsUnchanged() {
		assertSymbol("/hello/**", null,
				"http://127.0.0.1:8080/hello/**",
				"http://127.0.0.1:8080/hello/**");
	}

	private void assertSymbol(String path, String contextPath, String expectedName, String expectedUri) {
		SpringProcessLiveData liveData = new SpringProcessLiveDataBuilder()
				.processID("22022")
				.processName("test")
				.urlScheme("http")
				.host("127.0.0.1")
				.port("8080")
				.contextPath(contextPath)
				.requestMappings(new MockRequestMapping().paths(path))
				.build();
		SpringProcessLiveDataProvider liveDataProvider = mock(SpringProcessLiveDataProvider.class);
		when(liveDataProvider.getLatestLiveData()).thenReturn(new SpringProcessLiveData[] { liveData });

		List<? extends WorkspaceSymbol> symbols = new LiveAppURLSymbolProvider(liveDataProvider).getSymbols("//");

		assertEquals(1, symbols.size());
		assertEquals(expectedName, symbols.get(0).getName());
		String uri = symbols.get(0).getLocation().getLeft().getUri();
		assertEquals(expectedUri, uri);
		assertEquals(expectedName.substring("http://127.0.0.1:8080".length()), URI.create(uri).getPath());
	}

}
