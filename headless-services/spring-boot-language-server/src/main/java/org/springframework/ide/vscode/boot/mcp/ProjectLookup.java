/*******************************************************************************
 * Copyright (c) 2026 Broadcom
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Broadcom - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.mcp;

import java.io.File;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.stereotype.Component;

/**
 * Resolves workspace projects by name on behalf of the MCP tools.
 *
 * <p>MCP tools identify a project by its IDE project name (as returned by {@code getProjectList}),
 * matched case-insensitively, rather than by document URI. This component centralizes that lookup
 * so the individual tool classes do not each repeat it.
 *
 * @author Martin Lippert
 */
@Component
public class ProjectLookup {

	private final JavaProjectFinder projectFinder;

	public ProjectLookup(JavaProjectFinder projectFinder) {
		this.projectFinder = projectFinder;
	}

	/**
	 * All Java projects currently known in the workspace.
	 */
	public Collection<? extends IJavaProject> all() {
		return projectFinder.all();
	}

	/**
	 * Build files whose project model cannot be loaded, mapped to the reason. There is no project for these build files.
	 */
	public Map<File, String> loadFailures() {
		return projectFinder.loadFailures();
	}

	/**
	 * The reason why the model of the project cannot be loaded again after its build file changed, or null if the
	 * model of the project is up to date. The project keeps its previous model in that case.
	 */
	public String loadError(IJavaProject project) {
		return projectFinder.loadError(project);
	}

	/**
	 * Finds the project with the given name, matching case-insensitively.
	 *
	 * @param projectName the IDE project name to look for
	 * @return the matching project, or empty if no project has that name
	 */
	public Optional<? extends IJavaProject> find(String projectName) {
		return projectFinder.all().stream()
				.filter(project -> project.getElementName().equalsIgnoreCase(projectName))
				.findFirst();
	}

	/**
	 * Same as {@link #find(String)}, but fails instead of returning empty when no project matches.
	 *
	 * @param projectName the IDE project name to look for
	 * @return the matching project, never null
	 * @throws IllegalArgumentException if no project with that name exists. Unchecked, so that the MCP tools report
	 *         its message to the client instead of an internal error
	 */
	public IJavaProject get(String projectName) {
		Optional<? extends IJavaProject> found = find(projectName);

		if (found.isEmpty()) {
			throw new IllegalArgumentException("project with name " + projectName + " not found" + describeLoadFailures());
		}
		return found.get();
	}

	private String describeLoadFailures() {
		Map<File, String> failures = loadFailures();
		if (failures.isEmpty()) {
			return "";
		}
		return failures.entrySet().stream()
				.map(failure -> failure.getKey() + ": " + failure.getValue())
				.collect(Collectors.joining("\n", "\nthe project model of these build files cannot be loaded:\n", ""));
	}

}
