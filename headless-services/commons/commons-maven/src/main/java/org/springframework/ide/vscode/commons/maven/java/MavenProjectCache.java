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

import org.springframework.ide.vscode.commons.languageserver.Sts4LanguageServer;
import org.springframework.ide.vscode.commons.languageserver.java.AbstractFileToProjectCache;
import org.springframework.ide.vscode.commons.languageserver.java.JavadocService;
import org.springframework.ide.vscode.commons.maven.MavenCore;

/**
 * Cache for Maven projects
 *
 * @author Alex Boyko
 */
public class MavenProjectCache extends AbstractFileToProjectCache<MavenJavaProject> {

	private MavenCore maven;
	private JavadocService javadocService;

	public MavenProjectCache(Sts4LanguageServer server, MavenCore maven, boolean asyncUpdate, Path projectCacheFolder, JavadocService javadocService) {
		super(server, asyncUpdate, projectCacheFolder);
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
}
