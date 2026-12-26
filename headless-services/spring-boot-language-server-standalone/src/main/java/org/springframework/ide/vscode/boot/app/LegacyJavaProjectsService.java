/*******************************************************************************
 * Copyright (c) 2025, 2026 Broadcom, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Broadcom, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.app;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.ide.vscode.boot.jdt.ls.JavaProjectsService;
import org.springframework.ide.vscode.commons.gradle.GradleCore;
import org.springframework.ide.vscode.commons.gradle.GradleProjectCache;
import org.springframework.ide.vscode.commons.gradle.GradleProjectFinder;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.java.IJavadocProvider;
import org.springframework.ide.vscode.commons.javadoc.JavaDocProviders;
import org.springframework.ide.vscode.commons.languageserver.java.CompositeJavaProjectFinder;
import org.springframework.ide.vscode.commons.languageserver.java.CompositeProjectOvserver;
import org.springframework.ide.vscode.commons.languageserver.java.ProjectChangeNotifier;
import org.springframework.ide.vscode.commons.languageserver.java.ProjectObserver;
import org.springframework.ide.vscode.commons.languageserver.util.SimpleLanguageServer;
import org.springframework.ide.vscode.commons.maven.MavenCore;
import org.springframework.ide.vscode.commons.maven.java.MavenProjectCache;
import org.springframework.ide.vscode.commons.maven.java.MavenProjectFinder;
import org.springframework.ide.vscode.commons.protocol.java.Classpath.CPE;

/**
 * Implementation of {@link JavaProjectsService} for standalone mode (no JDT Language Server).
 * Uses Maven and Gradle project caches to discover projects directly from the workspace,
 * and Jandex for type indexing (via {@code LegacyJavaProject}).
 *
 * <p>This class mirrors the setup in {@code BootLanguageServerHarness.createTestDefault()}.
 * Its presence on the classpath causes {@link BootLanguageServerBootApp} to skip creating
 * the JDT-LS-backed {@code JavaProjectsService} bean.
 */
public class LegacyJavaProjectsService implements JavaProjectsService, ApplicationListener<ContextRefreshedEvent>, ProjectChangeNotifier {

	private static final Logger log = LoggerFactory.getLogger(LegacyJavaProjectsService.class);

	static final Set<String> IGNORED_DIRECTORIES = Set.of(
			"target", "node_modules", "build", ".git", "bin"
	);

	private final CompositeJavaProjectFinder projectFinder;
	private final CompositeProjectOvserver projectObserver;
	private final MavenProjectCache mavenProjectCache;
	private final GradleProjectCache gradleProjectCache;
	private final StandaloneProperties properties;

	public LegacyJavaProjectsService(SimpleLanguageServer server, StandaloneProperties properties) {
		this.properties = properties;
		this.mavenProjectCache = new MavenProjectCache(server, MavenCore.getDefault(), null, (uri, cpe) -> JavaDocProviders.createFor(cpe));
		this.mavenProjectCache.setAlwaysFireEventOnFileChanged(true);

		this.gradleProjectCache = new GradleProjectCache(server, GradleCore.getDefault(), null, (uri, cpe) -> JavaDocProviders.createFor(cpe));
		this.gradleProjectCache.setAlwaysFireEventOnFileChanged(true);
		
		this.projectFinder = new CompositeJavaProjectFinder();
		projectFinder.addJavaProjectFinder(new MavenProjectFinder(mavenProjectCache));
		projectFinder.addJavaProjectFinder(new GradleProjectFinder(gradleProjectCache));

		this.projectObserver = new CompositeProjectOvserver(Arrays.asList(mavenProjectCache, gradleProjectCache));
	}
	
	public void onApplicationEvent(ContextRefreshedEvent event) {
		discoverProjects();
	}

	@Override
	public Optional<IJavaProject> find(TextDocumentIdentifier doc) {
		return projectFinder.find(doc);
	}

	@Override
	public Collection<? extends IJavaProject> all() {
		return projectFinder.all();
	}

	@Override
	public Map<File, String> loadFailures() {
		Map<File, String> failures = new HashMap<>(mavenProjectCache.loadFailures());
		failures.putAll(gradleProjectCache.loadFailures());
		return failures;
	}

	@Override
	public String loadError(IJavaProject project) {
		String mavenError = mavenProjectCache.loadError(project);
		return mavenError != null ? mavenError : gradleProjectCache.loadError(project);
	}

	@Override
	public void addListener(ProjectObserver.Listener listener) {
		projectObserver.addListener(listener);
	}

	@Override
	public void removeListener(ProjectObserver.Listener listener) {
		projectObserver.removeListener(listener);
	}
	
	@Override
	public synchronized void notifyProjectsChanged(boolean clean) {
		if (clean) {
			// Anything may have changed, e.g. after a git checkout: start over. The projects are removed and discovered
			// again below, which loads their models and indexes them from scratch.
			mavenProjectCache.clear();
			gradleProjectCache.clear();
		} else {
			this.projectObserver.notifyProjectsChanged(clean);
		}
		// Pick up build files that appeared after startup (new modules, generated projects, git
		// checkouts), or all of them after a clean start. project(file) only fires "created" for
		// keys that are not cached yet, so projects that were notified as changed above are not
		// indexed a second time.
		discoverProjects();
	}

	public void removeProjectsUnder(Path directory) {
		mavenProjectCache.removeProjectsUnder(directory);
		gradleProjectCache.removeProjectsUnder(directory);
	}

	/** Scans the configured project directory for build files that are not cached yet. */
	public void discoverProjects() {
		String projectDir = properties.getProjectDir();
		if (projectDir != null && !projectDir.isEmpty()) {
			initializeProject(new File(projectDir));
		}
	}

	@Override
	public boolean isSupported() {
		return projectObserver.isSupported();
	}

	public void initializeProject(File projectRoot) {
		if (projectRoot == null || !projectRoot.exists() || !projectRoot.isDirectory()) {
			return;
		}
		log.info("Initializing workspace project directory: {}", projectRoot.getAbsolutePath());
		try {
			Files.walkFileTree(projectRoot.toPath(), EnumSet.noneOf(FileVisitOption.class), 10, new SimpleFileVisitor<Path>() {
				@Override
				public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
					String name = dir.getFileName().toString();
					if (IGNORED_DIRECTORIES.contains(name)) {
						return FileVisitResult.SKIP_SUBTREE;
					}

					File dirFile = dir.toFile();
					// finding the projects of a build, e.g. its modules, is up to the cache of that kind of build
					if (mavenProjectCache.discoverProjects(dirFile) || gradleProjectCache.discoverProjects(dirFile)) {
						return FileVisitResult.SKIP_SUBTREE;
					}

					return FileVisitResult.CONTINUE;
				}
				@Override
				public FileVisitResult visitFileFailed(Path file, IOException exc) {
					return FileVisitResult.CONTINUE;
				}
			});
		} catch (Exception e) {
			// ignore
		}
	}

	@Override
	public IJavadocProvider javadocProvider(URI projectUri, CPE classpathEntry) {
		return JavaDocProviders.createFor(classpathEntry);
	}

}
