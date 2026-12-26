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
import java.util.Collection;
import java.util.Optional;

import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.java.FileBasedJavaProjectFinder;

/**
 * Finder for Gradle Projects
 *
 * @author Alex Boyko
 *
 */
public class GradleProjectFinder extends FileBasedJavaProjectFinder {

	private GradleProjectCache cache;

	public GradleProjectFinder(GradleProjectCache cache) {
		super();
		this.cache = cache;
	}

	@Override
	public Optional<IJavaProject> find(File file) {
		if (file != null && file.exists()) {
			// the nearest directory upwards that is a project: a known one, which needs no build file of its own, or one with a build file
			for (File dir = file.isDirectory() ? file : file.getParentFile(); dir != null; dir = dir.getParentFile()) {
				if (cache.hasProject(dir) || GradleCore.findBuildFile(dir).isPresent()) {
					return Optional.ofNullable(cache.project(dir));
				}
			}

		}
		return Optional.empty();
	}

	@Override
	protected Optional<IJavaProject> findProjectByName(String name) {
		return cache.projectByName(name);
	}

	@Override
	public Collection<? extends IJavaProject> all() {
		return cache.all();
	}
}
