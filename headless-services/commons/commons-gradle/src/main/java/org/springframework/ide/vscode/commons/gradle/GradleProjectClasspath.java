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
import java.net.MalformedURLException;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.gradle.tooling.model.build.BuildEnvironment;
import org.gradle.tooling.model.DomainObjectSet;
import org.gradle.tooling.model.UnsupportedMethodException;
import org.gradle.tooling.model.idea.IdeaContentRoot;
import org.gradle.tooling.model.idea.IdeaDependency;
import org.gradle.tooling.model.idea.IdeaJavaLanguageSettings;
import org.gradle.tooling.model.idea.IdeaModule;
import org.gradle.tooling.model.idea.IdeaProject;
import org.gradle.tooling.model.idea.IdeaSingleEntryLibraryDependency;
import org.gradle.tooling.model.idea.IdeaSourceDirectory;
import org.gradle.tooling.model.java.InstalledJdk;
import org.springframework.ide.vscode.commons.java.IClasspath;
import org.springframework.ide.vscode.commons.java.JavaUtils;
import org.springframework.ide.vscode.commons.protocol.java.Classpath;
import org.springframework.ide.vscode.commons.protocol.java.Classpath.CPE;
import org.springframework.ide.vscode.commons.protocol.java.Jre;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableList.Builder;

/**
 * Implementation of {@link IClasspath} for Gradle projects
 *
 * @author Alex Boyko
 *
 */
public class GradleProjectClasspath implements IClasspath {

	private static final String JAVA_HOME = "java.home";
	private static final String JAVA_RUNTIME_VERSION = "java.runtime.version";
	private static final String JAVA_BOOT_CLASS_PATH = "sun.boot.class.path";

	private static final Set<String> COMPILED_LANGUAGES = Set.of("java", "groovy", "kotlin", "scala");

	private IdeaProject ideaProject;
	private IdeaModule project;
	private File projectDir;
	private BuildEnvironment buildEnvironment;

	public GradleProjectClasspath(GradleCore gradle, File projectDir) throws GradleException {
		super();
		this.projectDir = projectDir;
		this.ideaProject = gradle.getModel(projectDir, IdeaProject.class);
		this.project = findModule(ideaProject, projectDir);
		this.buildEnvironment = gradle.getModel(projectDir, BuildEnvironment.class);
	}

	@Override
	public ImmutableList<CPE> getClasspathEntries() throws Exception {
		if (project == null) {
			return ImmutableList.of();
		} else {
			Builder<CPE> entries = ImmutableList.builder();
			getJreLibs().forEach(path -> {
				CPE cpe = CPE.binary(path.toString());
				String javaVersion = JavaUtils.getJavaRuntimeMinorVersion(getJdkVersion());
				if (javaVersion == null) {
					javaVersion = "8";
				}
				String urlStr = "https://docs.oracle.com/javase/" + javaVersion + "/docs/api/";
				try {
					cpe.setJavadocContainerUrl(URI.create(urlStr).toURL());
				} catch (MalformedURLException e) {
					log.error("Invalid javadoc URL: " + urlStr, e);
				}
				cpe.setSystem(true);
				entries.add(cpe);
			});

			Set<File> libraries = new LinkedHashSet<>();
			for (IdeaDependency dep : project.getDependencies()) {
				if (dep instanceof IdeaSingleEntryLibraryDependency lib && lib.getFile() != null) {
					libraries.add(lib.getFile().getAbsoluteFile());
				}
			}
			for (File lib : libraries) {
				entries.add(new CPE(Classpath.ENTRY_KIND_BINARY, lib.getAbsolutePath()));
			}

			for (IdeaContentRoot root : project.getContentRoots()) {
				// Java content is what gets compiled (java, groovy, kotlin...) as opposed to resources
				addSourceEntries(entries, root.getSourceDirectories(), true, false);
				addSourceEntries(entries, root.getTestDirectories(), true, true);
				addSourceEntries(entries, resourceDirectories(root, false), false, false);
				addSourceEntries(entries, resourceDirectories(root, true), false, true);
			}
			return entries.build();
		}
	}

	private void addSourceEntries(Builder<CPE> entries, Collection<? extends IdeaSourceDirectory> dirs, boolean javaContent, boolean test) {
		for (IdeaSourceDirectory sf : dirs) {
			File dir = sf.getDirectory();
			if (dir == null || !dir.isDirectory()) {
				continue;
			}
			CPE cpe = CPE.source(dir.getAbsoluteFile(), outputFolder(dir, javaContent, test));
			cpe.setOwn(true);
			cpe.setTest(test);
			cpe.setJavaContent(javaContent);
			entries.add(cpe);
		}
	}

	/**
	 * Gradle's conventional output locations: <code>build/classes/&lt;language&gt;/&lt;sourceSet&gt;</code>
	 * for compiled sources and <code>build/resources/&lt;sourceSet&gt;</code> for resources. The Tooling API
	 * doesn't provide actual output locations for JVM projects.
	 */
	private File outputFolder(File sourceDir, boolean javaContent, boolean test) {
		File buildDir = buildDirectory();
		String sourceSet = test ? "test" : "main";
		if (javaContent) {
			String language = sourceDir.getName().toLowerCase();
			return new File(buildDir, "classes/" + (COMPILED_LANGUAGES.contains(language) ? language : "java") + "/" + sourceSet);
		} else {
			return new File(buildDir, "resources/" + sourceSet);
		}
	}

	private File buildDirectory() {
		try {
			File buildDir = project.getGradleProject().getBuildDirectory();
			if (buildDir != null) {
				return buildDir;
			}
		} catch (UnsupportedMethodException e) {
			// fall through to the default
		}
		return new File(projectDir, "build");
	}

	private static Collection<? extends IdeaSourceDirectory> resourceDirectories(IdeaContentRoot root, boolean test) {
		try {
			DomainObjectSet<? extends IdeaSourceDirectory> dirs = test ? root.getTestResourceDirectories() : root.getResourceDirectories();
			return dirs;
		} catch (UnsupportedMethodException e) {
			// Gradle older than 4.7 doesn't report resource folders
			return Set.of();
		}
	}

	private static IdeaModule findModule(IdeaProject ideaProject, File projectDir) {
		if (ideaProject == null) {
			return null;
		}
		File dir = projectDir.getAbsoluteFile();
		IdeaModule first = null;
		for (IdeaModule module : ideaProject.getModules()) {
			if (first == null) {
				first = module;
			}
			File moduleDir = module.getGradleProject() == null ? null : module.getGradleProject().getProjectDirectory();
			if (moduleDir != null && sameFile(moduleDir, dir)) {
				return module;
			}
		}
		return first;
	}

	private static boolean sameFile(File a, File b) {
		try {
			return a.getCanonicalFile().equals(b.getCanonicalFile());
		} catch (IOException e) {
			return a.getAbsoluteFile().equals(b.getAbsoluteFile());
		}
	}

	@Override
	public String getName() {
		return project == null ? null : project.getGradleProject().getName();
	}
	
	@Override
	public Jre getJre() {
		return new Jre(getJavaRuntimeVersion(), getJavaHome().map(Path::toString).orElse(null));
	}

	public String getGradleVersion()  throws GradleException {
		if (buildEnvironment == null) {
			throw new GradleException(new Exception("Cannot find Gradle version"));
		} else {
			return buildEnvironment.getGradle().getGradleVersion();
		}
	}

	public File getGradleHome() throws GradleException {
		if (buildEnvironment == null) {
			throw new GradleException(new Exception("Cannot find Gradle home folder"));
		} else {
			return buildEnvironment.getGradle().getGradleUserHome();
		}
	}

	private IdeaJavaLanguageSettings javaLanguageSettings() {
		try {
			return ideaProject == null ? null : ideaProject.getJavaLanguageSettings();
		} catch (UnsupportedMethodException e) {
			return null;
		}
	}

	private InstalledJdk jdk() {
		IdeaJavaLanguageSettings settings = javaLanguageSettings();
		if (settings != null) {
			try {
				return settings.getJdk();
			} catch (UnsupportedMethodException e) {
				// ignore
			}
		}
		return null;
	}

	/**
	 * Version of the JDK that the {@link #getJavaHome()} belongs to
	 */
	private String getJdkVersion() {
		InstalledJdk jdk = jdk();
		return jdk != null && jdk.getJavaVersion() != null ? jdk.getJavaVersion().toString() : System.getProperty(JAVA_RUNTIME_VERSION);
	}

	/**
	 * Java version of the project, i.e. its language level (which accounts for source compatibility and
	 * toolchains settings). Falls back to the version of the JDK running the build.
	 */
	public String getJavaRuntimeVersion() {
		IdeaJavaLanguageSettings settings = javaLanguageSettings();
		if (settings != null && settings.getLanguageLevel() != null) {
			return settings.getLanguageLevel().toString();
		}
		return getJdkVersion();
	}

	public Optional<Path> getJavaHome() {
		InstalledJdk jdk = jdk();
		if (jdk != null && jdk.getJavaHome() != null) {
			return Optional.of(jdk.getJavaHome().toPath());
		}
		if (buildEnvironment == null) {
			return Optional.of(Paths.get(System.getProperty(JAVA_HOME)));
		} else {
			return Optional.of(buildEnvironment.getJava().getJavaHome().toPath());
		}
	}
	
	private Stream<Path> getJreLibs() {
		return JavaUtils.jreLibs(() -> JavaUtils.getJavaRuntimeMinorVersion(getJdkVersion()), this::getJavaHome, () -> System.getProperty(JAVA_BOOT_CLASS_PATH));
	}

	@Override
	public boolean equals(Object obj) {
		if (obj instanceof GradleProjectClasspath) {
			return super.equals(obj);
		}
		return false;
	}

}
