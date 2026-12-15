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
package org.springframework.ide.vscode.boot.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.app.BootJavaConfig.CodeLensSettings;
import org.springframework.ide.vscode.commons.languageserver.util.Settings;

import com.google.gson.JsonParser;

/**
 * {@link BootJavaConfig#getCodeLensSettings()}: what the code lenses get refreshed for when it
 * changes, since clients don't ask for them again on their own.
 *
 * @author Martin Lippert
 */
public class CodeLensSettingsConfigTest {

	private static CodeLensSettings codeLensSettingsOf(String json) {
		BootJavaConfig config = new BootJavaConfig(null);
		config.handleConfigurationChange(new Settings(json == null ? null : JsonParser.parseString(json)));
		return config.getCodeLensSettings();
	}

	@Test
	void eachCodeLensSettingIsPartOfIt() {
		assertEquals(new CodeLensSettings(false, false, false), codeLensSettingsOf(null));

		assertEquals(new CodeLensSettings(true, false, false), codeLensSettingsOf("""
				{"boot-java": {"java": {"codelens-over-query-methods": true}}}"""));
		assertEquals(new CodeLensSettings(false, true, false), codeLensSettingsOf("""
				{"boot-java": {"java": {"codelens-web-configs-on-controller-classes": true}}}"""));
		assertEquals(new CodeLensSettings(false, false, true), codeLensSettingsOf("""
				{"boot-java": {"java": {"codelens-event-listeners-on-events": true}}}"""));
	}

	@Test
	void otherSettingsDontChangeIt() {
		String codeLensSettings = """
				"codelens-over-query-methods": true, "codelens-web-configs-on-controller-classes": true, "codelens-event-listeners-on-events": true""";

		CodeLensSettings before = codeLensSettingsOf("{\"boot-java\": {\"java\": {" + codeLensSettings + "}}}");
		CodeLensSettings after = codeLensSettingsOf("{\"boot-java\": {\"java\": {" + codeLensSettings + ", \"beans-structure-tree\": true}}}");
		assertEquals(before, after);

		assertNotEquals(before, codeLensSettingsOf("""
				{"boot-java": {"java": {"codelens-over-query-methods": true, "codelens-web-configs-on-controller-classes": true}}}"""));
	}

}
