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
package org.springframework.ide.vscode.boot.java.utils.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.ide.vscode.boot.app.SpringSymbolIndex;
import org.springframework.ide.vscode.boot.bootiful.BootLanguageServerTest;
import org.springframework.ide.vscode.boot.bootiful.IndexerTestConf;
import org.springframework.ide.vscode.boot.index.SpringMetamodelIndex;
import org.springframework.ide.vscode.boot.java.stereotypes.StereotypeClassElement;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.protocol.spring.Bean;
import org.springframework.ide.vscode.project.harness.BootLanguageServerHarness;
import org.springframework.ide.vscode.project.harness.ProjectsHarness;
import org.springframework.test.context.junit.jupiter.SpringExtension;

/**
 * Types annotated with Spring AOT's {@code @Generated} are left out of the index (and therefore
 * out of the structure view, symbols and beans) unless the exclusion is turned off.
 *
 * @author Martin Lippert
 */
@ExtendWith(SpringExtension.class)
@BootLanguageServerTest
@Import(IndexerTestConf.class)
public class GeneratedSourcesIndexingTest {

	private static final String GENERATED_TYPE = "example.application.SampleController__GeneratedConfig";

	private static final String GENERATED_SOURCE = """
			package example.application;

			import org.springframework.aot.generate.Generated;
			import org.springframework.context.annotation.Bean;
			import org.springframework.context.annotation.Configuration;

			@Generated
			@Configuration
			public class SampleController__GeneratedConfig {

				@Bean
				public String generatedBean() {
					return "generated";
				}

			}
			""";

	@Autowired private BootLanguageServerHarness harness;
	@Autowired private JavaProjectFinder projectFinder;
	@Autowired private SpringSymbolIndex indexer;
	@Autowired private SpringMetamodelIndex springIndex;

	private Path generatedFile;
	private String generatedDocUri;

	@BeforeEach
	public void setup() throws Exception {
		harness.intialize(null);

		File directory = new File(ProjectsHarness.class.getResource("/test-projects/test-stereotypes-support/").toURI());
		projectFinder.find(new TextDocumentIdentifier(directory.toURI().toString())).get();
		indexer.waitOperation().get(5, TimeUnit.SECONDS);

		generatedFile = directory.toPath().resolve("src/main/java/example/application/SampleController__GeneratedConfig.java");
		generatedDocUri = generatedFile.toUri().toASCIIString();

		Files.writeString(generatedFile, GENERATED_SOURCE);
		indexer.createDocument(generatedDocUri).get(5, TimeUnit.SECONDS);
	}

	@AfterEach
	public void tearDown() throws Exception {
		// the language server (and its settings) is discarded after every test, the file in the shared test project is not
		Files.deleteIfExists(generatedFile);
	}

	@Test
	void testGeneratedTypeExcludedByDefault() throws Exception {
		assertEquals(0, springIndex.getBeansOfDocument(generatedDocUri).length);
		assertEquals(0, indexer.getSymbols(generatedDocUri).size());
		assertFalse(containsStereotypeElement(GENERATED_TYPE));

		// the regular types of the project are still indexed
		assertTrue(containsStereotypeElement("example.application.SampleController"));
	}

	@Test
	void testGeneratedTypeIncludedWhenExclusionIsTurnedOff() throws Exception {
		setExcludeGeneratedSources(false);

		List<String> beanNames = Arrays.stream(springIndex.getBeansOfDocument(generatedDocUri)).map(Bean::getName).toList();
		assertTrue(beanNames.contains("generatedBean"), "beans: " + beanNames);
		assertTrue(containsStereotypeElement(GENERATED_TYPE));

		// and excluded again when the exclusion gets turned back on
		setExcludeGeneratedSources(true);

		assertEquals(0, springIndex.getBeansOfDocument(generatedDocUri).length);
		assertFalse(containsStereotypeElement(GENERATED_TYPE));
	}

	private void setExcludeGeneratedSources(boolean exclude) throws Exception {
		harness.changeConfiguration("{\"boot-java\": {\"exclude-generated-sources\": {\"on\": " + exclude + "}}}");
		indexer.waitOperation().get(10, TimeUnit.SECONDS);
	}

	private boolean containsStereotypeElement(String type) {
		return springIndex.getNodesOfType(StereotypeClassElement.class).stream()
				.anyMatch(element -> type.equals(element.getType()));
	}

}
