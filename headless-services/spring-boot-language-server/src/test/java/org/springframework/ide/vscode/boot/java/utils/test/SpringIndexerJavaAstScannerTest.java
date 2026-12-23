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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.java.handlers.SpringComponentIndexer;
import org.springframework.ide.vscode.boot.java.lombok.LombokSettings;
import org.springframework.ide.vscode.boot.java.reconcilers.ReconcilingIndex;
import org.springframework.ide.vscode.boot.java.utils.DocumentUtils;
import org.springframework.ide.vscode.boot.java.utils.QualifiedTypeName;
import org.springframework.ide.vscode.boot.java.utils.SourceJavaFile;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerJavaAstScanner;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerJavaContext;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerJavaDependencyTracker;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerJavaScanResult;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.reconcile.IProblemCollector;
import org.springframework.ide.vscode.commons.languageserver.reconcile.ReconcileProblem;

/**
 * Tests for {@link SpringIndexerJavaAstScanner}.
 *
 * @author Martin Lippert
 */
public class SpringIndexerJavaAstScannerTest {

	private static final String FILE = "/workspace/src/p/A.java";
	private static final String DOC_URI = "file:///workspace/src/p/A.java";

	private static final String AOT_GENERATED_TYPE = """
			package p;
			import org.springframework.aot.generate.Generated;
			@Generated
			public class A {
				public void method() {}
			}
			""";

	private final IProblemCollector noopProblems = new IProblemCollector() {
		@Override
		public void beginCollecting() {
		}

		@Override
		public void accept(ReconcileProblem problem) {
		}

		@Override
		public void endCollecting() {
		}
	};

	private final RecordingIndexer indexer = new RecordingIndexer();
	private boolean excludeGenerated = true;

	private SpringIndexerJavaDependencyTracker tracker;
	private IJavaProject project;
	private SpringIndexerJavaAstScanner scanner;

	@BeforeEach
	public void setUp() {
		tracker = new SpringIndexerJavaDependencyTracker();
		project = mock(IJavaProject.class);
		when(project.getElementName()).thenReturn("test-project");
		scanner = new SpringIndexerJavaAstScanner(new SpringComponentIndexer[] { indexer }, tracker,
				(ctx, idx) -> {
				}, () -> excludeGenerated);
	}

	@Test
	public void scanAST_withoutDependencyTracking_doesNotOverwriteTracker() {
		tracker.update(project, SourceJavaFile.of(FILE), Set.of(QualifiedTypeName.of("com.example.StaleDep")));

		scanner.scanAST(contextFor("package p; public class A {}"), false, new ReconcilingIndex(), false);

		assertTrue(tracker.getDependenciesForFile(project, FILE).contains(QualifiedTypeName.of("com.example.StaleDep")));
	}

	@Test
	public void scanAST_withDependencyTracking_replacesTrackerEntry() {
		tracker.update(project, SourceJavaFile.of(FILE), Set.of(QualifiedTypeName.of("com.example.StaleDep")));

		scanner.scanAST(contextFor("package p; public class A {}"), false, new ReconcilingIndex(), true);

		assertFalse(tracker.getDependenciesForFile(project, FILE).contains(QualifiedTypeName.of("com.example.StaleDep")));
	}

	@Test
	public void scanAST_skipsAotGeneratedTypeAndEverythingInside() {
		scan("""
				package p;
				import org.springframework.aot.generate.Generated;
				@Generated
				public class A {
					public void method() {}
					public static class Nested {
						public void nestedMethod() {}
					}
				}
				""");

		assertEquals(List.of(), indexer.indexed);
	}

	@Test
	public void scanAST_skipsAotGeneratedTypeWithFullyQualifiedOrWildcardImportedAnnotation() {
		scan("""
				package p;
				@org.springframework.aot.generate.Generated
				public class A {
					public void method() {}
				}
				""");
		scan("""
				package p;
				import org.springframework.aot.generate.*;
				@Generated
				public class A {
					public void method() {}
				}
				""");

		assertEquals(List.of(), indexer.indexed);
	}

	@Test
	public void scanAST_indexesAotGeneratedTypeWhenExclusionIsTurnedOff() {
		excludeGenerated = false;
		scan(AOT_GENERATED_TYPE);

		assertEquals(List.of("type A", "method method"), indexer.indexed);
	}

	@Test
	public void scanAST_skipsTypesWithOtherGeneratedAnnotations() {
		for (String marker : List.of("javax.annotation.processing.Generated", "javax.annotation.Generated",
				"jakarta.annotation.Generated", "lombok.Generated")) {
			indexer.indexed.clear();
			scan(AOT_GENERATED_TYPE.replace("org.springframework.aot.generate.Generated", marker));

			assertEquals(List.of(), indexer.indexed, marker);
		}
	}

	@Test
	public void scanAST_indexesTypesWithOtherGeneratedAnnotationsWhenExclusionIsTurnedOff() {
		excludeGenerated = false;
		scan(AOT_GENERATED_TYPE.replace("org.springframework.aot.generate.Generated", "javax.annotation.processing.Generated"));

		assertEquals(List.of("type A", "method method"), indexer.indexed);
	}

	@Test
	public void scanAST_indexesTypesWithUnrelatedGeneratedAnnotation() {
		scan(AOT_GENERATED_TYPE.replace("org.springframework.aot.generate.Generated", "com.acme.Generated"));

		assertEquals(List.of("type A", "method method"), indexer.indexed);
	}

	@Test
	public void scanAST_skipsOnlyTheAotGeneratedTypeInMixedFile() {
		scan("""
				package p;
				import org.springframework.aot.generate.Generated;
				public class A {
					public void method() {}
					@Generated
					public static class Nested {
						public void nestedMethod() {}
					}
				}
				""");

		assertEquals(List.of("type A", "method method"), indexer.indexed);
	}

	private void scan(String source) {
		scanner.scanAST(contextFor(source), false, new ReconcilingIndex(), true);
	}

	private SpringIndexerJavaContext contextFor(String source) {
		CompilationUnit cu = parse(source);
		SpringIndexerJavaScanResult result = new SpringIndexerJavaScanResult(project, new String[] { FILE });
		return new SpringIndexerJavaContext(project, cu, DOC_URI, FILE, 0L,
				DocumentUtils.createTempTextDocument(DOC_URI, source), null, noopProblems,
				new ArrayList<>(), true, true, result, LombokSettings.DISABLED);
	}

	private static CompilationUnit parse(String source) {
		ASTParser parser = ASTParser.newParser(AST.JLS25);
		parser.setKind(ASTParser.K_COMPILATION_UNIT);
		parser.setSource(source.toCharArray());
		parser.setResolveBindings(false);
		return (CompilationUnit) parser.createAST(null);
	}

	/**
	 * Records the declarations it is asked to index, in the order the scanner visits them.
	 */
	private static class RecordingIndexer implements SpringComponentIndexer {

		private final List<String> indexed = new ArrayList<>();

		@Override
		public void index(TypeDeclaration typeDeclaration, SpringIndexerJavaContext context) {
			indexed.add("type " + typeDeclaration.getName().getIdentifier());
		}

		@Override
		public void index(MethodDeclaration methodDeclaration, SpringIndexerJavaContext context) {
			indexed.add("method " + methodDeclaration.getName().getIdentifier());
		}
	}
}
