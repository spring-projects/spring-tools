/*******************************************************************************
 * Copyright (c) 2016, 2026 Pivotal, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Pivotal, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.commons.maven.java;

import java.io.File;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import org.apache.maven.project.MavenProject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ide.vscode.commons.languageserver.Sts4LanguageServer;
import org.springframework.ide.vscode.commons.languageserver.java.AbstractFileToProjectCache;
import org.springframework.ide.vscode.commons.languageserver.java.JavadocService;
import org.springframework.ide.vscode.commons.maven.MavenCore;
import org.springframework.ide.vscode.commons.maven.MavenException;

/**
 * Cache for Maven projects
 *
 * @author Alex Boyko
 */
public class MavenProjectCache extends AbstractFileToProjectCache<MavenJavaProject> {

	private static final Logger log = LoggerFactory.getLogger(MavenProjectCache.class);

	private MavenCore maven;
	private JavadocService javadocService;

	public MavenProjectCache(Sts4LanguageServer server, MavenCore maven, Path projectCacheFolder, JavadocService javadocService) {
		super(server, projectCacheFolder);
		this.maven = maven;
		this.javadocService = javadocService;
	}

	@Override
	protected boolean update(MavenJavaProject project) throws Exception {
		return project.update();
	}

	@Override
	protected MavenJavaProject createProject(File pomFile) throws Exception {
		MavenJavaProject mavenJavaProject = MavenJavaProject.create(getFileObserver(),
				maven,
				pomFile,
				projectCacheFolder == null ? null : pomFile.getParentFile().toPath().resolve(projectCacheFolder),
				javadocService
			);
		loadModel(mavenJavaProject);
		return mavenJavaProject;
	}

	/**
	 * A directory with a <code>pom.xml</code> holds a Maven build: its project and the projects of its modules,
	 * recursively, are registered.
	 */
	@Override
	public boolean discoverProjects(File directory) {
		File pom = new File(directory, MavenCore.POM_XML);
		if (!pom.isFile()) {
			return false;
		}
		log.info("Found Maven project: {}", pom.getAbsolutePath());
		File normalizedPom = pom.toPath().toAbsolutePath().normalize().toFile();
		project(normalizedPom);
		registerModules(normalizedPom, new HashSet<>());
		return true;
	}

	/**
	 * The visited set prevents cycles and duplicate processing.
	 */
	private void registerModules(File pomFile, Set<Path> visited) {
		Path pomPath = pomFile.toPath().toAbsolutePath().normalize();
		if (!visited.add(pomPath)) {
			return;
		}

		MavenProject project;
		try {
			project = maven.readProject(pomFile, false);
		}
		catch (MavenException | RuntimeException e) {
			log.debug("Cannot read Maven project model, module discovery may be incomplete: {}", pomPath, e);
			return;
		}

		File parentDir = pomFile.getAbsoluteFile().getParentFile();
		if (parentDir == null) {
			return;
		}

		for (String module : project.getModules()) {
			File modulePom = new File(new File(parentDir, module), MavenCore.POM_XML);
			if (!modulePom.isFile()) {
				continue;
			}

			Path modulePath = modulePom.toPath().toAbsolutePath().normalize();
			if (visited.contains(modulePath)) {
				continue;
			}

			log.debug("Found Maven module: {}", modulePath);
			File normalizedPom = modulePath.toFile();
			project(normalizedPom);
			registerModules(normalizedPom, visited);
		}
	}
}
