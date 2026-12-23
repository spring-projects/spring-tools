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
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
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

	private static final String IN_GENERATED_FOLDER_TYPE = "example.application.generated.InGeneratedFolder";

	private static final String IN_GENERATED_FOLDER_SOURCE = """
			package example.application.generated;

			import org.springframework.context.annotation.Bean;
			import org.springframework.context.annotation.Configuration;

			@Configuration
			public class InGeneratedFolder {

				@Bean
				public String folderBean() {
					return "folder";
				}

			}
			""";

	@Autowired private BootLanguageServerHarness harness;
	@Autowired private JavaProjectFinder projectFinder;
	@Autowired private SpringSymbolIndex indexer;
	@Autowired private SpringMetamodelIndex springIndex;

	private Path generatedFile;
	private String generatedDocUri;
	private Path inGeneratedFolderFile;
	private final List<Path> additionalFiles = new ArrayList<>();
	private String inGeneratedFolderDocUri;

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

		inGeneratedFolderFile = directory.toPath().resolve("src/main/java/example/application/generated/InGeneratedFolder.java");
		inGeneratedFolderDocUri = inGeneratedFolderFile.toUri().toASCIIString();

		Files.createDirectories(inGeneratedFolderFile.getParent());
		Files.writeString(inGeneratedFolderFile, IN_GENERATED_FOLDER_SOURCE);
		indexer.createDocument(inGeneratedFolderDocUri).get(5, TimeUnit.SECONDS);
	}

	@AfterEach
	public void tearDown() throws Exception {
		// the language server (and its settings) is discarded after every test, the file in the shared test project is not
		Files.deleteIfExists(generatedFile);
		Files.deleteIfExists(inGeneratedFolderFile);
		for (Path file : additionalFiles) {
			Files.deleteIfExists(file);
		}
		Files.deleteIfExists(inGeneratedFolderFile.getParent());
	}

	@Test
	void testSourcesInGeneratedFoldersExcludedByDefault() throws Exception {
		assertEquals(0, springIndex.getBeansOfDocument(inGeneratedFolderDocUri).length);
		assertEquals(0, indexer.getSymbols(inGeneratedFolderDocUri).size());
		assertFalse(containsStereotypeElement(IN_GENERATED_FOLDER_TYPE));
	}

	@Test
	void testExcludedPathsFollowThePatternsSetting() throws Exception {
		setExcludePatterns("[]");

		List<String> beanNames = Arrays.stream(springIndex.getBeansOfDocument(inGeneratedFolderDocUri)).map(Bean::getName).toList();
		assertTrue(beanNames.contains("folderBean"), "beans: " + beanNames);
		assertTrue(containsStereotypeElement(IN_GENERATED_FOLDER_TYPE));

		setExcludePatterns("[\"src/main/java/example/application/generated/**\"]");

		assertEquals(0, springIndex.getBeansOfDocument(inGeneratedFolderDocUri).length);
		assertFalse(containsStereotypeElement(IN_GENERATED_FOLDER_TYPE));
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

	@Test
	void testFilesThatDependOnAnExcludedFileAreIndexedAgainWhenItChanges() throws Exception {
		Path generatedPaths = inGeneratedFolderFile.resolveSibling("GeneratedPaths.java");
		Path controller = generatedFile.resolveSibling("UsesGeneratedPaths.java");

		writeAndIndex(generatedPaths, pathsSource("example.application.generated", "GeneratedPaths", "/one"));
		writeAndIndex(controller, controllerSource("example.application", "UsesGeneratedPaths", "example.application.generated.GeneratedPaths"));
		assertTrue(hasMapping(controller, "/one"));

		writeAndIndex(generatedPaths, pathsSource("example.application.generated", "GeneratedPaths", "/two"));
		assertTrue(hasMapping(controller, "/two"));
		assertFalse(hasMapping(controller, "/one"));

		// the excluded file itself is still not indexed
		assertFalse(containsStereotypeElement("example.application.generated.GeneratedPaths"));
	}

	@Test
	void testExcludedFileStaysOutOfTheIndexWhenAFileItDependsOnChanges() throws Exception {
		Path paths = generatedFile.resolveSibling("RegularPaths.java");
		Path controller = inGeneratedFolderFile.resolveSibling("ExcludedController.java");

		setExcludePatterns("[]");
		writeAndIndex(paths, pathsSource("example.application", "RegularPaths", "/one"));
		writeAndIndex(controller, controllerSource("example.application.generated", "ExcludedController", "example.application.RegularPaths"));
		assertTrue(hasMapping(controller, "/one"));

		setExcludePatterns("[\"**/generated/**\"]");
		assertFalse(hasMapping(controller, "/one"));

		writeAndIndex(paths, pathsSource("example.application", "RegularPaths", "/two"));
		assertFalse(hasMapping(controller, "/two"));
		assertEquals(0, springIndex.getBeansOfDocument(controller.toUri().toASCIIString()).length);
	}

	private void writeAndIndex(Path file, String source) throws Exception {
		boolean isNew = !additionalFiles.contains(file);
		if (isNew) {
			additionalFiles.add(file);
		}

		Files.writeString(file, source);
		if (!isNew) {
			// make sure that the change is seen as one, even within the resolution of the timestamps
			Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5000));
		}
		indexer.updateDocuments(new String[] { file.toUri().toASCIIString() }, "test").get(10, TimeUnit.SECONDS);
	}

	private boolean hasMapping(Path file, String path) {
		return indexer.getSymbols(file.toUri().toASCIIString()).stream().anyMatch(symbol -> symbol.getName().contains("@" + path + " "));
	}

	private static String pathsSource(String packageName, String name, String path) {
		return """
				package %s;

				public class %s {
					public static final String PATH = "%s";
				}
				""".formatted(packageName, name, path);
	}

	private static String controllerSource(String packageName, String name, String pathsType) {
		return """
				package %s;

				import org.springframework.web.bind.annotation.GetMapping;
				import org.springframework.web.bind.annotation.RestController;

				@RestController
				public class %s {
					@GetMapping(%s.PATH)
					public String get() {
						return "";
					}
				}
				""".formatted(packageName, name, pathsType);
	}

	private void setExcludeGeneratedSources(boolean exclude) throws Exception {
		harness.changeConfiguration("{\"boot-java\": {\"exclude-generated-sources\": {\"on\": " + exclude + "}}}");
		indexer.waitOperation().get(10, TimeUnit.SECONDS);
	}

	private void setExcludePatterns(String patterns) throws Exception {
		harness.changeConfiguration("{\"boot-java\": {\"exclude-generated-sources\": {\"patterns\": " + patterns + "}}}");
		indexer.waitOperation().get(10, TimeUnit.SECONDS);
	}

	private boolean containsStereotypeElement(String type) {
		return springIndex.getNodesOfType(StereotypeClassElement.class).stream()
				.anyMatch(element -> type.equals(element.getType()));
	}

}
