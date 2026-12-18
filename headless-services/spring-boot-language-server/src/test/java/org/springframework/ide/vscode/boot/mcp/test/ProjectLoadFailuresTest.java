/*******************************************************************************
 * Copyright (c) 2026 Broadcom
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Broadcom - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.mcp.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.mcp.ProjectInformation;
import org.springframework.ide.vscode.boot.mcp.ProjectInformation.Project;
import org.springframework.ide.vscode.boot.mcp.ProjectLookup;
import org.springframework.ide.vscode.commons.java.IClasspath;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;

/**
 * Build files and projects whose project model cannot be loaded, as reported by the MCP tools
 *
 * @author Martin Lippert
 */
public class ProjectLoadFailuresTest {

	private static final File BUILD_FILE = new File("/workspace/demo/build.gradle").getAbsoluteFile();
	private static final String REASON = "GradleException: Could not fetch model of type 'IdeaProject'";

	private final ProjectInformation projectInformation = new ProjectInformation(new ProjectLookup(new JavaProjectFinder() {

		@Override
		public Optional<IJavaProject> find(TextDocumentIdentifier doc) {
			return Optional.empty();
		}

		@Override
		public Collection<? extends IJavaProject> all() {
			return List.of();
		}

		@Override
		public Map<File, String> loadFailures() {
			return Map.of(BUILD_FILE, REASON);
		}
	}));

	@Test
	void projectListContainsBuildFileWhoseModelCannotBeLoaded() throws Exception {
		assertEquals(List.of(new Project(null, false, null, BUILD_FILE.getParent(), REASON)), projectInformation.getProjectList());
	}

	@Test
	void projectListContainsLoadErrorOfProjectWhoseModelCannotBeLoadedAnymore() throws Exception {
		File location = new File("/workspace/app").getAbsoluteFile();
		IJavaProject project = mock(IJavaProject.class);
		when(project.getElementName()).thenReturn("app");
		when(project.getLocationUri()).thenReturn(location.toURI());
		when(project.getClasspath()).thenReturn(mock(IClasspath.class));
		String loadError = "ModelParseException: Unrecognised tag";

		ProjectInformation information = new ProjectInformation(new ProjectLookup(new JavaProjectFinder() {

			@Override
			public Optional<IJavaProject> find(TextDocumentIdentifier doc) {
				return Optional.empty();
			}

			@Override
			public Collection<? extends IJavaProject> all() {
				return List.of(project);
			}

			@Override
			public String loadError(IJavaProject p) {
				return p == project ? loadError : null;
			}
		}));

		assertEquals(List.of(new Project("app", false, null, location.getPath(), loadError)), information.getProjectList());
	}

	@Test
	void unknownProjectErrorMentionsBuildFileWhoseModelCannotBeLoaded() {
		// unchecked, so that the MCP tools report the message to the client instead of an internal error
		Exception e = assertThrows(IllegalArgumentException.class, () -> projectInformation.getSpringBootVersion("demo"));

		assertTrue(e.getMessage().contains("project with name demo not found"), e.getMessage());
		assertTrue(e.getMessage().contains(BUILD_FILE + ": " + REASON), e.getMessage());
	}

}
