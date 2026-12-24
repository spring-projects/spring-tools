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
package org.springframework.ide.vscode.commons.languageserver.java;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.DiagnosticService;
import org.springframework.ide.vscode.commons.languageserver.Sts4LanguageServer;
import org.springframework.ide.vscode.commons.languageserver.util.ShowMessageException;
import org.springframework.ide.vscode.commons.languageserver.util.SimpleWorkspaceService;
import org.springframework.ide.vscode.commons.util.BasicFileObserver;

/**
 * @author Patrick Baumgartner
 * @author Martin Lippert
 */
class AbstractFileToProjectCacheTest {

	@TempDir
	Path tempDir;

	private final BasicFileObserver fileObserver = new BasicFileObserver();
	private final DiagnosticService diagnosticService = mock(DiagnosticService.class);
	private final List<IJavaProject> createdProjects = new ArrayList<>();
	private final List<IJavaProject> changedProjects = new ArrayList<>();
	private final List<IJavaProject> deletedProjects = new ArrayList<>();
	private TestProjectCache cache;

	@BeforeEach
	void setup() {
		SimpleWorkspaceService workspaceService = mock(SimpleWorkspaceService.class);
		when(workspaceService.getFileObserver()).thenReturn(fileObserver);
		Sts4LanguageServer server = mock(Sts4LanguageServer.class);
		when(server.getWorkspaceService()).thenReturn(workspaceService);
		when(server.getDiagnosticService()).thenReturn(diagnosticService);

		cache = new TestProjectCache(server);
		cache.addListener(new ProjectObserver.Listener() {
			@Override
			public void created(IJavaProject project) {
				createdProjects.add(project);
			}

			@Override
			public void changed(IJavaProject project, boolean clean) {
				changedProjects.add(project);
			}

			@Override
			public void deleted(IJavaProject project) {
				deletedProjects.add(project);
			}
		});
	}

	@Test
	void removesOnlyProjectsWhoseBuildFilesAreUnderTheDeletedDirectory() throws Exception {
		IJavaProject deletedProject = cache.project(buildFile("deleted-project"));
		IJavaProject retainedProject = cache.project(buildFile("retained-project"));

		cache.removeProjectsUnder(tempDir.resolve("deleted-project"));

		assertEquals(List.of(retainedProject), List.copyOf(cache.all()));
		assertEquals(List.of(deletedProject), deletedProjects);
	}

	@Test
	void clearRemovesAllProjectsAndLoadFailures() throws Exception {
		File buildFile = buildFile("project");
		IJavaProject project = cache.project(buildFile);
		File brokenBuildFile = buildFile("broken-project");
		cache.broken = true;
		cache.project(brokenBuildFile);
		cache.broken = false;

		cache.clear();

		assertTrue(cache.all().isEmpty());
		assertTrue(cache.loadFailures().isEmpty());
		assertEquals(List.of(project), deletedProjects);

		// the projects are loaded again when they are discovered again, also the one that failed to load
		IJavaProject projectAgain = cache.project(buildFile);
		assertNotNull(projectAgain);
		assertNotNull(cache.project(brokenBuildFile));
		assertEquals(3, createdProjects.size());
		// a file change is for the new project only
		fileObserver.notifyFileChanged(buildFile.toURI().toASCIIString());
		assertEquals(List.of(projectAgain), changedProjects);
	}

	@Test
	void buildFileWhoseModelCannotBeLoadedHasNoProject() throws Exception {
		File buildFile = buildFile("broken-project");
		cache.broken = true;

		assertNull(cache.project(buildFile));

		assertTrue(cache.all().isEmpty());
		assertTrue(createdProjects.isEmpty());
		assertEquals(Map.of(buildFile, "Exception: cannot parse build file"), cache.loadFailures());
		verify(diagnosticService).diagnosticEvent(any(ShowMessageException.class));
	}

	@Test
	void modelIsNotLoadedAgainOnLookup() throws Exception {
		File buildFile = buildFile("broken-project");
		cache.broken = true;
		cache.project(buildFile);

		assertNull(cache.project(buildFile));
		assertEquals(1, cache.loads);
	}

	@Test
	void modelIsLoadedAgainWhenBuildFileChanges() throws Exception {
		File buildFile = buildFile("broken-project");
		cache.broken = true;
		cache.project(buildFile);

		fileObserver.notifyFileChanged(buildFile.toURI().toASCIIString());

		assertEquals(2, cache.loads);
		assertNull(cache.project(buildFile));
		assertEquals(List.of(buildFile), List.copyOf(cache.loadFailures().keySet()));

		cache.broken = false;
		fileObserver.notifyFileChanged(buildFile.toURI().toASCIIString());

		IJavaProject project = cache.project(buildFile);
		assertNotNull(project);
		assertEquals(List.of(project), createdProjects);
		assertTrue(cache.loadFailures().isEmpty());
		assertEquals(3, cache.loads); // one attempt per change, the new project is not updated for the same change

		fileObserver.notifyFileChanged(buildFile.toURI().toASCIIString());

		assertEquals(4, cache.loads); // the update of the project only, no more attempts to create it
		assertEquals(List.of(project), changedProjects);
	}

	@Test
	void failedUpdateKeepsProject() throws Exception {
		File buildFile = buildFile("project");
		IJavaProject project = cache.project(buildFile);

		cache.broken = true;
		fileObserver.notifyFileChanged(buildFile.toURI().toASCIIString());

		assertSame(project, cache.project(buildFile));
		assertEquals("Exception: cannot parse build file", cache.loadError(project));
		assertTrue(cache.loadFailures().isEmpty());
		assertTrue(changedProjects.isEmpty());
		assertTrue(deletedProjects.isEmpty());
		verify(diagnosticService).diagnosticEvent(any(ShowMessageException.class));
	}

	@Test
	void loadErrorIsClearedWhenModelCanBeLoadedAgain() throws Exception {
		File buildFile = buildFile("project");
		IJavaProject project = cache.project(buildFile);
		assertNull(cache.loadError(project));

		cache.broken = true;
		fileObserver.notifyFileChanged(buildFile.toURI().toASCIIString());
		assertNotNull(cache.loadError(project));

		cache.broken = false;
		fileObserver.notifyFileChanged(buildFile.toURI().toASCIIString());

		assertNull(cache.loadError(project));
		assertEquals(List.of(project), changedProjects);
	}

	@Test
	void loadErrorBelongsToProjectOfChangedBuildFile() throws Exception {
		File brokenBuildFile = buildFile("broken-project");
		IJavaProject brokenProject = cache.project(brokenBuildFile);
		IJavaProject otherProject = cache.project(buildFile("other-project"));

		cache.broken = true;
		fileObserver.notifyFileChanged(brokenBuildFile.toURI().toASCIIString());

		assertNotNull(cache.loadError(brokenProject));
		assertNull(cache.loadError(otherProject));
	}

	@Test
	void projectCreatedAgainForDeletedBuildFileHasNoLoadError() throws Exception {
		File buildFile = buildFile("project");
		cache.project(buildFile);
		cache.broken = true;
		fileObserver.notifyFileChanged(buildFile.toURI().toASCIIString());

		Files.delete(buildFile.toPath());
		fileObserver.notifyFileDeleted(buildFile.toURI().toASCIIString());
		cache.broken = false;
		buildFile("project");

		assertNull(cache.loadError(cache.project(buildFile)));
	}

	@Test
	void deletedBuildFileIsNoLongerReported() throws Exception {
		File buildFile = buildFile("broken-project");
		cache.broken = true;
		cache.project(buildFile);

		Files.delete(buildFile.toPath());
		fileObserver.notifyFileDeleted(buildFile.toURI().toASCIIString());

		assertTrue(cache.loadFailures().isEmpty());
		assertEquals(1, cache.loads);
	}

	@Test
	void removesLoadFailuresWhoseBuildFilesAreUnderTheDeletedDirectory() throws Exception {
		File buildFile = buildFile("broken-project");
		cache.broken = true;
		cache.project(buildFile);

		cache.removeProjectsUnder(tempDir.resolve("broken-project"));
		fileObserver.notifyFileChanged(buildFile.toURI().toASCIIString());

		assertTrue(cache.loadFailures().isEmpty());
		assertEquals(1, cache.loads);
	}

	private File buildFile(String projectName) throws IOException {
		Path buildFile = tempDir.resolve(projectName).resolve("pom.xml");
		Files.createDirectories(buildFile.getParent());
		Files.writeString(buildFile, "<project/>");
		return buildFile.toFile();
	}

	private static class TestProjectCache extends AbstractFileToProjectCache<IJavaProject> {

		boolean broken;
		int loads;

		TestProjectCache(Sts4LanguageServer server) {
			super(server, null);
		}

		@Override
		protected IJavaProject createProject(File buildFile) throws Exception {
			IJavaProject project = mock(IJavaProject.class);
			loadModel(project);
			return project;
		}

		@Override
		public boolean discoverProjects(File directory) {
			return false;
		}

		@Override
		protected boolean update(IJavaProject project) throws Exception {
			loads++;
			if (broken) {
				throw new Exception("cannot parse build file");
			}
			return true;
		}
	}
}
