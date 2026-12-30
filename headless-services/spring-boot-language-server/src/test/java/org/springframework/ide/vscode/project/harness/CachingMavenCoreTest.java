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
package org.springframework.ide.vscode.project.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ide.vscode.commons.maven.MavenException;

/**
 * @author Martin Lippert
 */
public class CachingMavenCoreTest {

	@TempDir Path dir;

	private final CachingMavenCore maven = new CachingMavenCore();

	private Path parentPom;
	private Path modulePom;

	@BeforeEach
	void setup() throws Exception {
		parentPom = dir.resolve("pom.xml");
		modulePom = Files.createDirectory(dir.resolve("module")).resolve("pom.xml");
		writeParent("aaa");
		writeModule("module-1");
	}

	@Test
	void unchangedProjectIsReadOnce() throws Exception {
		assertSame(read(true), read(true));
		assertSame(read(false), read(false));
		assertNotSame(read(true), read(false));
	}

	@Test
	void changedPomIsReadAgain() throws Exception {
		assertEquals("module-1", read(true).getArtifactId());
		FileTime modified = Files.getLastModifiedTime(modulePom);

		// same size and same timestamp
		writeModule("module-2");
		Files.setLastModifiedTime(modulePom, modified);

		assertEquals("module-2", read(true).getArtifactId());
	}

	@Test
	void changedParentPomIsReadAgain() throws Exception {
		MavenProject project = read(true);
		assertEquals("aaa", project.getProperties().getProperty("some.property"));

		// not checking for the new value: the embedded Maven has its own cache of parent poms
		writeParent("bbb");
		assertNotSame(project, read(true));
	}

	@Test
	void deletedPomIsNotServedFromTheCache() throws Exception {
		read(true);
		Files.delete(modulePom);
		assertThrows(MavenException.class, () -> read(true));
	}

	private MavenProject read(boolean resolveDependencies) throws MavenException {
		return maven.readProject(new File(modulePom.toString()), resolveDependencies);
	}

	private void writeParent(String property) throws Exception {
		Files.writeString(parentPom, """
				<project xmlns="http://maven.apache.org/POM/4.0.0">
					<modelVersion>4.0.0</modelVersion>
					<groupId>org.test</groupId>
					<artifactId>parent</artifactId>
					<version>1.0</version>
					<packaging>pom</packaging>
					<properties><some.property>%s</some.property></properties>
				</project>
				""".formatted(property));
	}

	private void writeModule(String artifactId) throws Exception {
		Files.writeString(modulePom, """
				<project xmlns="http://maven.apache.org/POM/4.0.0">
					<modelVersion>4.0.0</modelVersion>
					<parent>
						<groupId>org.test</groupId>
						<artifactId>parent</artifactId>
						<version>1.0</version>
					</parent>
					<artifactId>%s</artifactId>
				</project>
				""".formatted(artifactId));
	}

}
