/*******************************************************************************
 * Copyright (c) 2017, 2026 Pivotal, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Pivotal, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.commons.gradle;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.ide.vscode.languageserver.testharness.ClasspathTestUtil.getOutputFolder;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.assertj.core.util.Files;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.commons.java.IClasspathUtil;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.javadoc.JavaDocProviders;
import org.springframework.ide.vscode.commons.languageserver.Sts4LanguageServer;
import org.springframework.ide.vscode.commons.languageserver.java.ProjectObserver.Listener;
import org.springframework.ide.vscode.commons.languageserver.util.SimpleWorkspaceService;
import org.springframework.ide.vscode.commons.util.BasicFileObserver;

/**
 * Tests covering Gradle project data
 *
 * @author Alex Boyko
 *
 */
public class GradleProjectTest {

	private Sts4LanguageServer server;
	private BasicFileObserver fileObserver;

	@BeforeEach
	public void setup() throws Exception {
		fileObserver = new BasicFileObserver();
		server = mock(Sts4LanguageServer.class);
		SimpleWorkspaceService workspaceService = mock(SimpleWorkspaceService.class);
		when(workspaceService.getFileObserver()).thenReturn(fileObserver);
		when(server.getWorkspaceService()).thenReturn(workspaceService);
	}

	private static void writeContent(File file, String content) throws IOException {
		FileWriter writer = null;
		try {
			writer = new FileWriter(file);
			writer.write(content);
		} finally {
			writer.close();
		}
	}

	private GradleJavaProject getGradleProject(String projectName) throws Exception {
		Path testProjectPath = Paths.get(GradleProjectTest.class.getResource("/" + projectName + "/build.gradle").toURI());
		return GradleJavaProject.create(fileObserver, GradleCore.getDefault(), testProjectPath.toFile(), (uri, cpe) -> JavaDocProviders.createFor(cpe));
	}

    @Test
    void testEclipseGradleProject() throws Exception {
        GradleJavaProject project = getGradleProject("empty-gradle-project");
        List<File> nonSystemClasspathEntries = IClasspathUtil.getBinaryRoots(project.getClasspath(), (cpe) -> !cpe.isSystem());
        assertEquals(74, nonSystemClasspathEntries.size());
    }

    @Test
    void outputFolder() throws Exception {
        GradleJavaProject project = getGradleProject("test-app-1");
        assertTrue(getOutputFolder(project).endsWith(Paths.get("build", "classes", "java", "main")));
    }

    @Test
    void javaVersion() throws Exception {
        GradleJavaProject project = getGradleProject("test-app-3-non-java-files");
        // sourceCompatibility = 17 in the build script, regardless of the JDK Gradle runs on
        assertEquals("17", project.getClasspath().getJre().version());
        assertTrue(java.nio.file.Files.exists(Paths.get(project.getClasspath().getJre().installationPath()).resolve("bin")));
    }

    @Test
    void gradleClasspathResource() throws Exception {
        GradleJavaProject project = getGradleProject("test-app-1");
        List<String> resources = IClasspathUtil.getClasspathResources(project.getClasspath());
        assertArrayEquals(new String[]{"test-resource-1.txt"}, resources.toArray(new String[resources.size()]));
    }

    /**
     * https://github.com/spring-projects/spring-tools/issues/2118
     * A Java source folder must remain a Java source folder even if it contains non-Java files
     * (notes.txt, IDE metadata such as .project and .settings/)
     */
    @Test
    void javaSourceFolderWithNonJavaFiles() throws Exception {
        GradleJavaProject project = getGradleProject("test-app-3-non-java-files");
        Path projectDir = Paths.get(GradleProjectTest.class.getResource("/test-app-3-non-java-files").toURI());

        List<File> javaSourceFolders = IClasspathUtil.getProjectJavaSourceFoldersWithoutTests(project.getClasspath()).toList();
        assertEquals(List.of(projectDir.resolve("src/main/java").toFile()), javaSourceFolders);

        // test sources are Java sources, but test ones
        assertEquals(List.of(projectDir.resolve("src/test/java").toFile()),
                IClasspathUtil.getProjectTestJavaSources(project.getClasspath()).toList());

        // resources folder is a source folder, but not a Java one
        assertTrue(IClasspathUtil.getSourceFolders(project.getClasspath())
                .anyMatch(f -> f.equals(projectDir.resolve("src/main/resources").toFile())));

        // Gradle's conventional output locations
        assertEquals(projectDir.resolve("build/classes/java/main"), getOutputFolder(project));
        assertEquals(Set.of(
                projectDir.resolve("build/classes/java/main").toFile(),
                projectDir.resolve("build/classes/java/test").toFile(),
                projectDir.resolve("build/resources/main").toFile()),
                IClasspathUtil.getOutputFolders(project.getClasspath()).collect(Collectors.toSet()));
    }

    @Test
    void testGradleFileChanges() throws Exception {
        Path testProjectPath = Paths.get(GradleProjectTest.class.getResource("/empty-gradle-project").toURI());
        File gradleFile = testProjectPath.resolve(GradleCore.GRADLE_BUILD_FILE).toFile();

        String gradelFileContents = Files.contentOf(gradleFile, Charset.defaultCharset());

        try {
            GradleProjectCache manager = createProjectCache();
            IJavaProject[] projectChanged = new IJavaProject[]{null};
            IJavaProject[] projectDeleted = new IJavaProject[]{null};
            manager.addListener(new Listener() {
                @Override
                public void created(IJavaProject project) {
                }

                @Override
                public void changed(IJavaProject project, boolean clean) {
                    projectChanged[0] = project;
                }
                @Override
                public void deleted(IJavaProject project) {
                    projectDeleted[0] = project;
                }
            });

            // Get the project from cache
            GradleJavaProject cachedProject = manager.project(gradleFile);
            assertNotNull(cachedProject);

            List<File> nonSystemClasspathEntries = IClasspathUtil.getBinaryRoots(cachedProject.getClasspath(), (cpe) -> !cpe.isSystem());
            assertEquals(74, nonSystemClasspathEntries.size());

            fileObserver.notifyFileChanged(gradleFile.toURI().toASCIIString());
            assertNull(projectChanged[0]);

            writeContent(gradleFile, Files.contentOf(testProjectPath.resolve("build.newgradle").toFile(), Charset.defaultCharset()));
            fileObserver.notifyFileChanged(gradleFile.toURI().toASCIIString());
            assertNotNull(projectChanged[0]);
            assertEquals(cachedProject, projectChanged[0]);
            nonSystemClasspathEntries = IClasspathUtil.getBinaryRoots(cachedProject.getClasspath(), (cpe) -> !cpe.isSystem());
            assertEquals(75, nonSystemClasspathEntries.size());


            fileObserver.notifyFileDeleted(gradleFile.toURI().toASCIIString());
            assertEquals(cachedProject, projectDeleted[0]);
        } finally {
            writeContent(gradleFile, gradelFileContents);
        }
    }

	private GradleProjectCache createProjectCache() {
		return new GradleProjectCache(server, GradleCore.getDefault(), false, null, (uri, cpe) -> JavaDocProviders.createFor(cpe));
	}

    @Test
    void findGradleProjectWithStandardBuildFile() throws Exception {
        GradleProjectFinder finder = new GradleProjectFinder(createProjectCache());
        File sourceFile = new File(GradleProjectTest.class.getResource("/test-app-1/src/main/java/Library.java").toURI());
        Optional<IJavaProject> project = finder.find(sourceFile);
        assertTrue(project.isPresent());
        assertTrue(project.get() instanceof GradleJavaProject);
        GradleJavaProject gradleProject = (GradleJavaProject) project.get();
        assertEquals(new File(GradleProjectTest.class.getResource("/test-app-1").toURI()), new File(gradleProject.getLocationUri()));
    }

    @Test
    void findGradleProjectWithNonStandardBuildFile() throws Exception {
        GradleProjectFinder finder = new GradleProjectFinder(createProjectCache());
        File sourceFile = new File(GradleProjectTest.class.getResource("/test-app-2/src/main/java/Library.java").toURI());
        Optional<IJavaProject> project = finder.find(sourceFile);
        assertTrue(project.isPresent());
        assertTrue(project.get() instanceof GradleJavaProject);
        GradleJavaProject gradleProject = (GradleJavaProject) project.get();
        assertEquals(new File(GradleProjectTest.class.getResource("/test-app-2").toURI()), new File(gradleProject.getLocationUri()));
    }

}
