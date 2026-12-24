/*******************************************************************************
 * Copyright (c) 2026 Broadcom, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *   Broadcom, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.java.lombok;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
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
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.protocol.spring.Bean;
import org.springframework.ide.vscode.commons.util.text.LanguageId;
import org.springframework.ide.vscode.languageserver.testharness.Editor;
import org.springframework.ide.vscode.project.harness.BootLanguageServerHarness;
import org.springframework.ide.vscode.project.harness.ProjectsHarness;
import org.springframework.test.context.junit.jupiter.SpringExtension;

/**
 * Regression tests for GitHub issue #2128:
 * Lombok-aware constructor injection completion.
 *
 * @author Broadcom
 */
@ExtendWith(SpringExtension.class)
@BootLanguageServerTest
@Import(IndexerTestConf.class)
public class LombokBeanCompletionRegressionTest {

	private static final String PROJECT_NAME = "test-lombok-indexing";

	@Autowired private BootLanguageServerHarness harness;
	@Autowired private JavaProjectFinder projectFinder;
	@Autowired private SpringMetamodelIndex springIndex;
	@Autowired private SpringSymbolIndex indexer;

	private File directory;
	private IJavaProject project;
	private Bean[] indexedBeans;
	private Bean someDependencyBean;

	@BeforeEach
	public void setup() throws Exception {
		harness.intialize(null);

		directory = new File(ProjectsHarness.class.getResource("/test-projects/" + PROJECT_NAME + "/").toURI());

		// Enable bean injection completion without configuring Lombok
		harness.changeConfiguration(Map.of(
					"boot-java",
					Map.of(
							"java", Map.of("completions", Map.of("inject-bean", true))
					)
			));

		String projectDir = directory.toURI().toString();
		project = projectFinder.find(new TextDocumentIdentifier(projectDir)).get();

		// Wait for indexing to complete
		CompletableFuture<Void> initProject = indexer.waitOperation();
		initProject.get(30, TimeUnit.SECONDS);

		// Save original indexed beans
		indexedBeans = springIndex.getBeansOfProject(project.getElementName());

		// Create the SomeDependency bean for testing with correct fully qualified name
		String tempJavaDocUri = directory.toPath().resolve("src/main/java/org/test/TestClass.java").toUri().toString();
		someDependencyBean = new Bean("someDependency", "com.example.lombok.SomeDependency",
					new Location(tempJavaDocUri, new Range(new Position(1, 1), new Position(1, 20))),
					null, null, null, false, "symbolLabel");

		// Seed the bean index to isolate completion behavior.
		springIndex.updateBeans(project.getElementName(), new Bean[] {someDependencyBean});
	}

	@AfterEach
	public void restoreIndexState() {
		this.springIndex.updateBeans(project.getElementName(), indexedBeans);
	}

	/**
	 * Regression Test 1: Lombok constructor injection
	 *
	 * Test that bean completion works correctly with @AllArgsConstructor annotated classes.
	 *
	 * The class has:
	 * - @AllArgsConstructor annotation (generates constructor with all non-initialized fields)
	 * - Two existing fields: 'publisher' (non-final, non-initialized) and 'initialized' (final with value)
	 * - Third dependency 'someDependency' to be injected via completion
	 *
	 * Expected: Completion should add the 'someDependency' field and parameter.
	 * The field should be added but NO explicit constructor should be created -
	 * Lombok will generate the constructor that includes the new field.
	 */
	@Test
	void lombokAllArgsConstructorCompletion() throws Exception {
		String content = """
					package com.example.lombok;

					import org.springframework.context.ApplicationEventPublisher;
					import org.springframework.stereotype.Service;

					import lombok.AllArgsConstructor;

					@Service
					@AllArgsConstructor
					public class AllArgsPublisher {

						private ApplicationEventPublisher publisher;

						private final String initialized = "initialized";

						public void publish() {
							someDep<*>
						}
					}
					""";

		Editor editor = harness.newEditor(LanguageId.JAVA, content,
					directory.toPath().resolve("src/main/java/com/example/lombok/AllArgsPublisher.java").toUri().toString());

		List<CompletionItem> completions = editor.getCompletions();

		// Verify SomeDependency is offered as a completion option
		assertTrue(completions.stream().anyMatch(c -> "someDependency".equals(c.getLabel())),
					"Expected 'someDependency' to be offered as a completion option");

		// Apply the completion
		CompletionItem selectedItem = completions.stream()
					.filter(c -> "someDependency".equals(c.getLabel()))
					.findFirst()
					.orElseThrow(() -> new AssertionError("someDependency completion not found"));

		editor.apply(selectedItem);
		String result = editor.getText();

		// Expected behavior: field is added at top, @AllArgsConstructor preserved, NO explicit constructor created
		// (Lombok will generate the constructor that includes the new field)
		String expected = """
					package com.example.lombok;

					import org.springframework.context.ApplicationEventPublisher;
					import org.springframework.stereotype.Service;

					import lombok.AllArgsConstructor;

					@Service
					@AllArgsConstructor
					public class AllArgsPublisher {

						private final SomeDependency someDependency;

						private ApplicationEventPublisher publisher;

						private final String initialized = "initialized";

						public void publish() {
							someDependency<*>
						}
					}
					""";

		assertEquals(expected, result,
					"Bug #2128: Bean completion should add field with @AllArgsConstructor preserved, NO explicit constructor");
	}

	/**
	 * Test that bean completion works with @Component and @AllArgsConstructor classes.
	 */
	@Test
	void componentAllArgsConstructorCompletion() throws Exception {
		String content = """
					package com.example.lombok;

					import org.springframework.context.ApplicationEventPublisher;
					import org.springframework.stereotype.Component;

					import lombok.AllArgsConstructor;

					@Component
					@AllArgsConstructor
					public class AllArgsPublisher {

						private ApplicationEventPublisher publisher;

						private final String initialized = "initialized";

						public void publish() {
							someDep<*>
						}
					}
					""";

		Editor editor = harness.newEditor(LanguageId.JAVA, content,
					directory.toPath().resolve("src/main/java/com/example/lombok/AllArgsPublisher.java").toUri().toString());

		List<CompletionItem> completions = editor.getCompletions();

		// Verify someDependency is offered
		assertTrue(completions.stream().anyMatch(c -> "someDependency".equals(c.getLabel())),
					"Expected 'someDependency' to be offered as a completion option");

		// Apply the completion and verify the result
		CompletionItem selectedItem = completions.stream()
					.filter(c -> "someDependency".equals(c.getLabel()))
					.findFirst()
					.orElseThrow(() -> new AssertionError("someDependency completion not found"));

		editor.apply(selectedItem);
		String result = editor.getText();

		// Expected behavior: field is added, @AllArgsConstructor preserved, NO explicit constructor
		String expected = """
					package com.example.lombok;

					import org.springframework.context.ApplicationEventPublisher;
					import org.springframework.stereotype.Component;

					import lombok.AllArgsConstructor;

					@Component
					@AllArgsConstructor
					public class AllArgsPublisher {

						private final SomeDependency someDependency;

						private ApplicationEventPublisher publisher;

						private final String initialized = "initialized";

						public void publish() {
							someDependency<*>
						}
					}
					""";

		assertEquals(expected, result,
					"Bug #2128: Bean completion should work correctly with @AllArgsConstructor classes - no explicit constructor");
	}

	@Test
	void editsDeclaredAutowiredConstructor() throws Exception {
		String content = """
					package com.example.lombok;

					import org.springframework.beans.factory.annotation.Autowired;
					import org.springframework.context.ApplicationEventPublisher;
					import org.springframework.stereotype.Component;

					import lombok.AllArgsConstructor;

					@Component
					@AllArgsConstructor
					public class AllArgsPublisher {

						private ApplicationEventPublisher publisher;

						public AllArgsPublisher(int legacyId) {
							throw new UnsupportedOperationException();
						}

						@Autowired
						public AllArgsPublisher() {
						}

						public void publish() {
							someDep<*>
						}
					}
					""";

		Editor editor = harness.newEditor(LanguageId.JAVA, content,
					directory.toPath().resolve("src/main/java/com/example/lombok/AllArgsPublisher.java").toUri().toString());

		String result = applyDependency(editor);
		assertTrue(result.contains("AllArgsPublisher(int legacyId)"), result);
		assertTrue(result.contains("AllArgsPublisher(SomeDependency someDependency)"), result);
		assertTrue(result.contains("this.someDependency = someDependency;"), result);
	}

	private String applyDependency(Editor editor) throws Exception {
		editor.apply(editor.getCompletions().stream()
				.filter(item -> "someDependency".equals(item.getLabel())).findFirst().orElseThrow());
		return editor.getText();
	}

	@Test
	void generatedAutowiredConstructorTakesPrecedence() throws Exception {
		assertFieldOnly("@lombok.RequiredArgsConstructor(onConstructor_ = @Autowired)\n@lombok.AllArgsConstructor");
	}

	@Test
	void builderGeneratesConstructor() throws Exception {
		assertFieldOnly("@lombok.Builder");
	}

	private void assertFieldOnly(String annotations) throws Exception {
		String content = """
				package com.example.lombok;

				import org.springframework.beans.factory.annotation.Autowired;
				import org.springframework.stereotype.Component;

				@Component
				%s
				public class AllArgsPublisher {
					private String name;

					public void publish() {
						someDep<*>
					}
				}
				""".formatted(annotations);
		Editor editor = harness.newEditor(LanguageId.JAVA, content,
				directory.toPath().resolve("src/main/java/com/example/lombok/AllArgsPublisher.java").toUri().toString());
		String result = applyDependency(editor);
		assertTrue(result.contains("private final SomeDependency someDependency;"), result);
		assertFalse(result.contains("AllArgsPublisher("), result);
	}

	@Test
	void lombokMixedUnannotatedConstructorSuppressesCompletion() throws Exception {
		String content = """
					package com.example.lombok;

					import org.springframework.context.ApplicationEventPublisher;
					import org.springframework.stereotype.Component;

					import lombok.AllArgsConstructor;

					@Component
					@AllArgsConstructor
					public class AllArgsPublisher {

						private ApplicationEventPublisher publisher;

						public AllArgsPublisher() {
						}

						public void publish() {
							someDep<*>
						}
					}
					""";

		Editor editor = harness.newEditor(LanguageId.JAVA, content,
					directory.toPath().resolve("src/main/java/com/example/lombok/AllArgsPublisher.java").toUri().toString());

		List<CompletionItem> completions = editor.getCompletions();

		assertFalse(completions.stream().anyMatch(c -> "someDependency".equals(c.getLabel())));
	}

	/**
	 * Test that @RequiredArgsConstructor works correctly with bean completion.
	 */
	@Test
	void lombokRequiredArgsConstructorCompletion() throws Exception {
		String content = """
					package com.example.lombok;

					import org.springframework.context.ApplicationEventPublisher;
					import org.springframework.stereotype.Component;

					import lombok.RequiredArgsConstructor;

					@Component
					@RequiredArgsConstructor
					public class RequiredArgsPublisher {

						private ApplicationEventPublisher publisher;

						private final String initialized = "initialized";

						public void publish() {
							someDep<*>
						}
					}
					""";

		Editor editor = harness.newEditor(LanguageId.JAVA, content,
					directory.toPath().resolve("src/main/java/com/example/lombok/RequiredArgsPublisher.java").toUri().toString());

		List<CompletionItem> completions = editor.getCompletions();

		// Verify someDependency is offered
		assertTrue(completions.stream().anyMatch(c -> "someDependency".equals(c.getLabel())),
					"Expected 'someDependency' to be offered as a completion option");

		// Apply the completion and verify the result
		CompletionItem selectedItem = completions.stream()
					.filter(c -> "someDependency".equals(c.getLabel()))
					.findFirst()
					.orElseThrow(() -> new AssertionError("someDependency completion not found"));

		editor.apply(selectedItem);
		String result = editor.getText();

		// Expected behavior: field is added, @RequiredArgsConstructor preserved, NO explicit constructor created
		String expected = """
					package com.example.lombok;

					import org.springframework.context.ApplicationEventPublisher;
					import org.springframework.stereotype.Component;

					import lombok.RequiredArgsConstructor;

					@Component
					@RequiredArgsConstructor
					public class RequiredArgsPublisher {

						private final SomeDependency someDependency;

						private ApplicationEventPublisher publisher;

						private final String initialized = "initialized";

						public void publish() {
							someDependency<*>
						}
					}
					""";

		assertEquals(expected, result,
					"Bug #2128: Bean completion should work correctly with @RequiredArgsConstructor - no explicit constructor");
	}

	/**
	 * Positive control for ordinary bean injection in same project.
	 * Distinguishes Lombok configuration problems from annotation-specific problems.
	 */
	@Test
	void ordinaryBeanCompletionWithoutLombokAnnotations() throws Exception {
		String content = """
					package com.example.lombok;

					import org.springframework.stereotype.Component;

					@Component
					public class PlainComponent {

						public void work() {
							some<*>
						}
					}
					""";

		Editor editor = harness.newEditor(LanguageId.JAVA, content,
					directory.toPath().resolve("src/main/java/com/example/lombok/PlainComponent.java").toUri().toString());

		List<CompletionItem> completions = editor.getCompletions();

		// Verify someDependency is offered
		assertTrue(completions.stream().anyMatch(c -> "someDependency".equals(c.getLabel())),
					"Expected 'someDependency' to be offered as a completion option");

		// Apply the completion
		CompletionItem selectedItem = completions.stream()
					.filter(c -> "someDependency".equals(c.getLabel()))
					.findFirst()
					.orElseThrow(() -> new AssertionError("someDependency completion not found"));

		editor.apply(selectedItem);
		String result = editor.getText();

		// Expected: field added, and explicit constructor created (since class has no Lombok annotations)
		String expected = """
					package com.example.lombok;

					import org.springframework.stereotype.Component;

					@Component
					public class PlainComponent {

						private final SomeDependency someDependency;

						PlainComponent(SomeDependency someDependency) {
							this.someDependency = someDependency;
						}

						public void work() {
							someDependency<*>
						}
					}
					""";

		assertEquals(expected, result,
					"Bean completion should work for ordinary beans");
	}

	/**
	 * Regression Test for GH-2128: @NoArgsConstructor suppresses completion.
	 *
	 * We conservatively suppress bean completion for ANY class with @NoArgsConstructor
	 * because injecting a new field would create signature conflicts with Lombok's
	 * generated no-args constructor.
	 *
	 * The class has:
	 * - @NoArgsConstructor annotation (no force attribute)
	 * - An uninitialized non-final field (publisher)
	 * - An initialized final field (initialized = "initialized")
	 *
	 * Expected: No bean completion should be offered.
	 */
	@Test
	void lombokNoArgsConstructorSuppressesCompletion() throws Exception {
		// Class with @NoArgsConstructor - completion should be suppressed
		String content = """
						package com.example.lombok;

						import org.springframework.context.ApplicationEventPublisher;
						import org.springframework.stereotype.Component;

						import lombok.NoArgsConstructor;

						@Component
						@NoArgsConstructor
						public class NoArgsPublisher {

							private ApplicationEventPublisher publisher;

							private final String initialized = "initialized";

							public void publish() {
								someDep<*>
							}
						}
						""";

		Editor editor = harness.newEditor(LanguageId.JAVA, content,
						directory.toPath().resolve("src/main/java/com/example/lombok/NoArgsPublisher.java").toUri().toString());

		List<CompletionItem> completions = editor.getCompletions();

		// No completions should be offered because we suppress for ANY @NoArgsConstructor
		assertFalse(completions.stream().anyMatch(c -> "someDependency".equals(c.getLabel())),
						"Expected 'someDependency' to NOT be offered when @NoArgsConstructor is present");
	}

	/**
	 * Regression Test for GH-2128: @NoArgsConstructor with force = true also suppresses completion.
	 *
	 * We conservatively suppress completion for ALL @NoArgsConstructor cases,
	 * regardless of the force attribute. This ensures we don't create conflicts
	 * with Lombok's generated no-args constructor.
	 *
	 * The class has:
	 * - @NoArgsConstructor(force = true) annotation
	 * - Zero existing fields (testing edge case)
	 *
	 * Expected: No bean completion should be offered.
	 */
	@Test
	void lombokNoArgsConstructorForceTrueSuppressesCompletion() throws Exception {
		// Class with @NoArgsConstructor(force = true) with zero existing fields
		String content = """
						package com.example.lombok;

						import org.springframework.stereotype.Component;

						import lombok.NoArgsConstructor;

						@Component
						@NoArgsConstructor(force = true)
						public class NoArgsPublisher {

							public void publish() {
								someDep<*>
							}
						}
						""";

		Editor editor = harness.newEditor(LanguageId.JAVA, content,
						directory.toPath().resolve("src/main/java/com/example/lombok/NoArgsPublisher.java").toUri().toString());

		List<CompletionItem> completions = editor.getCompletions();

		// No completions should be offered even with force=true
		assertFalse(completions.stream().anyMatch(c -> "someDependency".equals(c.getLabel())),
						"Expected 'someDependency' to NOT be offered when @NoArgsConstructor is present (even with force=true)");
	}
}
