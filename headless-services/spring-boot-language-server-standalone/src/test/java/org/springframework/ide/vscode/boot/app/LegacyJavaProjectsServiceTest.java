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
package org.springframework.ide.vscode.boot.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.DiagnosticService;
import org.springframework.ide.vscode.commons.languageserver.java.ProjectObserver;
import org.springframework.ide.vscode.commons.languageserver.util.SimpleLanguageServer;
import org.springframework.ide.vscode.commons.languageserver.util.SimpleWorkspaceService;
import org.springframework.ide.vscode.commons.maven.java.MavenJavaProject;
import org.springframework.ide.vscode.commons.protocol.java.Classpath;
import org.springframework.ide.vscode.commons.protocol.java.Classpath.CPE;
import org.springframework.ide.vscode.commons.util.BasicFileObserver;

/**
 * Tests for the Maven project discovery of {@link LegacyJavaProjectsService}.
 */
class LegacyJavaProjectsServiceTest {

	@TempDir Path workspace;

	private final BasicFileObserver fileObserver = new BasicFileObserver();
	private LegacyJavaProjectsService service;
	private final StandaloneProperties properties = new StandaloneProperties();

	@BeforeEach
	void setup() {
		SimpleLanguageServer server = mock(SimpleLanguageServer.class);
		SimpleWorkspaceService workspaceService = mock(SimpleWorkspaceService.class);
		when(workspaceService.getFileObserver()).thenReturn(fileObserver);
		when(server.getWorkspaceService()).thenReturn(workspaceService);
		when(server.getDiagnosticService()).thenReturn(mock(DiagnosticService.class));
		service = new LegacyJavaProjectsService(server, properties);
	}

	@Test
	void singleModuleProject_registersOnlyRoot() throws Exception {
		writePom(workspace, "root", "jar", "");

		service.initializeProject(workspace.toFile());

		assertThat(registeredPoms()).containsExactlyInAnyOrder(pom(workspace));
	}

	@Test
	void multiModuleProject_registersRootAndModules() throws Exception {
		writePom(workspace, "root", "pom", modules("module-a", "module-b"));
		writePom(workspace.resolve("module-a"), "module-a", "jar", "");
		writePom(workspace.resolve("module-b"), "module-b", "jar", "");

		service.initializeProject(workspace.toFile());

		assertThat(registeredPoms()).containsExactlyInAnyOrder(
				pom(workspace),
				pom(workspace.resolve("module-a")),
				pom(workspace.resolve("module-b")));
	}

	@Test
	void nestedReactor_registersModulesOfAllLevels() throws Exception {
		writePom(workspace, "root", "pom", modules("services"));
		writePom(workspace.resolve("services"), "services", "pom", modules("service-a"));
		writePom(workspace.resolve("services/service-a"), "service-a", "jar", "");

		service.initializeProject(workspace.toFile());

		assertThat(registeredPoms()).containsExactlyInAnyOrder(
				pom(workspace),
				pom(workspace.resolve("services")),
				pom(workspace.resolve("services/service-a")));
	}

	@Test
	void moduleInActiveProfile_isRegistered() throws Exception {
		writePom(workspace, "root", "pom", """
				<profiles>
					<profile>
						<id>all</id>
						<activation><activeByDefault>true</activeByDefault></activation>
						<modules><module>profile-module</module></modules>
					</profile>
				</profiles>
				""");
		writePom(workspace.resolve("profile-module"), "profile-module", "jar", "");

		service.initializeProject(workspace.toFile());

		assertThat(registeredPoms()).containsExactlyInAnyOrder(
				pom(workspace),
				pom(workspace.resolve("profile-module")));
	}

	@Test
	void moduleInInactiveProfile_isNotRegistered() throws Exception {
		writePom(workspace, "root", "pom", """
				<profiles>
					<profile>
						<id>extra</id>
						<modules><module>extra-module</module></modules>
					</profile>
				</profiles>
				""");
		writePom(workspace.resolve("extra-module"), "extra-module", "jar", "");

		service.initializeProject(workspace.toFile());

		assertThat(registeredPoms()).containsExactlyInAnyOrder(pom(workspace));
	}

	@Test
	void interpolatedModulePath_isResolved() throws Exception {
		writePom(workspace, "root", "pom", """
				<properties><app.module>app</app.module></properties>
				<modules><module>${app.module}</module></modules>
				""");
		writePom(workspace.resolve("app"), "app", "jar", "");

		service.initializeProject(workspace.toFile());

		assertThat(registeredPoms()).containsExactlyInAnyOrder(
				pom(workspace),
				pom(workspace.resolve("app")));
	}

	@Test
	void missingModuleDirectory_isSkipped() throws Exception {
		writePom(workspace, "root", "pom", modules("present", "absent"));
		writePom(workspace.resolve("present"), "present", "jar", "");

		service.initializeProject(workspace.toFile());

		assertThat(registeredPoms()).containsExactlyInAnyOrder(
				pom(workspace),
				pom(workspace.resolve("present")));
	}

	@Test
	void malformedModulePom_doesNotBlockSiblings() throws Exception {
		writePom(workspace, "root", "pom", modules("broken", "healthy"));
		Files.createDirectories(workspace.resolve("broken"));
		Files.writeString(workspace.resolve("broken/pom.xml"), "<project>not a valid pom");
		writePom(workspace.resolve("healthy"), "healthy", "jar", "");

		service.initializeProject(workspace.toFile());

		assertThat(registeredPoms()).containsExactlyInAnyOrder(
				pom(workspace),
				pom(workspace.resolve("healthy")));
		assertThat(service.loadFailures()).containsOnlyKeys(pom(workspace.resolve("broken")).toFile());
	}

	/**
	 * https://github.com/spring-projects/spring-tools/issues/2135
	 */
	@Test
	void malformedPom_becomesProjectWhenFixed() throws Exception {
		Files.writeString(workspace.resolve("pom.xml"), "<project>not a valid pom");

		service.initializeProject(workspace.toFile());

		assertThat(service.all()).isEmpty();
		assertThat(service.loadFailures()).containsOnlyKeys(pom(workspace).toFile());

		writePom(workspace, "root", "jar", "");
		fileObserver.notifyFileChanged(workspace.resolve("pom.xml").toUri().toASCIIString());

		assertThat(registeredPoms()).containsExactly(pom(workspace));
		assertThat(service.all()).allSatisfy(project -> assertThat(project.getElementName()).isEqualTo("root"));
		assertThat(service.loadFailures()).isEmpty();
	}

	@Test
	void pomBrokenAfterLoad_keepsProjectWithLoadError() throws Exception {
		writePom(workspace, "root", "jar", "");
		service.initializeProject(workspace.toFile());
		IJavaProject project = service.all().iterator().next();
		assertThat(service.loadError(project)).isNull();

		Files.writeString(workspace.resolve("pom.xml"), "<project>not a valid pom");
		fileObserver.notifyFileChanged(workspace.resolve("pom.xml").toUri().toASCIIString());

		assertThat(service.all()).singleElement().isSameAs(project);
		assertThat(project.getElementName()).isEqualTo("root");
		assertThat(service.loadError(project)).isNotBlank();
		assertThat(service.loadFailures()).isEmpty();

		writePom(workspace, "root", "jar", "");
		fileObserver.notifyFileChanged(workspace.resolve("pom.xml").toUri().toASCIIString());

		assertThat(service.all()).singleElement().isSameAs(project);
		assertThat(service.loadError(project)).isNull();
	}

	@Test
	void cyclicModuleDeclaration_terminatesAndRegistersEachPomOnce() throws Exception {
		writePom(workspace, "root", "pom", modules("child"));
		writePom(workspace.resolve("child"), "child", "pom", modules(".."));

		service.initializeProject(workspace.toFile());

		assertThat(registeredPoms()).containsExactlyInAnyOrder(
				pom(workspace),
				pom(workspace.resolve("child")));
	}

	@Test
	void sameModuleUnderDifferentSpellings_isRegisteredOnce() throws Exception {
		writePom(workspace, "root", "pom", modules("module-a", "./module-a", "module-b/../module-a"));
		writePom(workspace.resolve("module-a"), "module-a", "jar", "");
		Files.createDirectories(workspace.resolve("module-b"));

		service.initializeProject(workspace.toFile());

		assertThat(registeredPoms()).containsExactlyInAnyOrder(
				pom(workspace),
				pom(workspace.resolve("module-a")));
	}

	@Test
	void moduleOutsideWorkspace_isRegistered() throws Exception {
		Path root = workspace.resolve("root");
		writePom(root, "root", "pom", modules("../shared"));
		writePom(workspace.resolve("shared"), "shared", "jar", "");

		service.initializeProject(root.toFile());

		assertThat(registeredPoms()).containsExactlyInAnyOrder(
				pom(root),
				pom(workspace.resolve("shared")));
	}

	@Test
	void documentInModule_resolvesToRegisteredProject() throws Exception {
		writePom(workspace, "root", "pom", modules("./module-a"));
		writePom(workspace.resolve("module-a"), "module-a", "jar", "");
		Path javaFile = workspace.resolve("module-a/src/main/java/Foo.java");
		Files.createDirectories(javaFile.getParent());
		Files.writeString(javaFile, "class Foo {}");

		service.initializeProject(workspace.toFile());
		int registered = service.all().size();

		Optional<IJavaProject> project = service.find(new TextDocumentIdentifier(javaFile.toUri().toString()));

		assertThat(project).isPresent();
		assertThat(((MavenJavaProject) project.get()).pom().toPath()).isEqualTo(pom(workspace.resolve("module-a")));
		assertThat(service.all()).hasSize(registered);
	}

	@Test
	void moduleDependency_putsSourceFoldersOfTheModuleOnTheClasspath() throws Exception {
		writePom(workspace, "root", "pom", modules("module-a", "module-b"));
		writePom(workspace.resolve("module-a"), "module-a", "jar", "");
		writePom(workspace.resolve("module-b"), "module-b", "jar", """
				<dependencies>
					<dependency>
						<groupId>test</groupId>
						<artifactId>module-a</artifactId>
						<version>1.0.0</version>
					</dependency>
				</dependencies>
				""");

		service.initializeProject(workspace.toFile());

		IJavaProject moduleB = service.all().stream().filter(p -> p.getElementName().equals("module-b")).findFirst().get();
		List<CPE> moduleSources = moduleB.getClasspath().getClasspathEntries().stream()
				.filter(cpe -> Classpath.isSource(cpe) && !cpe.isOwn())
				.toList();
		assertThat(moduleSources).hasSize(1);
		// the entry tells the project it belongs to
		assertThat(moduleSources.get(0).getProjectName()).isEqualTo("module-a");
		assertThat(Path.of(moduleSources.get(0).getProjectLocation()).toRealPath()).isEqualTo(workspace.resolve("module-a").toRealPath());
		assertThat(Classpath.isWorkspaceProjectDependency(moduleSources.get(0))).isTrue();
	}

	@Test
	void refresh_removesModulesThatAreGoneAndRegistersNewOnes() throws Exception {
		properties.setProjectDir(workspace.toString());
		writePom(workspace, "root", "pom", modules("module-a", "module-b"));
		writePom(workspace.resolve("module-a"), "module-a", "jar", "");
		writePom(workspace.resolve("module-b"), "module-b", "jar", "");
		service.discoverProjects();
		List<String> events = new CopyOnWriteArrayList<>();
		service.addListener(new ProjectObserver.Listener() {
			@Override public void created(IJavaProject project) { events.add("created " + project.getElementName()); }
			@Override public void changed(IJavaProject project, boolean clean) { events.add("changed " + project.getElementName()); }
			@Override public void deleted(IJavaProject project) { events.add("deleted " + project.getElementName()); }
		});

		// what a git checkout does, without the file events
		writePom(workspace, "root", "pom", modules("module-a", "module-c"));
		Files.delete(pom(workspace.resolve("module-b")));
		writePom(workspace.resolve("module-c"), "module-c", "jar", "");
		service.notifyProjectsChanged(true);

		assertThat(registeredPoms()).containsExactlyInAnyOrder(
				pom(workspace),
				pom(workspace.resolve("module-a")),
				pom(workspace.resolve("module-c")));
		// all projects start over, they are indexed from scratch
		assertThat(events).containsExactlyInAnyOrder(
				"deleted root", "deleted module-a", "deleted module-b",
				"created root", "created module-a", "created module-c");
	}

	@Test
	void refresh_pomThatCannotBeReadAnymoreHasNoProject() throws Exception {
		properties.setProjectDir(workspace.toString());
		writePom(workspace, "root", "pom", modules("module-a"));
		writePom(workspace.resolve("module-a"), "module-a", "jar", "");
		service.discoverProjects();

		Files.writeString(pom(workspace), "<project><broken");
		service.notifyProjectsChanged(true);

		// as on a fresh start: the modules of a pom that cannot be read are not known
		assertThat(registeredPoms()).isEmpty();
		assertThat(service.loadFailures()).containsOnlyKeys(pom(workspace).toFile());
	}

	private List<Path> registeredPoms() {
		return service.all().stream()
				.map(p -> ((MavenJavaProject) p).pom().toPath())
				.toList();
	}

	private static Path pom(Path dir) {
		return dir.resolve("pom.xml").toAbsolutePath().normalize();
	}

	private static String modules(String... modules) {
		StringBuilder sb = new StringBuilder("<modules>");
		for (String module : modules) {
			sb.append("<module>").append(module).append("</module>");
		}
		return sb.append("</modules>").toString();
	}

	private static void writePom(Path dir, String artifactId, String packaging, String extra) throws IOException {
		Files.createDirectories(dir);
		Files.writeString(dir.resolve("pom.xml"), """
				<?xml version="1.0" encoding="UTF-8"?>
				<project xmlns="http://maven.apache.org/POM/4.0.0">
					<modelVersion>4.0.0</modelVersion>
					<groupId>test</groupId>
					<artifactId>%s</artifactId>
					<version>1.0.0</version>
					<packaging>%s</packaging>
					%s
				</project>
				""".formatted(artifactId, packaging, extra));
	}

}
