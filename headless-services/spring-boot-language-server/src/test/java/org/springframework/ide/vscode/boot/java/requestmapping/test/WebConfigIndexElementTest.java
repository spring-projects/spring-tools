/*******************************************************************************
 * Copyright (c) 2025, 2026 Broadcom, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Broadcom, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.java.requestmapping.test;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.index.cache.IndexGsonTypeFactories;
import org.springframework.ide.vscode.boot.java.requestmapping.WebConfigIndexElement;
import org.springframework.ide.vscode.boot.java.requestmapping.WebConfigIndexElement.ConfigType;
import org.springframework.ide.vscode.commons.protocol.spring.SpringIndexElement;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

public class WebConfigIndexElementTest {

	@Test
	void parserDefault() {
		WebConfigIndexElement webConfigElement = new WebConfigIndexElement(ConfigType.WEB_CONFIG, "WebConfig", "path", null, List.of(), List.of(), null, null);
		assertEquals(WebConfigIndexElement.DEFAULT_VERSION_PARSER, webConfigElement.getVersionParser());
	}

	@Test
	void classNameSurvivesIndexCacheRoundTrip() {
		Location location = new Location("file:///WebConfig.java", new Range(new Position(1, 0), new Position(1, 9)));
		WebConfigIndexElement original = new WebConfigIndexElement.Builder(ConfigType.WEB_CONFIG).className("org.test.WebConfig").buildFor(location);

		Gson gson = new GsonBuilder()
				.registerTypeAdapterFactory(IndexGsonTypeFactories.springIndexElements())
				.registerTypeAdapterFactory(IndexGsonTypeFactories.pathPrefixPredicates())
				.create();
		WebConfigIndexElement restored = (WebConfigIndexElement) gson.fromJson(gson.toJson(original, SpringIndexElement.class), SpringIndexElement.class);

		assertEquals("org.test.WebConfig", restored.getClassName());
	}

	@Test
	void noClassNameForPropertiesConfig() {
		assertNull(new WebConfigIndexElement.Builder(ConfigType.PROPERTIES).buildFor(null).getClassName());
	}

}
