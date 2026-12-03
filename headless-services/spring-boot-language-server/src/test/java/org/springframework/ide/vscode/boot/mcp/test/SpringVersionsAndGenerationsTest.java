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
package org.springframework.ide.vscode.boot.mcp.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.mcp.SpringVersionsAndGenerations;
import org.springframework.ide.vscode.boot.mcp.SpringVersionsAndGenerations.ReleaseInformation;
import org.springframework.ide.vscode.boot.validation.generations.SpringProjectsProvider;
import org.springframework.ide.vscode.boot.validation.generations.json.Generation;
import org.springframework.ide.vscode.boot.validation.generations.json.Release;
import org.springframework.ide.vscode.boot.validation.generations.json.ResolvedSpringProject;
import org.springframework.ide.vscode.commons.Version;

class SpringVersionsAndGenerationsTest {

	@Test
	void latestCloudReleaseLooksPastNamedGenerations() throws Exception {
		Generation finchley = new Generation();
		finchley.setName("Finchley.x");
		Generation paddington = new Generation();
		paddington.setName("2026.0.x");
		paddington.setOssSupportEndDate("2027-12-31");
		paddington.setCommercialSupportEndDate("2028-12-31");

		Release release = mock(Release.class);
		when(release.getVersion()).thenReturn(Version.parse("2026.0.0"));
		when(release.getStatus()).thenReturn(Release.Status.GENERAL_AVAILABILITY);
		when(release.isCurrent()).thenReturn(true);

		ResolvedSpringProject cloud = mock(ResolvedSpringProject.class);
		when(cloud.getGenerations()).thenReturn(List.of(finchley, paddington));
		when(cloud.getReleasesDetails()).thenReturn(List.of(release));
		SpringProjectsProvider projects = mock(SpringProjectsProvider.class);
		when(projects.getProject("spring-cloud")).thenReturn(cloud);

		var tools = new SpringVersionsAndGenerations(projects, null, null);
		assertEquals(new ReleaseInformation("spring-cloud", "2026.0.0", "2027-12-31", "2028-12-31"),
				tools.getLatestReleaseInformation("spring-cloud"));
	}
}
