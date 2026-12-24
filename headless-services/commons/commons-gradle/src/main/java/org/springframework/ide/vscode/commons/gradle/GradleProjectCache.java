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
import java.net.URI;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.gradle.tooling.model.idea.IdeaModule;
import org.gradle.tooling.model.idea.IdeaProject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ide.vscode.commons.languageserver.Sts4LanguageServer;
import org.springframework.ide.vscode.commons.languageserver.java.AbstractFileToProjectCache;
import org.springframework.ide.vscode.commons.languageserver.java.JavadocService;

/**
 * Tests whether document belongs to a Gradle project
 *
 * @author Alex Boyko
 *
 */
public class GradleProjectCache extends AbstractFileToProjectCache<GradleJavaProject> {

	private static final Logger log = LoggerFactory.getLogger(GradleProjectCache.class);

	/** directories of a build whose files are no build files that the model depends on */
	private static final Set<String> IGNORED_DIRECTORIES = Set.of("build", ".gradle", ".git", "node_modules", "target", "bin");

	private static final List<String> MODEL_FILE_GLOBS = List.of("**/*.gradle", "**/*.gradle.kts", "**/gradle.properties", "**/gradle-wrapper.properties", "**/*.versions.toml");

	/** per build root: the model of the build as loaded last. It is replaced when the build is reloaded. */
	private final Map<File, GradleBuildModel> models = new HashMap<>();

	/** per build root: why the model of the build cannot be loaded, while the build is being reloaded */
	private final Map<File, GradleException> reloadFailures = new HashMap<>();

	/** set once the subscription to changes of the files that the models of the builds depend on exists */
	private final AtomicBoolean subscribedToBuildFiles = new AtomicBoolean();

	/** per build root: the directories that projects were discovered in, they are searched again when the build changes */
	private final Map<File, Set<File>> discoveryDirectories = new ConcurrentHashMap<>();

	private GradleCore gradle;
	private JavadocService javadocService;

	public GradleProjectCache(Sts4LanguageServer server, GradleCore gradle, Path projectCacheFolder, JavadocService javadocService) {
		super(server, projectCacheFolder);
		this.gradle = gradle;
		this.javadocService = javadocService;
	}

	@Override
	protected boolean update(GradleJavaProject project) throws Exception {
		return project.update();
	}

	@Override
	protected List<String> modelFileGlobs(File gradleBuild) {
		return MODEL_FILE_GLOBS;
	}

	/**
	 * Gradle projects are identified by their directory, as a project does not need a build file of its own. A build
	 * file stands for the directory it is in.
	 */
	@Override
	public GradleJavaProject project(File file) {
		return super.project(toProjectDir(file));
	}

	private static File toProjectDir(File file) {
		if (file == null) {
			return null;
		}
		File dir = file.isFile() || file.getName().endsWith(".gradle") || file.getName().endsWith(".gradle.kts")
				? file.getAbsoluteFile().getParentFile() : file.getAbsoluteFile();
		return dir.toPath().normalize().toFile();
	}

	public boolean hasProject(File dir) {
		return cache.getIfPresent(toProjectDir(dir)) != null;
	}

	/** whether the directory has a build file or a settings file */
	private static boolean isBuild(File dir) {
		return GradleCore.findBuildFile(dir).isPresent() || GradleCore.findSettingsFileIn(dir).isPresent();
	}

	@Override
	protected GradleJavaProject createProject(File projectDir) throws Exception {
		GradleJavaProject gradleJavaProject = GradleJavaProject.create(getFileObserver(), this::model, projectDir,
				projectCacheFolder == null ? null : projectDir.toPath().resolve(projectCacheFolder),
				javadocService
			);
		loadModel(gradleJavaProject);
		return gradleJavaProject;
	}

	/**
	 * A directory with a build file or a settings file belongs to a Gradle build. The projects of the build are the
	 * modules of its model, which is loaded from the root of the build and includes the modules that have no build
	 * file of their own. If the directory is a root of a build all its modules are registered, otherwise the directory
	 * is a module and the modules under it are.
	 * <p>
	 * Modules without sources, e.g. a root that only configures its subprojects, are no projects, unless the build has
	 * none with sources.
	 */
	@Override
	public boolean discoverProjects(File directory) {
		if (!isBuild(directory)) {
			return false;
		}
		File dir = toProjectDir(directory);
		log.info("Found Gradle project: {}", dir);
		discoveryDirectories.computeIfAbsent(buildRoot(dir), r -> ConcurrentHashMap.newKeySet()).add(dir);
		registerProjects(dir, true);
		return true;
	}

	/**
	 * Registers the projects of the build that are in the directory.
	 *
	 * @param recordFailure whether a model that cannot be loaded is recorded as the load failure of the directory,
	 *                      which makes {@link #retry(File)} register the projects when it can be loaded. Not needed
	 *                      for a build that is registered already, its projects report the failure.
	 * @return the directories of these projects, <code>null</code> if the model of the build cannot be loaded
	 */
	private Set<File> registerProjects(File dir, boolean recordFailure) {
		IdeaProject model;
		try {
			model = model(dir).ideaProject();
		} catch (Exception e) {
			if (recordFailure) {
				project(dir); // records why the model cannot be loaded
			}
			return null;
		}

		// Gradle reports the directories of the modules without symbolic links, projects are known by their directory as the workspace has it
		List<File> modules = model.getModules().stream()
				.map(m -> inWorkspace(dir, m.getGradleProject().getProjectDirectory()))
				.filter(d -> d != null)
				.toList();
		List<File> withSources = model.getModules().stream()
				.filter(GradleProjectCache::hasSources)
				.map(m -> inWorkspace(dir, m.getGradleProject().getProjectDirectory()))
				.filter(d -> d != null)
				.toList();
		Set<File> projects = (withSources.isEmpty() ? modules.stream().filter(dir::equals) : withSources.stream())
				.collect(Collectors.toSet());
		projects.forEach(d -> {
			log.debug("Found Gradle project: {}", d);
			project(d);
		});
		if (modules.isEmpty()) {
			project(dir); // not a module of the model, records why
		}
		return projects;
	}

	/**
	 * The model of a build that could not be loaded when its projects were discovered can be loaded now: the
	 * projects of the build are discovered again, not just the directory is registered as a project.
	 */
	@Override
	protected void retry(File dir) {
		forgetLoadFailure(dir);
		if (isBuild(dir)) {
			registerProjects(dir, true);
		}
	}

	/**
	 * The directory of a module as the workspace has it, i.e. relative to the directory of the workspace that the module
	 * is in
	 *
	 * @return <code>null</code> if the module is not in the directory
	 */
	private static File inWorkspace(File dir, File moduleDir) {
		if (moduleDir == null) {
			return null;
		}
		Path realDir = GradleCore.realPath(dir.toPath());
		Path realModuleDir = GradleCore.realPath(moduleDir.toPath());
		return realModuleDir.startsWith(realDir) ? toProjectDir(dir.toPath().resolve(realDir.relativize(realModuleDir)).toFile()) : null;
	}

	// ---- the models of the builds

	/**
	 * The model of the build that the project directory belongs to. It is loaded when it is needed for the first time,
	 * and then reused by all projects of the build until the build is reloaded, see {@link #reloadBuild(File)}.
	 */
	private GradleBuildModel model(File projectDir) throws GradleException {
		File root = buildRoot(projectDir);
		synchronized (models) {
			GradleException failure = reloadFailures.get(root);
			if (failure != null) {
				throw failure;
			}
			GradleBuildModel model = models.get(root);
			if (model == null) {
				model = gradle.loadBuildModel(root);
				models.put(root, model);
			}
			return model;
		}
	}

	// ---- reloading a build

	private static File buildRoot(File projectDir) {
		return toProjectDir(GradleCore.findBuildRoot(projectDir));
	}

	/**
	 * Changes to the files that the models of the builds depend on are not handled per project: one subscription
	 * serves all builds, the builds that a changed file belongs to are reloaded, see {@link #reloadBuild(File)}.
	 * It is created with the first project, as the file observer is not available before. Nothing is left to watch
	 * per project: whether a project is still there after a file got deleted is up to the model of its build.
	 */
	@Override
	protected List<String> watchProject(File projectDir, GradleJavaProject project) {
		if (subscribedToBuildFiles.compareAndSet(false, true)) {
			getFileObserver().onAnyChange(MODEL_FILE_GLOBS, this::buildFilesChanged);
		}
		return List.of();
	}

	private void buildFilesChanged(String[] uris) {
		Set<File> roots = cache.asMap().keySet().stream().map(GradleProjectCache::buildRoot).collect(Collectors.toSet());
		synchronized (models) {
			roots.addAll(models.keySet()); // a root that lost its settings file is not found from its projects anymore
		}
		for (File root : roots) {
			// from the model loaded last, loading it for a change of its files would not tell more
			GradleBuildModel model;
			synchronized (models) {
				model = models.get(root);
			}
			Set<Path> directories = model == null ? Set.of() : directoriesWithoutBuildFiles(model.ideaProject());
			if (Arrays.stream(uris).anyMatch(uri -> isBuildFileOf(uri, root, directories))) {
				reloadBuild(root);
			}
		}
	}

	/**
	 * Whether the file is in the build, but not in a directory that holds generated files, e.g. the build directory,
	 * or sources
	 */
	private static boolean isBuildFileOf(String uri, File root, Set<Path> excludedDirectories) {
		try {
			Path file = GradleCore.realPath(Path.of(URI.create(uri)));
			if (excludedDirectories.stream().anyMatch(file::startsWith)) {
				return false;
			}
			Path relative = GradleCore.realPath(root.toPath()).relativize(file);
			if (relative.startsWith("..")) {
				return false;
			}
			for (int i = 0; i < relative.getNameCount() - 1; i++) {
				if (IGNORED_DIRECTORIES.contains(relative.getName(i).toString())) {
					return false;
				}
			}
			return true;
		} catch (RuntimeException e) {
			return false;
		}
	}

	@Override
	public void clear() {
		super.clear();
		synchronized (models) {
			models.clear();
		}
		discoveryDirectories.clear();
	}

	/**
	 * Loads the model of the build once and updates all of its projects from it: projects get registered for
	 * modules added to the build, removed for modules that are gone, the others updated.
	 */
	private synchronized void reloadBuild(File root) {
		if (!isBuild(root)) {
			removeBuild(root);
			return;
		}
		// all the projects of the build use this model, which is loaded once, or the reason why it cannot be loaded
		synchronized (models) {
			try {
				models.put(root, gradle.loadBuildModel(root));
			} catch (GradleException e) {
				reloadFailures.put(root, e); // the projects keep their previous classpath, and report it
			}
		}
		try {
			reloadProjects(root);
		} finally {
			synchronized (models) {
				reloadFailures.remove(root);
			}
		}
	}

	/**
	 * The build files of the root are gone, and with them the build and its projects. What used to be a project of
	 * the build and has a build file of its own is a build by itself now.
	 */
	private void removeBuild(File root) {
		List<File> projects = projectsOf(root);
		synchronized (models) {
			models.remove(root);
		}
		discoveryDirectories.remove(root);
		projects.forEach(d -> {
			GradleJavaProject project = cache.getIfPresent(d);
			if (project != null) {
				removeProject(d, project);
			}
		});
		projects.forEach(this::discoverProjects);
	}

	/**
	 * The directories of the projects that were registered for the build. Not looked up by the build root of each
	 * directory: that is another one once the settings file of the build is deleted.
	 */
	private List<File> projectsOf(File root) {
		List<File> nestedRoots;
		synchronized (models) {
			nestedRoots = models.keySet().stream().filter(r -> !r.equals(root) && r.toPath().startsWith(root.toPath())).toList();
		}
		return cache.asMap().keySet().stream()
				.filter(d -> d.toPath().startsWith(root.toPath()))
				.filter(d -> nestedRoots.stream().noneMatch(r -> d.toPath().startsWith(r.toPath())))
				.toList();
	}

	private void reloadProjects(File root) {
		List<File> existing = projectsOf(root);

		for (File dir : discoveryDirectories.getOrDefault(root, Set.of())) {
			Set<File> registered = registerProjects(dir, false);
			if (registered != null) {
				existing.stream().filter(d -> d.toPath().startsWith(dir.toPath()) && !registered.contains(d))
						.forEach(d -> removeProject(d, cache.getIfPresent(d)));
			}
		}

		existing.forEach(d -> {
			GradleJavaProject project = cache.getIfPresent(d);
			if (project != null) { // not removed above
				super.performUpdate(d, project);
			}
		});
	}

	/**
	 * The build directories and the source and resource directories of the modules. A Gradle file in one of them is
	 * no part of the build, e.g. the build file of a project that a test uses as a fixture.
	 */
	private static Set<Path> directoriesWithoutBuildFiles(IdeaProject model) {
		Set<Path> moduleDirectories = model.getModules().stream()
				.map(m -> m.getGradleProject().getProjectDirectory())
				.filter(d -> d != null)
				.map(d -> GradleCore.realPath(d.toPath()))
				.collect(Collectors.toSet());
		Set<Path> directories = new java.util.HashSet<>();
		for (IdeaModule module : model.getModules()) {
			File buildDir = module.getGradleProject().getBuildDirectory();
			if (buildDir != null) {
				directories.add(GradleCore.realPath(buildDir.toPath()));
			}
			module.getContentRoots().stream()
					.flatMap(root -> Stream.of(root.getSourceDirectories(), root.getTestDirectories(), root.getResourceDirectories(), root.getTestResourceDirectories()))
					.flatMap(dirs -> dirs.stream())
					.map(d -> d.getDirectory())
					.filter(d -> d != null)
					.forEach(d -> directories.add(GradleCore.realPath(d.toPath())));
		}
		// not a directory that holds a module, e.g. a source directory that is the project directory itself
		directories.removeIf(d -> moduleDirectories.stream().anyMatch(m -> m.startsWith(d)));
		return directories;
	}

	private static boolean hasSources(IdeaModule module) {
		return module.getContentRoots().stream()
				.flatMap(root -> Stream.of(root.getSourceDirectories(), root.getTestDirectories(), root.getResourceDirectories(), root.getTestResourceDirectories()))
				.flatMap(dirs -> dirs.stream())
				.anyMatch(d -> d.getDirectory() != null && d.getDirectory().isDirectory());
	}

}
