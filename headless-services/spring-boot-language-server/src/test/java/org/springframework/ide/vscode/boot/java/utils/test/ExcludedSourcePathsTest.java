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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.java.utils.ExcludedSourcePaths;
import org.springframework.ide.vscode.commons.java.IJavaProject;

/**
 * @author Martin Lippert
 */
public class ExcludedSourcePathsTest {

	private static final Path ROOT = Path.of("/workspace/my-generated-app").toAbsolutePath();

	private final IJavaProject project = mock(IJavaProject.class);
	private final ExcludedSourcePaths defaults = ExcludedSourcePaths.DEFAULT;

	ExcludedSourcePathsTest() {
		when(project.getLocationUri()).thenReturn(ROOT.toUri());
	}

	private boolean excluded(ExcludedSourcePaths paths, String relativePath) {
		return paths.matches(project, ROOT.resolve(relativePath));
	}

	@Test
	void defaultsExcludeBuildOutput() {
		assertTrue(excluded(defaults, "target/classes/p/A.java"));
		assertTrue(excluded(defaults, "target/generated-sources/annotations/p/A.java"));
		assertTrue(excluded(defaults, "build/generated/aotSources/p/A__BeanDefinitions.java"));
		assertTrue(excluded(defaults, "out/production/A.java"));
	}

	@Test
	void defaultsExcludeFoldersWithGeneratedInTheName() {
		assertTrue(excluded(defaults, "generated-src/p/A.java"));
		assertTrue(excluded(defaults, "src/main/generated/p/A.java"));
		assertTrue(excluded(defaults, "src/main/java/p/generated/A.java"));
		assertTrue(excluded(defaults, "src/main/openapi-generated-java/p/A.java"));
	}

	@Test
	void defaultsKeepRegularSources() {
		assertFalse(excluded(defaults, "src/main/java/p/A.java"));
		assertFalse(excluded(defaults, "src/test/java/p/ATest.java"));
		// only the folder names count, not the file name
		assertFalse(excluded(defaults, "src/main/java/p/GeneratedValueHolder.java"));
		// build output folders are anchored at the project root
		assertFalse(excluded(defaults, "src/main/java/p/build/A.java"));
		assertFalse(excluded(defaults, "src/main/java/p/target/A.java"));
	}

	@Test
	void projectLocationDoesNotCount() {
		// the project folder itself has "generated" in its name
		assertFalse(excluded(defaults, "src/main/java/A.java"));
	}

	@Test
	void patternThatMatchesAFolderExcludesItsContent() {
		ExcludedSourcePaths paths = new ExcludedSourcePaths(List.of("src/main/openapi"));
		assertTrue(excluded(paths, "src/main/openapi/p/A.java"));
		assertFalse(excluded(paths, "src/main/java/p/A.java"));
	}

	@Test
	void supportsGlobSyntax() {
		ExcludedSourcePaths paths = new ExcludedSourcePaths(List.of("src/*/gen/**", "**/{proto,thrift}/**/*.java", "a?/B.java"));
		assertTrue(excluded(paths, "src/main/gen/A.java"));
		assertFalse(excluded(paths, "src/main/x/gen/A.java"));
		assertTrue(excluded(paths, "proto/A.java"));
		assertTrue(excluded(paths, "src/thrift/p/A.java"));
		assertFalse(excluded(paths, "src/thrift/p/A.txt"));
		assertTrue(excluded(paths, "ab/B.java"));
		assertFalse(excluded(paths, "abc/B.java"));
	}

	@Test
	void matchingIsCaseSensitive() {
		assertFalse(excluded(defaults, "src/Generated/A.java"));
	}

	@Test
	void emptyListExcludesNothing() {
		assertFalse(excluded(new ExcludedSourcePaths(List.of()), "target/classes/A.java"));
		assertFalse(excluded(new ExcludedSourcePaths(List.of(" ", "")), "target/classes/A.java"));
	}

	@Test
	void matchesDocumentUris() {
		assertTrue(defaults.matches(project, ROOT.resolve("target/A.java").toUri().toString()));
		assertFalse(defaults.matches(project, ROOT.resolve("src/A.java").toUri().toString()));
		assertFalse(defaults.matches(project, "untitled:Untitled-1"));
	}

	@Test
	void filesOutsideOfTheProjectAreMatchedByTheirAbsolutePath() {
		assertTrue(defaults.matches(project, Path.of("/somewhere/else/generated/A.java")));
		assertFalse(defaults.matches(project, Path.of("/somewhere/else/A.java")));
	}

}
