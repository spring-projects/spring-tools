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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.file.Path;
import java.util.Collections;

import org.gradle.tooling.model.DomainObjectSet;
import org.gradle.tooling.model.idea.IdeaModule;
import org.gradle.tooling.model.idea.IdeaProject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * @author Martin Lippert
 */
class GradleProjectClasspathTest {

	@TempDir
	Path projectDir;

	/**
	 * https://github.com/spring-projects/spring-tools/issues/2135
	 * A Gradle model without a project for the folder must not result in a classpath without a name
	 */
	@Test
	@SuppressWarnings("unchecked")
	void folderWithoutGradleProjectCannotBeLoaded() throws Exception {
		File dir = projectDir.toFile();
		DomainObjectSet<IdeaModule> noModules = mock(DomainObjectSet.class);
		when(noModules.iterator()).thenReturn(Collections.emptyIterator());
		IdeaProject ideaProject = mock(IdeaProject.class);
		doReturn(noModules).when(ideaProject).getModules();
		GradleCore gradle = mock(GradleCore.class);
		when(gradle.getModel(dir, IdeaProject.class)).thenReturn(ideaProject);

		GradleException e = assertThrows(GradleException.class, () -> new GradleProjectClasspath(gradle, dir));

		assertTrue(e.getMessage().contains("No Gradle project found in " + dir), e.getMessage());
	}

}
