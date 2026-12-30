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

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.repository.ArtifactRepository;
import org.apache.maven.model.Model;
import org.apache.maven.project.MavenProject;
import org.springframework.ide.vscode.commons.maven.IMavenConfiguration;
import org.springframework.ide.vscode.commons.maven.MavenCore;
import org.springframework.ide.vscode.commons.maven.MavenException;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

/**
 * Shares resolved Maven projects between all the tests of a JVM. Every test runs with its own
 * language server, whose project cache starts out empty, so without this the same few test projects
 * are resolved again for almost every single test.
 *
 * <p>A project is read again when the content of its pom, or of one of its parent poms on disk,
 * changes. Changes to the local Maven repository are not noticed. The returned projects are shared,
 * callers must not modify them.
 *
 * @author Martin Lippert
 */
public class CachingMavenCore extends MavenCore {

	public static final CachingMavenCore INSTANCE = new CachingMavenCore();

	private record ProjectKey(File pom, boolean resolveDependencies) {}

	/**
	 * @param poms content of the poms the project was read from, <code>null</code> for a missing file
	 */
	private record CachedProject(MavenProject project, Map<Path, String> poms) {}

	private record ArtifactKey(String classifier, String groupId, String artifactId, String version, String type, String repositories) {}

	private record ResolvedArtifact(Artifact artifact, MavenException failure) {}

	// soft values: a Maven project holds on to its complete effective model
	private final Cache<ProjectKey, CachedProject> projects = CacheBuilder.newBuilder().softValues().build();

	private final Map<ArtifactKey, ResolvedArtifact> artifacts = new ConcurrentHashMap<>();

	CachingMavenCore() {
		super(IMavenConfiguration.DEFAULT);
	}

	@Override
	public MavenProject readProject(File pom, boolean resolveDependencies) throws MavenException {
		ProjectKey key = new ProjectKey(pom.getAbsoluteFile(), resolveDependencies);
		CachedProject cached = projects.getIfPresent(key);
		if (cached != null && isUpToDate(cached)) {
			return cached.project();
		}
		// read before the project is, a change in between then causes another read, not a stale project
		String pomContent = contentOf(key.pom().toPath());
		MavenProject project = super.readProject(pom, resolveDependencies);
		Map<Path, String> poms = parentPoms(project);
		poms.put(key.pom().toPath(), pomContent);
		projects.put(key, new CachedProject(project, poms));
		return project;
	}

	@Override
	public Artifact getSources(Artifact artifact, List<ArtifactRepository> repositories) throws MavenException {
		return resolve("sources", artifact, repositories, super::getSources);
	}

	@Override
	public Artifact getJavadoc(Artifact artifact, List<ArtifactRepository> repositories) throws MavenException {
		return resolve("javadoc", artifact, repositories, super::getJavadoc);
	}

	@FunctionalInterface
	private interface Resolver {
		Artifact resolve(Artifact artifact, List<ArtifactRepository> repositories) throws MavenException;
	}

	/**
	 * Failures are remembered as well: many libraries come without sources or javadoc in the local
	 * repository, and looking for them is as expensive as finding them.
	 */
	private Artifact resolve(String classifier, Artifact artifact, List<ArtifactRepository> repositories, Resolver resolver) throws MavenException {
		ArtifactKey key = new ArtifactKey(classifier, artifact.getGroupId(), artifact.getArtifactId(), artifact.getVersion(), artifact.getType(),
				repositories.stream().map(r -> r.getId() + "=" + r.getUrl()).collect(Collectors.joining(",")));
		ResolvedArtifact resolved = artifacts.get(key);
		if (resolved == null) {
			try {
				resolved = new ResolvedArtifact(resolver.resolve(artifact, repositories), null);
			} catch (MavenException e) {
				resolved = new ResolvedArtifact(null, e);
			}
			artifacts.put(key, resolved);
		}
		if (resolved.failure() != null) {
			throw resolved.failure();
		}
		return resolved.artifact();
	}

	private static boolean isUpToDate(CachedProject cached) {
		for (Map.Entry<Path, String> pom : cached.poms().entrySet()) {
			String content = contentOf(pom.getKey());
			if (content == null ? pom.getValue() != null : !content.equals(pom.getValue())) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Includes the places where a parent pom is looked for but does not exist, it may show up later.
	 */
	private static Map<Path, String> parentPoms(MavenProject project) {
		Map<Path, String> poms = new HashMap<>();
		for (MavenProject p = project; p != null && p.getFile() != null; p = p.getParent()) {
			Model model = p.getOriginalModel();
			String relativePath = model == null || model.getParent() == null ? null : model.getParent().getRelativePath();
			if (relativePath != null && !relativePath.isBlank()) {
				Path parent = p.getFile().getAbsoluteFile().toPath().resolveSibling(relativePath).normalize();
				if (Files.isDirectory(parent)) {
					parent = parent.resolve(MavenCore.POM_XML);
				}
				poms.put(parent, contentOf(parent));
			}
		}
		return poms;
	}

	private static String contentOf(Path file) {
		try {
			return Files.isRegularFile(file) ? new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1) : null;
		} catch (IOException e) {
			return null;
		}
	}

}
