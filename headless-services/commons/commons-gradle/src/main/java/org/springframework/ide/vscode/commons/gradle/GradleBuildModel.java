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
package org.springframework.ide.vscode.commons.gradle;

import java.io.File;

import org.gradle.tooling.model.build.BuildEnvironment;
import org.gradle.tooling.model.idea.IdeaProject;

/**
 * What is loaded from Gradle for a build: its projects, i.e. all of its modules, and the environment it runs in.
 *
 * @author Alex Boyko
 */
public record GradleBuildModel(IdeaProject ideaProject, BuildEnvironment environment) {

	/**
	 * Provides the model of the build that a project directory belongs to
	 */
	@FunctionalInterface
	public interface Provider {
		GradleBuildModel get(File projectDir) throws GradleException;
	}

}
