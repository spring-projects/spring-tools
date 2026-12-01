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
package org.springframework.ide.vscode.boot.java.placeholder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.apache.commons.io.FileUtils;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.ide.vscode.boot.app.SpringSymbolIndex;
import org.springframework.ide.vscode.boot.bootiful.BootLanguageServerTest;
import org.springframework.ide.vscode.boot.bootiful.IndexerTestConf;
import org.springframework.ide.vscode.boot.editor.harness.AdHocPropertyHarness;
import org.springframework.ide.vscode.boot.java.reconcilers.ReconcilingContext;
import org.springframework.ide.vscode.boot.java.utils.CompilationUnitCache;
import org.springframework.ide.vscode.boot.properties.reconcile.PropertyPlaceholderChecker;
import org.springframework.ide.vscode.boot.properties.reconcile.PropertyPlaceholderChecker.KeyLookup;
import org.springframework.ide.vscode.commons.Version;
import org.springframework.ide.vscode.commons.java.IClasspath;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.java.SpringProjectUtil;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.languageserver.reconcile.DiagnosticSeverityProvider;
import org.springframework.ide.vscode.commons.languageserver.reconcile.IProblemCollector;
import org.springframework.ide.vscode.commons.protocol.java.Classpath.CPE;
import org.springframework.ide.vscode.commons.util.UriUtil;
import org.springframework.ide.vscode.commons.util.text.LanguageId;
import org.springframework.ide.vscode.languageserver.testharness.Editor;
import org.springframework.ide.vscode.project.harness.BootLanguageServerHarness;
import org.springframework.ide.vscode.project.harness.ProjectsHarness;
import org.springframework.test.context.junit.jupiter.SpringExtension;

@ExtendWith(SpringExtension.class)
@BootLanguageServerTest
@Import(IndexerTestConf.class)
public class JdtPropertyPlaceholderReconcilerTest {

	private static final String UNRESOLVED = "has no default value and could not be found in the project's configuration";

	@Autowired
	private BootLanguageServerHarness harness;
	@Autowired
	private JavaProjectFinder projectFinder;
	@Autowired
	private AdHocPropertyHarness adHocProperties;
	@Autowired
	private SpringSymbolIndex indexer;

	private File directory;

	@BeforeEach
	public void setup() throws Exception {
		harness.intialize(null);

		directory = new File(ProjectsHarness.class.getResource("/test-projects/boot-mysql/").toURI());

		String projectDir = directory.toURI().toString();

		// trigger project creation
		projectFinder.find(new TextDocumentIdentifier(projectDir)).get();

		// the unresolved check is off by default
		harness.changeConfiguration("""
				{
				"spring-boot": {
					"ls": {
						"problem": {
							"boot2": {
								"JAVA_UNRESOLVED_PLACEHOLDER": "WARNING"
							}
						}
					}
				}
			}
			""");
	}

	private Editor newEditor(String body) throws Exception {
		String source = """
				package example.demo;

				import org.springframework.beans.factory.annotation.Value;
				import org.springframework.context.annotation.PropertySource;
				import org.springframework.scheduling.annotation.Scheduled;
				import org.springframework.web.bind.annotation.GetMapping;
				import org.springframework.web.bind.annotation.RequestMapping;

				public class A {
				""" + body + """
				}
				""";
		String docUri = directory.toPath().resolve("src/main/java/example/demo/A.java").toUri().toString();
		return harness.newEditor(LanguageId.JAVA, source, docUri);
	}

	@Test
	void unresolvedPlaceholderInValue() throws Exception {
		Editor editor = newEditor("""
					@Value("${db.url}")
					String url;
				""");
		editor.assertProblems("db.url|" + UNRESOLVED);
	}

	@Test
	void noProblems_definedKeys() throws Exception {
		adHocProperties.add("my.adhoc.key");
		Editor editor = newEditor("""
					@Value("${server.port}")
					int port;

					@Value("${my.adhoc.key}")
					String adhoc;

					@Value("${db.url:jdbc:h2:mem:test}")
					String withDefault;

					@Value("${random.int}")
					int random;

					@Value("${outer:${PID}}")
					String nested;

					@Value("plain text without placeholder")
					String plain;
				""");
		editor.assertProblems();
	}

	@Test
	void syntaxErrors() throws Exception {
		Editor editor = newEditor("""
					@Value("${db.url")
					String unclosed;

					@Value("${db url}")
					String space;
				""");
		editor.assertProblems(
				"${db.url|Placeholder is not closed",
				"url|Placeholder:");
	}

	@Test
	void placeholderInsideSpelIsLeftToTheSpelReconciler() throws Exception {
		Editor editor = newEditor("""
					@Value("#{${db.url}}")
					String spel;

					@Value("#{'${db.url}'.length()}-${db.other}")
					String mixed;
				""");
		editor.assertProblems("db.other|" + UNRESOLVED);
	}

	@Test
	void offsetsFollowEscapesInTheLiteral() throws Exception {
		Editor editor = newEditor("""
					@Value("a\\tb\\"c\\" ${db.url}")
					String escaped;
				""");
		editor.assertProblems("db.url|" + UNRESOLVED);
	}

	@Test
	void defaultValuePlaceholdersAreIgnoredBeforeBoot42() throws Exception {
		Editor editor = newEditor("""
					A(@org.springframework.boot.context.properties.bind.DefaultValue("${db.url}") String value) {}
				""");
		editor.assertProblems();
	}

	@Test
	void defaultValuePlaceholdersStartAtBoot42() {
		assertFalse(JdtPropertyPlaceholderReconciler.supportsDefaultValuePlaceholders(null));
		assertFalse(JdtPropertyPlaceholderReconciler.supportsDefaultValuePlaceholders(Version.parse("4.1.9")));
		assertFalse(JdtPropertyPlaceholderReconciler.supportsDefaultValuePlaceholders(Version.parse("4.2.0-M1")));
		assertTrue(JdtPropertyPlaceholderReconciler.supportsDefaultValuePlaceholders(Version.parse("4.2.0-M2")));
		assertTrue(JdtPropertyPlaceholderReconciler.supportsDefaultValuePlaceholders(Version.parse("4.2.0")));
	}

	@Test
	void defaultValuePlaceholderInsideSpelLikeTextIsChecked() throws Exception {
		String source = """
				package example.demo;

				import org.springframework.boot.context.properties.bind.DefaultValue;

				public class A {
					A(@DefaultValue("#{${db.url}}") String value) {}
				}
				""";
		var docUri = directory.toPath().resolve("src/main/java/example/demo/A.java").toUri();
		IJavaProject bindingProject = projectFinder.find(new TextDocumentIdentifier(docUri.toString())).get();
		CompilationUnit compilationUnit = CompilationUnitCache.parse2(source.toCharArray(), docUri.toString(), "A.java", bindingProject);

		IJavaProject bootProject = mock(IJavaProject.class);
		IClasspath classpath = mock(IClasspath.class);
		when(bootProject.getClasspath()).thenReturn(classpath);
		when(classpath.findBinaryLibraryByName(SpringProjectUtil.SPRING_BOOT))
				.thenReturn(Optional.of(CPE.binary("spring-boot-4.2.0.jar")));
		IProblemCollector problems = mock(IProblemCollector.class);
		ReconcilingContext context = new ReconcilingContext(docUri.toString(), problems, true, true, List.of(), null);
		PropertyPlaceholderChecker checker = mock(PropertyPlaceholderChecker.class);
		KeyLookup lookup = mock(KeyLookup.class);
		when(checker.lookupFor(bootProject)).thenReturn(lookup);
		var reconciler = new JdtPropertyPlaceholderReconciler(checker, mock(DiagnosticSeverityProvider.class));

		compilationUnit.accept(reconciler.createVisitor(bootProject, docUri, compilationUnit, context).orElseThrow());

		verify(checker).check(eq("#{${db.url}}"), any(), eq(lookup), eq(problems));
	}

	@Test
	void otherAnnotationsFromTheTable() throws Exception {
		Editor editor = newEditor("""
					@Scheduled(cron = "${app.cron}", zone = "${app.zone:UTC}")
					void cleanup() {}

					@Scheduled(fixedDelayString = "${app.delay}")
					void poll() {}

					@PropertySource({"classpath:fixed.properties", "${app.config.file}"})
					static class Config {}
				""");
		editor.assertProblems(
				"app.cron|" + UNRESOLVED,
				"app.delay|" + UNRESOLVED,
				"app.config.file|" + UNRESOLVED);
	}

	@Test
	void composedMappingIsCheckedOnce() throws Exception {
		Editor editor = newEditor("""
					@RequestMapping("${api.root}")
					static class Api {}

					@GetMapping("${api.base")
					void unclosed() {}

					@GetMapping(path = "${api.path}")
					void path() {}
				""");
		editor.assertProblems(
				"api.root|" + UNRESOLVED,
				"${api.base|Placeholder is not closed",
				"api.path|" + UNRESOLVED);
	}

	@Test
	void unlistedAttributeIsNotChecked() throws Exception {
		Editor editor = newEditor("""
					@Deprecated(since = "${not.checked}")
					String other;

					@PropertySource(name = "${not.resolved.by.spring}", value = "classpath:fixed.properties")
					static class Config {}
				""");
		editor.assertProblems();
	}

	@Test
	void propertyFileChangeReconcilesJavaFilesWithPlaceholders() throws Exception {
		indexer.waitOperation().get(5, TimeUnit.SECONDS);

		File javaFile = new File(directory, "src/main/java/example/demo/PropertyFileChange.java");
		File propertiesFile = new File(directory, "src/main/resources/application.properties");
		String javaUri = UriUtil.toUri(javaFile).toASCIIString();
		String propertiesUri = UriUtil.toUri(propertiesFile).toASCIIString();
		String source = """
				package example.demo;

				import org.springframework.beans.factory.annotation.Value;

				public class PropertyFileChange {
					@Value("${db.url}")
					String url;
				}
				""";

		try {
			FileUtils.writeStringToFile(javaFile, source, StandardCharsets.UTF_8);
			FileUtils.writeStringToFile(propertiesFile, "", StandardCharsets.UTF_8);

			// indexing the file reports the key as unresolved and marks the file
			indexer.updateDocument(javaUri, source, "test triggered").get(5, TimeUnit.SECONDS);
			List<Diagnostic> diagnostics = harness.getDiagnostics(javaUri).getDiagnostics();
			assertEquals(1, diagnostics.size());

			// the key is now defined, a change of application.properties brings the file back
			adHocProperties.add("db.url");
			FileUtils.writeStringToFile(propertiesFile, "db.url=jdbc:h2:mem:test\n", StandardCharsets.UTF_8);
			indexer.updateDocuments(new String[] {propertiesUri}, "test triggered").get(5, TimeUnit.SECONDS);

			diagnostics = harness.getDiagnostics(javaUri).getDiagnostics();
			assertEquals(0, diagnostics.size());
		}
		finally {
			FileUtils.deleteQuietly(javaFile);
			FileUtils.deleteQuietly(propertiesFile);
		}
	}

	@Test
	void maskSpelExpressionsKeepsLength() {
		assertEquals("       -${b}", JdtPropertyPlaceholderReconciler.maskSpelExpressions("#{${a}}-${b}"));
		assertEquals("             -${b}", JdtPropertyPlaceholderReconciler.maskSpelExpressions("#{'}' + ${a}}-${b}"));
		assertEquals("      ", JdtPropertyPlaceholderReconciler.maskSpelExpressions("#{${a}"));
		assertEquals("${a}", JdtPropertyPlaceholderReconciler.maskSpelExpressions("${a}"));
	}

}
