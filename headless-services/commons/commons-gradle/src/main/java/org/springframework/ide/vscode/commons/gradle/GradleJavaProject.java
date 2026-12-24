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

import java.io.File;
import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ide.vscode.commons.java.ClasspathFileBasedCache;
import org.springframework.ide.vscode.commons.java.DelegatingCachedClasspath;
import org.springframework.ide.vscode.commons.java.IClasspath;
import org.springframework.ide.vscode.commons.java.IProjectBuild;
import org.springframework.ide.vscode.commons.java.LegacyJavaProject;
import org.springframework.ide.vscode.commons.languageserver.java.JavadocService;
import org.springframework.ide.vscode.commons.protocol.java.ProjectBuild;
import org.springframework.ide.vscode.commons.util.FileObserver;

/**
 * Implementation of Gradle Java project
 *
 * @author Alex Boyko
 *
 */
public class GradleJavaProject extends LegacyJavaProject {

	private static final Logger log = LoggerFactory.getLogger(GradleJavaProject.class);

	private final File projectDir;

	private GradleJavaProject(FileObserver fileObserver, Path projectDataCache, IClasspath classpath, File projectDir, JavadocService javadocService) {
		super(fileObserver, projectDir.toURI(), projectDataCache, classpath, javadocService);
		this.projectDir = projectDir;
	}

	public static GradleJavaProject create(FileObserver fileObserver, GradleCore gradle, File gradleFile, Path projectDataCache, JavadocService javadocService) {
		return create(fileObserver, gradle::loadBuildModel, gradleFile.getParentFile(), projectDataCache, javadocService);
	}

	/**
	 * @param models provides the model of the build that the project belongs to, when the model of the project is loaded
	 * @param projectDir directory of the project. A project does not need a build file of its own.
	 */
	public static GradleJavaProject create(FileObserver fileObserver, GradleBuildModel.Provider models, File projectDir, Path projectDataCache, JavadocService javadocService) {
		File file = projectDataCache == null
				? null
				: projectDataCache.resolve(ClasspathFileBasedCache.CLASSPATH_DATA_CACHE_FILE).toFile();
		ClasspathFileBasedCache fileBasedCache = new ClasspathFileBasedCache(file);
		IClasspath classpath = new DelegatingCachedClasspath(
				() -> new GradleProjectClasspath(models.get(projectDir), projectDir),
				fileBasedCache
			);
		return new GradleJavaProject(fileObserver, projectDataCache, classpath, projectDir, javadocService);
	}

	public static GradleJavaProject create(FileObserver fileObserver, GradleCore gradle, File gradleFile, JavadocService javadocService) {
		GradleJavaProject project = create(fileObserver, gradle, gradleFile, null, javadocService);
		if (!project.getClasspath().isCached()) {
			try {
				project.getClasspath().update();
			} catch (Exception e) {
				log.error("", e);
			}
		}
		return project;
	}

	@Override
	public DelegatingCachedClasspath getClasspath() {
		return (DelegatingCachedClasspath) super.getClasspath();
	}

	/**
	 * The build file and the tasks of the project come from its model, once it is loaded. Gradle knows the build file
	 * of a project that has none too: the conventional one in the directory of the project, which does not exist.
	 * Until then it is the build file in the directory of the project, if there is one.
	 */
	@Override
	public IProjectBuild getProjectBuild() {
		Optional<File> buildFile = Optional.empty();
		Set<String> tasks = null;
		if (getClasspath().delegate() instanceof GradleProjectClasspath classpath) {
			buildFile = classpath.getBuildFile();
			tasks = classpath.getTaskNames();
		}
		URI buildFileUri = buildFile.or(() -> GradleCore.findBuildFile(projectDir)).map(File::toURI).orElse(null);
		return IProjectBuild.create(ProjectBuild.GRADLE_PROJECT_TYPE, buildFileUri, tasks);
	}

	boolean update() throws Exception {
		boolean changed = getClasspath().update();
		if (changed) {
			invalidateIndex(); // before the project cache notifies listeners about the change
		}
		return changed;
	}

	@Override
	public String toString() {
		return "GradleJavaProject("+getElementName()+")";
	}

}
