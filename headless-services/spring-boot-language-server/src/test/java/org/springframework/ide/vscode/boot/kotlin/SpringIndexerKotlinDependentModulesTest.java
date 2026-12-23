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
package org.springframework.ide.vscode.boot.kotlin;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import org.eclipse.lsp4j.Diagnostic;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ide.vscode.boot.java.beans.ComponentIndexer;
import org.springframework.ide.vscode.boot.java.data.DataRepositoryIndexer;
import org.springframework.ide.vscode.boot.java.handlers.SpringComponentIndexer;
import org.springframework.ide.vscode.boot.java.requestmapping.RequestMappingIndexElement;
import org.springframework.ide.vscode.boot.java.stereotypes.StereotypesIndexer;
import org.springframework.ide.vscode.boot.java.utils.DocumentDescriptor;
import org.springframework.ide.vscode.boot.java.utils.ExcludedSourcePaths;
import org.springframework.ide.vscode.boot.java.utils.SymbolHandler;
import org.springframework.ide.vscode.commons.java.ClasspathIndex;
import org.springframework.ide.vscode.commons.java.IClasspath;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.java.IProjectBuild;
import org.springframework.ide.vscode.commons.protocol.java.Classpath;
import org.springframework.ide.vscode.commons.protocol.java.Classpath.CPE;
import org.springframework.ide.vscode.commons.protocol.java.Jre;
import org.springframework.ide.vscode.commons.protocol.spring.Bean;
import org.springframework.ide.vscode.commons.protocol.spring.InjectionPoint;
import org.springframework.ide.vscode.commons.protocol.spring.SpringIndexElement;
import org.springframework.ide.vscode.commons.util.FileObserver;
import org.springframework.ide.vscode.project.harness.ProjectsHarness;

/**
 * The Kotlin classes of a project refer to the classes in the Kotlin sources of the modules it
 * depends on, which are on its classpath as source folders that are not its own (a module of the
 * same Maven build, a project reference in JDT LS). Nothing of these modules is compiled.
 *
 * @author Martin Lippert
 */
public class SpringIndexerKotlinDependentModulesTest {

	private static final FileObserver NO_FILE_OBSERVER = new FileObserver() {
		@Override public String onFilesCreated(List<String> globPattern, Consumer<String[]> handler) { return "none"; }
		@Override public String onFilesChanged(List<String> globPattern, Consumer<String[]> handler) { return "none"; }
		@Override public String onFilesDeleted(List<String> globPattern, Consumer<String[]> handler) { return "none"; }
		@Override public boolean unsubscribe(String subscriptionId) { return true; }
	};

	@TempDir Path workspace;

	/** what was published, by document */
	private final Map<String, List<SpringIndexElement>> published = new ConcurrentHashMap<>();

	private volatile ExcludedSourcePaths excluded = ExcludedSourcePaths.NONE;

	private SpringIndexerKotlin indexer;
	private IJavaProject core;
	private IJavaProject app;

	private Path coreSources;
	private Path appController;

	@BeforeEach
	void setup() throws Exception {
		SymbolHandler handler = new SymbolHandler() {
			@Override
			public void addSymbols(IJavaProject p, String docURI, List<SpringIndexElement> elements, List<Diagnostic> diagnostics) {
				published.put(docURI, elements);
			}
			@Override
			public void addSymbols(IJavaProject p, Map<String, List<SpringIndexElement>> elementsByDoc, Map<String, List<Diagnostic>> diagnosticsByDoc) {
				published.putAll(elementsByDoc);
			}
			@Override
			public void removeSymbols(IJavaProject p, String docURI) {
				published.remove(docURI);
			}
		};
		SpringComponentIndexer[] indexers = { new StereotypesIndexer(), new ComponentIndexer(new DataRepositoryIndexer(null)) };
		indexer = new SpringIndexerKotlin(handler, indexers, () -> true, () -> false, () -> NO_FILE_OBSERVER, () -> excluded, () -> false);

		// the libraries of a Kotlin project with Spring Web
		IClasspath libraries = ProjectsHarness.INSTANCE.mavenProjectAlreadyBuilt("test-request-mapping-symbols-kotlin").getClasspath();
		List<CPE> binaries = libraries.getClasspathEntries().stream().filter(Classpath::isBinary).toList();

		coreSources = workspace.resolve("core/src/main/kotlin");
		write(coreSources.resolve("com/example/core/CoreService.kt"), """
				package com.example.core

				import org.springframework.stereotype.Service

				@Service
				class CoreService
				""");
		write(coreSources.resolve("com/example/core/Paths.kt"), """
				package com.example.core

				const val CORE_PATH = "/core"
				""");

		Path appSources = workspace.resolve("app/src/main/kotlin");
		appController = appSources.resolve("com/example/app/AppController.kt");
		write(appController, """
				package com.example.app

				import com.example.core.CoreService
				import com.example.core.CORE_PATH
				import org.springframework.web.bind.annotation.GetMapping
				import org.springframework.web.bind.annotation.RestController

				@RestController
				class AppController(private val coreService: CoreService) {

					@GetMapping(CORE_PATH)
					fun get() = "core"
				}
				""");

		core = project("core", workspace.resolve("core"), binaries, List.of(source(coreSources, true)), libraries.getJre());
		// the module app depends on is on its classpath with its source folder, as Maven in the standalone language server has it
		app = project("app", workspace.resolve("app"), binaries, List.of(source(appSources, true), source(coreSources, false)), libraries.getJre());

		indexer.initializeProject(core, true);
		indexer.initializeProject(app, true);
	}

	@Test
	void theClassesOfTheModulesAProjectDependsOnAreResolvedFromTheirSources() throws Exception {
		assertThat(injectionTypes("appController")).containsExactly("com.example.core.CoreService");
		assertThat(mappingPaths("appController")).containsExactly("/core");
	}

	@Test
	void theFilesOfTheModulesAProjectDependsOnAreNotIndexedForTheProject() throws Exception {
		// coreService is published once, for core, where it is declared
		assertThat(published.keySet()).containsExactlyInAnyOrder(uri(coreSources.resolve("com/example/core/CoreService.kt")),
				uri(coreSources.resolve("com/example/core/Paths.kt")), uri(appController));
		assertThat(beans("coreService")).hasSize(1);
	}

	@Test
	void aProjectLearnsAboutChangedAndNewFilesOfTheModulesItDependsOn() throws Exception {
		// a new class and a changed constant in core, which core is told about
		Path client = coreSources.resolve("com/example/core/CoreClient.kt");
		write(client, """
				package com.example.core

				class CoreClient
				""");
		Path paths = coreSources.resolve("com/example/core/Paths.kt");
		write(paths, Files.readString(paths).replace("\"/core\"", "\"/core/v2\""));
		indexer.updateFiles(core, new DocumentDescriptor[] { descriptor(client), descriptor(paths) });

		// app uses them, and is indexed again
		write(appController, Files.readString(appController).replace("coreService: CoreService", "client: com.example.core.CoreClient"));
		indexer.updateFiles(app, new DocumentDescriptor[] { descriptor(appController) });

		assertThat(injectionTypes("appController")).containsExactly("com.example.core.CoreClient");
		assertThat(mappingPaths("appController")).containsExactly("/core/v2");
	}

	@Test
	void aProjectForgetsTheRemovedFilesOfTheModulesItDependsOn() throws Exception {
		Path service = coreSources.resolve("com/example/core/CoreService.kt");
		Files.delete(service);
		indexer.removeFiles(core, new String[] { uri(service) });

		indexer.updateFiles(app, new DocumentDescriptor[] { descriptor(appController) });

		assertThat(injectionTypes("appController")).doesNotContain("com.example.core.CoreService");
	}

	@Test
	void theClassesOfTheProjectComeBeforeTheOnesOfTheModulesItDependsOn() throws Exception {
		// app declares a constant of the same name in the same package, which wins
		write(workspace.resolve("app/src/main/kotlin/com/example/core/Paths.kt"), """
				package com.example.core

				const val CORE_PATH = "/app"
				""");
		indexer.initializeProject(app, true);

		assertThat(mappingPaths("appController")).containsExactly("/app");
	}

	@Test
	void filesInExcludedPathsAreNotIndexedButStillResolved() throws Exception {
		Path generated = workspace.resolve("app/src/main/kotlin/com/example/app/generated/GenService.kt");
		write(generated, """
				package com.example.app.generated

				import org.springframework.stereotype.Service

				@Service
				class GenService
				""");
		write(appController, Files.readString(appController).replace("coreService: CoreService", "genService: com.example.app.generated.GenService"));

		excluded = new ExcludedSourcePaths(List.of("**/generated/**"));
		indexer.initializeProject(app, true);

		assertThat(published).doesNotContainKey(uri(generated));
		assertThat(beans("genService")).isEmpty();
		assertThat(published).containsKey(uri(appController));
		assertThat(injectionTypes("appController")).containsExactly("com.example.app.generated.GenService");

		// and it is indexed when it is not excluded anymore
		excluded = ExcludedSourcePaths.NONE;
		indexer.initializeProject(app, true);
		assertThat(beans("genService")).hasSize(1);
	}

	// ---- what was published

	private List<Bean> beans(String name) {
		return published.values().stream().flatMap(List::stream)
				.filter(Bean.class::isInstance).map(Bean.class::cast)
				.filter(bean -> bean.getName().equals(name))
				.toList();
	}

	private Bean bean(String name) {
		List<Bean> beans = beans(name);
		assertThat(beans).hasSize(1);
		return beans.get(0);
	}

	private List<String> injectionTypes(String beanName) {
		InjectionPoint[] injectionPoints = bean(beanName).getInjectionPoints();
		return injectionPoints == null ? List.of() : List.of(injectionPoints).stream().map(InjectionPoint::getType).toList();
	}

	private List<String> mappingPaths(String beanName) {
		return bean(beanName).getChildren().stream()
				.filter(RequestMappingIndexElement.class::isInstance).map(RequestMappingIndexElement.class::cast)
				.map(RequestMappingIndexElement::getPath)
				.toList();
	}

	// ---- the projects

	private static CPE source(Path folder, boolean own) {
		CPE cpe = CPE.source(folder.toFile(), folder.getParent().getParent().getParent().resolve("target/classes").toFile());
		cpe.setOwn(own);
		cpe.setTest(false);
		cpe.setJavaContent(true);
		return cpe;
	}

	private static IJavaProject project(String name, Path location, List<CPE> binaries, List<CPE> sources, Jre jre) {
		List<CPE> entries = new ArrayList<>(binaries);
		entries.addAll(sources);

		IClasspath classpath = new IClasspath() {
			@Override public String getName() { return name; }
			@Override public Collection<CPE> getClasspathEntries() { return entries; }
			@Override public Jre getJre() { return jre; }
		};

		return new IJavaProject() {
			@Override public IClasspath getClasspath() { return classpath; }
			@Override public IProjectBuild getProjectBuild() { return null; }
			@Override public ClasspathIndex getIndex() { throw new AssertionError("the index of the project is asked for"); }
			@Override public URI getLocationUri() { return location.toUri(); }
			@Override public boolean exists() { return true; }
			@Override public Map<String, String> getJavaCoreOptions() { return Map.of(); }
		};
	}

	private static DocumentDescriptor descriptor(Path file) {
		return DocumentDescriptor.createFromFile(file.toString());
	}

	private static String uri(Path file) {
		return descriptor(file).getDocURI();
	}

	private static void write(Path file, String content) throws Exception {
		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
	}

}
