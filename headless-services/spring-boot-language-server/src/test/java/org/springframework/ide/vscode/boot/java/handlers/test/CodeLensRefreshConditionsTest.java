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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.function.BooleanSupplier;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ide.vscode.boot.app.BootJavaConfig;
import org.springframework.ide.vscode.boot.index.SpringMetamodelIndex;
import org.springframework.ide.vscode.boot.java.events.EventListenerCodeLensProvider;
import org.springframework.ide.vscode.boot.java.handlers.IndexUpdateCodeLensRefresh;
import org.springframework.ide.vscode.boot.java.requestmapping.WebConfigCodeLensProvider;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.languageserver.util.Settings;

import com.google.gson.JsonParser;

/**
 * The code lens providers sharing {@link IndexUpdateCodeLensRefresh} want their code lenses
 * refreshed after index updates only while they show any: turned on by their setting, and not
 * turned off by their feature flag.
 *
 * @author Martin Lippert
 */
public class CodeLensRefreshConditionsTest {

	@Test
	void eventListenerCodeLenses() {
		assertConditions("codelens-event-listeners-on-events", "event-listener-code-lens",
				(config, refresh) -> new EventListenerCodeLensProvider(mock(JavaProjectFinder.class), new SpringMetamodelIndex(), config, refresh));
	}

	@Test
	void webConfigCodeLenses() {
		assertConditions("codelens-web-configs-on-controller-classes", "web-config-code-lens",
				(config, refresh) -> new WebConfigCodeLensProvider(mock(JavaProjectFinder.class), new SpringMetamodelIndex(), config, refresh));
	}

	private interface ProviderFactory {
		Object create(BootJavaConfig config, IndexUpdateCodeLensRefresh refresh);
	}

	private static void assertConditions(String setting, String featureId, ProviderFactory factory) {
		BootJavaConfig config = new BootJavaConfig(null);
		BooleanSupplier condition = conditionOf(config, factory);

		Function<String, Boolean> conditionWith = json -> {
			config.handleConfigurationChange(new Settings(JsonParser.parseString(json)));
			return condition.getAsBoolean();
		};

		assertTrue(conditionWith.apply("""
				{"boot-java": {"java": {"%s": true}}}""".formatted(setting)));

		assertFalse(conditionWith.apply("""
				{"boot-java": {"java": {"%s": false}}}""".formatted(setting)));

		assertFalse(conditionWith.apply("""
				{"boot-java": {"java": {"%s": true}, "feature-flags": {"%s": false}}}""".formatted(setting, featureId)));
	}

	private static BooleanSupplier conditionOf(BootJavaConfig config, ProviderFactory factory) {
		IndexUpdateCodeLensRefresh refresh = mock(IndexUpdateCodeLensRefresh.class);
		factory.create(config, refresh);

		ArgumentCaptor<BooleanSupplier> condition = ArgumentCaptor.forClass(BooleanSupplier.class);
		verify(refresh).refreshWhen(condition.capture());
		return condition.getValue();
	}

}
