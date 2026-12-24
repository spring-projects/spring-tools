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
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.gradle.tooling.model.build.BuildEnvironment;
import org.gradle.tooling.model.idea.IdeaContentRoot;
import org.gradle.tooling.model.idea.IdeaDependency;
import org.gradle.tooling.model.idea.IdeaJavaLanguageSettings;
import org.gradle.tooling.model.idea.IdeaModule;
import org.gradle.tooling.model.idea.IdeaModuleDependency;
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

	/**
	 * @param model the model of the build the project is part of
	 * @param projectDir directory of the project, i.e. the module of the build
	 */
	public GradleProjectClasspath(GradleBuildModel model, File projectDir) throws GradleException {
		super();
		this.projectDir = projectDir;
		this.ideaProject = model.ideaProject();
		this.project = findModule(ideaProject, projectDir);
		this.buildEnvironment = model.environment();
	}

	@Override
	public ImmutableList<CPE> getClasspathEntries() throws Exception {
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

		// projects of the build that the project depends on, like the peer projects of a Maven project
		for (IdeaModule dependency : dependencyModules()) {
			for (IdeaContentRoot root : dependency.getContentRoots()) {
				addSourceEntries(entries, dependency, root.getSourceDirectories(), true, false, false);
			}
		}

		for (IdeaContentRoot root : project.getContentRoots()) {
			// Java content is what gets compiled (java, groovy, kotlin...) as opposed to resources
			addSourceEntries(entries, project, root.getSourceDirectories(), true, false, true);
			addSourceEntries(entries, project, root.getTestDirectories(), true, true, true);
			addSourceEntries(entries, project, root.getResourceDirectories(), false, false, true);
			addSourceEntries(entries, project, root.getTestResourceDirectories(), false, true, true);
		}
		return entries.build();
	}

	/**
	 * The other modules of the build that the project depends on. The model lists the modules that the project
	 * depends on transitively too, the same way it lists jars, see {@link #getClasspathEntries()}.
	 */
	private Collection<IdeaModule> dependencyModules() {
		Set<IdeaModule> modules = new LinkedHashSet<>();
		for (IdeaDependency dep : project.getDependencies()) {
			if (dep instanceof IdeaModuleDependency moduleDependency) {
				findModule(moduleDependency.getTargetModuleName()).filter(m -> m != project).ifPresent(modules::add);
			}
		}
		return modules;
	}

	private Optional<IdeaModule> findModule(String name) {
		for (IdeaModule module : ideaProject.getModules()) {
			if (module.getName().equals(name)) {
				return Optional.of(module);
			}
		}
		return Optional.empty();
	}

	private void addSourceEntries(Builder<CPE> entries, IdeaModule module, Collection<? extends IdeaSourceDirectory> dirs, boolean javaContent, boolean test, boolean own) {
		for (IdeaSourceDirectory sf : dirs) {
			File dir = sf.getDirectory();
			if (dir == null || !dir.isDirectory()) {
				continue;
			}
			CPE cpe = CPE.source(dir.getAbsoluteFile(), outputFolder(module, dir, javaContent, test));
			cpe.setOwn(own);
			if (!own) {
				// a source folder of another project of the build, which tells the project it belongs to
				File moduleDir = module.getGradleProject().getProjectDirectory();
				Map<String, String> extra = new HashMap<>();
				extra.put(CPE.EXTRA_PROJECT_LOCATION, moduleDir.getAbsolutePath());
				extra.put(CPE.EXTRA_PROJECT_NAME, module.getGradleProject().getName());
				cpe.setExtra(extra);
			}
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
	private File outputFolder(IdeaModule module, File sourceDir, boolean javaContent, boolean test) {
		File buildDir = module.getGradleProject().getBuildDirectory();
		String sourceSet = test ? "test" : "main";
		if (javaContent) {
			String language = sourceDir.getName().toLowerCase();
			return new File(buildDir, "classes/" + (COMPILED_LANGUAGES.contains(language) ? language : "java") + "/" + sourceSet);
		} else {
			return new File(buildDir, "resources/" + sourceSet);
		}
	}

	private static IdeaModule findModule(IdeaProject ideaProject, File projectDir) throws GradleException {
		File dir = projectDir.getAbsoluteFile();
		for (IdeaModule module : ideaProject.getModules()) {
			File moduleDir = module.getGradleProject().getProjectDirectory();
			if (moduleDir != null && GradleCore.sameFile(moduleDir, dir)) {
				return module;
			}
		}
		throw new GradleException(new Exception("No Gradle project found in " + projectDir));
	}

	/**
	 * The build file of the project as Gradle has it, which is the conventional one for a project that has none,
	 * i.e. it may not exist.
	 */
	public Optional<File> getBuildFile() {
		try {
			File script = project.getGradleProject().getBuildScript().getSourceFile();
			if (script == null) {
				return Optional.empty();
			}
			// Gradle reports files without symbolic links, the project directory may have some
			File dir = script.getParentFile();
			return Optional.of(dir != null && GradleCore.sameFile(dir, projectDir) ? new File(projectDir, script.getName()) : script);
		} catch (RuntimeException e) {
			log.warn("Cannot determine the build file of the project in {}", projectDir, e);
			return Optional.empty();
		}
	}

	/**
	 * @return the names of the tasks of the project, <code>null</code> if they are not known
	 */
	public Set<String> getTaskNames() {
		try {
			return project.getGradleProject().getTasks().stream().map(task -> task.getName()).collect(Collectors.toUnmodifiableSet());
		} catch (RuntimeException e) {
			log.warn("Cannot determine the tasks of the project in {}", projectDir, e);
			return null;
		}
	}

	@Override
	public String getName() {
		return project.getGradleProject().getName();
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
		return ideaProject == null ? null : ideaProject.getJavaLanguageSettings();
	}

	private InstalledJdk jdk() {
		IdeaJavaLanguageSettings settings = javaLanguageSettings();
		return settings == null ? null : settings.getJdk();
	}

	/**
	 * Version of the JDK that the {@link #getJavaHome()} belongs to.
	 * <p>
	 * Read from the JDK's <code>release</code> file rather than from the Tooling API model. The model
	 * uses <code>org.gradle.api.JavaVersion</code> enum, which a Tooling API client cannot deserialize
	 * for Java versions it doesn't know about, i.e. newer than the client itself.
	 */
	private String getJdkVersion() {
		String version = getJavaHome().map(GradleProjectClasspath::readJavaVersion).orElse(null);
		return version != null ? version : System.getProperty(JAVA_RUNTIME_VERSION);
	}

	private static String readJavaVersion(Path javaHome) {
		Path release = javaHome.resolve("release");
		if (Files.isRegularFile(release)) {
			try (Stream<String> lines = Files.lines(release)) {
				return lines.filter(l -> l.startsWith("JAVA_VERSION="))
						.map(l -> l.substring("JAVA_VERSION=".length()).replace("\"", "").trim())
						.findFirst().orElse(null);
			} catch (IOException | RuntimeException e) {
				log.warn("Cannot read Java version from {}", release, e);
			}
		}
		return null;
	}

	/**
	 * Java version of the project, i.e. its language level (which accounts for source compatibility and
	 * toolchains settings). Falls back to the version of the JDK running the build.
	 */
	public String getJavaRuntimeVersion() {
		try {
			IdeaJavaLanguageSettings settings = javaLanguageSettings();
			if (settings != null && settings.getLanguageLevel() != null) {
				return settings.getLanguageLevel().toString();
			}
		} catch (RuntimeException e) {
			// Java version unknown to this Tooling API client
			log.warn("Cannot determine Java language level of the project", e);
		}
		return getJdkVersion();
	}

	public Optional<Path> getJavaHome() {
		try {
			InstalledJdk jdk = jdk();
			if (jdk != null && jdk.getJavaHome() != null) {
				return Optional.of(jdk.getJavaHome().toPath());
			}
		} catch (RuntimeException e) {
			log.warn("Cannot determine JDK of the project", e);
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
