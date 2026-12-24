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
import org.springframework.ide.vscode.commons.protocol.java.Classpath;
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


            assertTrue(gradleFile.delete());
            fileObserver.notifyFileDeleted(gradleFile.toURI().toASCIIString());
            assertEquals(cachedProject, projectDeleted[0]);
        } finally {
            writeContent(gradleFile, gradelFileContents);
        }
    }

	private GradleProjectCache createProjectCache() {
		return new GradleProjectCache(server, GradleCore.getDefault(), null, (uri, cpe) -> JavaDocProviders.createFor(cpe));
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

    /**
     * https://github.com/spring-projects/spring-tools/issues/2139
     * The root of a multi-project build has no Java plugin, the subprojects are the projects. A subproject does not
     * need a build file of its own.
     */
    @Test
    void discoverSubprojectsOfRootProject() throws Exception {
        File root = new File(GradleProjectTest.class.getResource("/multi-project").toURI());
        GradleProjectCache cache = createProjectCache();

        assertTrue(cache.discoverProjects(root));

        assertEquals(Set.of("app", "lib"), cache.all().stream().map(IJavaProject::getElementName).collect(Collectors.toSet()));
        IJavaProject app = cache.projectByName("app").get();
        assertEquals(new File(root, "app"), new File(app.getLocationUri()));
        // the subproject depends on the other one
        assertTrue(app.getClasspath() != null);

        // the build file as Gradle has it, also for lib, which has none, and the tasks
        assertEquals(new File(root, "app/build.gradle").toURI(), app.getProjectBuild().getBuildFile());
        IJavaProject lib = cache.projectByName("lib").get();
        assertEquals(new File(root, "lib/build.gradle").toURI(), lib.getProjectBuild().getBuildFile());
        assertEquals("gradle", lib.getProjectBuild().getType());
        assertTrue(lib.getProjectBuild().getTasks().contains("compileJava"));

        GradleProjectFinder finder = new GradleProjectFinder(cache);
        // lib has no build file
        assertEquals(cache.projectByName("lib").get(), finder.find(new File(root, "lib/src/main/java/Lib.java")).get());
        assertEquals(app, finder.find(new File(root, "app/src/main/java/App.java")).get());
    }

    @Test
    void discoverSubprojectAsWorkspace() throws Exception {
        File root = new File(GradleProjectTest.class.getResource("/multi-project").toURI());
        GradleProjectCache cache = createProjectCache();

        // the model is loaded from the root of the build, with its wrapper
        assertTrue(cache.discoverProjects(new File(root, "app")));

        assertEquals(Set.of("app"), cache.all().stream().map(IJavaProject::getElementName).collect(Collectors.toSet()));
        assertTrue(cache.loadFailures().isEmpty());
    }

    @Test
    void noGradleBuild() throws Exception {
        assertFalse(createProjectCache().discoverProjects(Paths.get(GradleProjectTest.class.getResource("/multi-project/app/src").toURI()).toFile()));
    }

    private File copyOfMultiProject(Path dir) throws Exception {
        Path source = Paths.get(GradleProjectTest.class.getResource("/multi-project").toURI());
        try (var paths = java.nio.file.Files.walk(source)) {
            for (Path p : (Iterable<Path>) paths::iterator) {
                Path target = dir.resolve(source.relativize(p).toString());
                if (java.nio.file.Files.isDirectory(p)) {
                    java.nio.file.Files.createDirectories(target);
                } else {
                    java.nio.file.Files.copy(p, target);
                }
            }
        }
        return dir.toFile();
    }

    private static class Events implements Listener {
        final java.util.Set<String> changed = java.util.concurrent.ConcurrentHashMap.newKeySet();
        final java.util.Set<String> deleted = java.util.concurrent.ConcurrentHashMap.newKeySet();
        @Override public void created(IJavaProject project) {}
        @Override public void changed(IJavaProject project, boolean clean) { changed.add(project.getElementName()); }
        @Override public void deleted(IJavaProject project) { deleted.add(project.getElementName()); }
    }

    /** a change of the root build file, which configures the subprojects, reloads all projects of the build */
    @Test
    void rootBuildFileChangeUpdatesAllProjects(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        File root = copyOfMultiProject(tmp);
        GradleProjectCache cache = createProjectCache();
        assertTrue(cache.discoverProjects(root));
        Events events = new Events();
        cache.addListener(events);

        // the root has no project, yet a change of its build file is noticed
        java.nio.file.Files.createDirectories(root.toPath().resolve("app/extra-src"));
        java.nio.file.Files.createDirectories(root.toPath().resolve("lib/extra-src"));
        File rootBuild = new File(root, "build.gradle");
        writeContent(rootBuild, "subprojects {\n    apply plugin: 'java'\n    sourceSets.main.java.srcDir 'extra-src'\n}\n");
        fileObserver.notifyFileChanged(rootBuild.toURI().toASCIIString());

        assertEquals(Set.of("app", "lib"), events.changed);
    }

    /** generated files, e.g. in the build directory, are no build files */
    @Test
    void generatedGradleFilesDoNotReloadBuild(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        File root = copyOfMultiProject(tmp);
        GradleProjectCache cache = createProjectCache();
        assertTrue(cache.discoverProjects(root));
        Events events = new Events();
        cache.addListener(events);

        File generated = new File(root, "app/build/tmp/accessors.gradle");
        writeFile(generated.toPath(), "// generated\n");
        fileObserver.notifyFileChanged(generated.toURI().toASCIIString());
        assertTrue(events.changed.isEmpty());

        // nor are the build files of a project that is a test fixture
        File fixture = new File(root, "app/src/main/java/fixture/build.gradle");
        writeFile(fixture.toPath(), "// fixture\n");
        fileObserver.notifyFileChanged(fixture.toURI().toASCIIString());
        assertTrue(events.changed.isEmpty());

        // unlike a build file in the project
        File buildFile = new File(root, "app/build.gradle");
        java.nio.file.Files.createDirectories(root.toPath().resolve("app/extra-src"));
        writeContent(buildFile, "dependencies {\n    implementation project(':lib')\n}\nsourceSets.main.java.srcDir 'extra-src'\n");
        fileObserver.notifyFileChanged(buildFile.toURI().toASCIIString());
        assertTrue(events.changed.contains("app"));
    }

    /** the model of a build that cannot be loaded anymore is a failure of its projects, which keep their classpath */
    @Test
    void brokenBuildFileKeepsProjects(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        when(server.getDiagnosticService()).thenReturn(mock(org.springframework.ide.vscode.commons.languageserver.DiagnosticService.class));
        File root = copyOfMultiProject(tmp);
        GradleProjectCache cache = createProjectCache();
        assertTrue(cache.discoverProjects(root));
        IJavaProject app = cache.projectByName("app").get();
        int entries = app.getClasspath().getClasspathEntries().size();
        File rootBuild = new File(root, "build.gradle");

        writeContent(rootBuild, "this is not a build file {{\n");
        fileObserver.notifyFileChanged(rootBuild.toURI().toASCIIString());

        assertEquals(Set.of("app", "lib"), cache.all().stream().map(IJavaProject::getElementName).collect(Collectors.toSet()));
        assertEquals(entries, app.getClasspath().getClasspathEntries().size());
        assertNotNull(cache.loadError(app));
        assertNotNull(cache.loadError(cache.projectByName("lib").get()));

        // and it recovers
        writeContent(rootBuild, "subprojects {\n    apply plugin: 'java'\n}\n");
        fileObserver.notifyFileChanged(rootBuild.toURI().toASCIIString());
        assertNull(cache.loadError(app));
    }

    /** starting over, e.g. after the file watcher lost events: the models are loaded again when the projects are discovered again */
    @Test
    void clearAndDiscoverAgain(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        File root = copyOfMultiProject(tmp);
        GradleProjectCache cache = createProjectCache();
        assertTrue(cache.discoverProjects(root));
        IJavaProject app = cache.projectByName("app").get();
        Events events = new Events();
        cache.addListener(events);

        // changes that are not announced by an event
        java.nio.file.Files.createDirectories(root.toPath().resolve("app/extra-src"));
        writeContent(new File(root, "build.gradle"), "subprojects {\n    apply plugin: 'java'\n    sourceSets.main.java.srcDir 'extra-src'\n}\n");
        java.nio.file.Files.createDirectories(root.toPath().resolve("extra/src/main/java"));
        writeContent(new File(root, "settings.gradle"), "rootProject.name = 'multi-project'\ninclude 'app', 'extra'\n");
        writeContent(new File(root, "app/build.gradle"), "");

        cache.clear();
        assertTrue(cache.all().isEmpty());
        assertEquals(Set.of("app", "lib"), events.deleted);

        assertTrue(cache.discoverProjects(root));
        assertEquals(Set.of("app", "extra"), cache.all().stream().map(IJavaProject::getElementName).collect(Collectors.toSet()));
        // a new project with the model of the changed build
        IJavaProject appAgain = cache.projectByName("app").get();
        assertNotSame(app, appAgain);
        assertTrue(appAgain.getClasspath().getClasspathEntries().stream().anyMatch(cpe -> cpe.getPath().endsWith("extra-src")));
    }

    /** files are compared without symbolic links, also the ones that are deleted, e.g. the temporary directory on macOS has one */
    @Test
    void realPathOfFileThatDoesNotExist(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        assertEquals(tmp.toRealPath().resolve("gone/build.gradle"), GradleCore.realPath(tmp.resolve("gone/build.gradle")));
        assertTrue(GradleCore.sameFile(tmp.toFile(), tmp.toRealPath().toFile()));
    }

    @Test
    void settingsFileChangeAddsAndRemovesProjects(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        File root = copyOfMultiProject(tmp);
        GradleProjectCache cache = createProjectCache();
        assertTrue(cache.discoverProjects(root));
        Events events = new Events();
        cache.addListener(events);
        File settings = new File(root, "settings.gradle");

        // projects are where the workspace has them, even if Gradle reports the directories without symbolic links
        assertEquals(root.toPath().resolve("app").toUri(), cache.projectByName("app").get().getLocationUri());
        assertEquals(new File(root, "app/build.gradle").toURI(), cache.projectByName("app").get().getProjectBuild().getBuildFile());

        java.nio.file.Files.createDirectories(root.toPath().resolve("extra/src/main/java"));
        writeContent(settings, "rootProject.name = 'multi-project'\ninclude 'app', 'lib', 'extra'\n");
        fileObserver.notifyFileChanged(settings.toURI().toASCIIString());
        assertEquals(Set.of("app", "lib", "extra"), cache.all().stream().map(IJavaProject::getElementName).collect(Collectors.toSet()));

        writeContent(settings, "rootProject.name = 'multi-project'\ninclude 'app', 'lib'\n");
        fileObserver.notifyFileChanged(settings.toURI().toASCIIString());
        assertEquals(Set.of("app", "lib"), cache.all().stream().map(IJavaProject::getElementName).collect(Collectors.toSet()));
        assertEquals(Set.of("extra"), events.deleted);
    }

    /** a project does not need a build file of its own: it stays when the file is deleted, as long as the build includes it */
    @Test
    void deletedBuildFileOfSubprojectKeepsProject(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        File root = copyOfMultiProject(tmp);
        GradleProjectCache cache = createProjectCache();
        assertTrue(cache.discoverProjects(root));
        Events events = new Events();
        cache.addListener(events);

        File appBuild = new File(root, "app/build.gradle");
        assertTrue(appBuild.delete());
        fileObserver.notifyFileDeleted(appBuild.toURI().toASCIIString());

        assertEquals(Set.of("app", "lib"), cache.all().stream().map(IJavaProject::getElementName).collect(Collectors.toSet()));
        assertEquals(Set.of(), events.deleted);
        assertTrue(events.changed.contains("app"));
    }

    /** a directory without build file and settings file is no build anymore */
    @Test
    void deletedBuildFilesOfRootRemoveProjects(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        File root = copyOfMultiProject(tmp);
        assertTrue(new File(root, "app/build.gradle").delete());
        GradleProjectCache cache = createProjectCache();
        assertTrue(cache.discoverProjects(root));
        Events events = new Events();
        cache.addListener(events);

        // without the settings file the root is still a build, of a single project that has no sources
        File settings = new File(root, "settings.gradle");
        assertTrue(settings.delete());
        fileObserver.notifyFileDeleted(settings.toURI().toASCIIString());
        assertEquals(Set.of("app", "lib"), events.deleted);

        File rootBuild = new File(root, "build.gradle");
        assertTrue(rootBuild.delete());
        fileObserver.notifyFileDeleted(rootBuild.toURI().toASCIIString());
        assertTrue(cache.all().isEmpty());
    }

    /** a build without a wrapper is run by the Gradle version of the Tooling API */
    @Test
    void buildWithoutWrapper(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        writeFile(tmp.resolve("settings.gradle"), "rootProject.name = 'no-wrapper'\n");
        writeFile(tmp.resolve("build.gradle"), "apply plugin: 'java'\n\nrepositories {\n    mavenCentral()\n}\n\ndependencies {\n    implementation 'org.slf4j:slf4j-api:2.0.17'\n}\n");
        writeFile(tmp.resolve("src/main/java/Main.java"), "public class Main {\n}\n");
        GradleProjectCache cache = createProjectCache();
        assertTrue(cache.discoverProjects(tmp.toFile()));

        assertTrue(cache.loadFailures().isEmpty(), () -> cache.loadFailures().toString());
        GradleJavaProject project = cache.project(tmp.toFile());
        assertTrue(project.getClasspath().getClasspathEntries().stream().anyMatch(cpe -> cpe.getPath().contains("slf4j-api")));
        GradleProjectClasspath classpath = (GradleProjectClasspath) project.getClasspath().delegate();
        assertEquals(org.gradle.util.GradleVersion.current().getVersion(), classpath.getGradleVersion());
    }

    private static void writeFile(Path file, String content) throws IOException {
        java.nio.file.Files.createDirectories(file.getParent());
        java.nio.file.Files.writeString(file, content);
    }

    /**
     * A project depends on the projects of the build, as the model lists them, i.e. the ones it declares dependencies
     * to and the ones those depend on
     */
    @Test
    void classpathOfProjectWithProjectDependencies(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        File root = copyOfMultiProject(tmp);
        writeFile(tmp.resolve("settings.gradle"), "rootProject.name = 'multi-project'\ninclude 'app', 'lib', 'core', 'hidden'\n");
        writeFile(tmp.resolve("build.gradle"), "subprojects {\n    apply plugin: 'java-library'\n}\n");
        writeFile(tmp.resolve("lib/build.gradle"), "dependencies {\n    api project(':core')\n    implementation project(':hidden')\n}\n");
        writeFile(tmp.resolve("core/src/main/java/Core.java"), "public class Core {\n}\n");
        writeFile(tmp.resolve("hidden/src/main/java/Hidden.java"), "public class Hidden {\n}\n");
        GradleProjectCache cache = createProjectCache();
        assertTrue(cache.discoverProjects(root));

        IJavaProject app = cache.projectByName("app").get();
        List<Classpath.CPE> entries = app.getClasspath().getClasspathEntries().stream()
                .filter(cpe -> Classpath.isSource(cpe) && !cpe.isOwn()).toList();

        // lib directly, core and hidden through lib
        assertEquals(Set.of("lib", "core", "hidden"), entries.stream().map(Classpath.CPE::getProjectName).collect(Collectors.toSet()));
        Classpath.CPE lib = entries.stream().filter(cpe -> "lib".equals(cpe.getProjectName())).findFirst().get();
        assertEquals(new File(tmp.toRealPath().toFile(), "lib/src/main/java").getPath(), lib.getPath());
        assertEquals(new File(tmp.toRealPath().toFile(), "lib").getPath(), lib.getProjectLocation());
        assertFalse(lib.isTest());
        assertTrue(lib.isJavaContent());
        assertTrue(Classpath.isWorkspaceProjectDependency(lib));
        // the own sources stay the project's own
        assertTrue(app.getClasspath().getClasspathEntries().stream().anyMatch(cpe -> Classpath.isSource(cpe) && cpe.isOwn() && Paths.get(cpe.getPath()).endsWith(Paths.get("app", "src", "main", "java"))));
    }

}
