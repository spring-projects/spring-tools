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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.gradle.tooling.GradleConnectionException;
import org.gradle.tooling.GradleConnector;
import org.gradle.tooling.ProjectConnection;
import org.gradle.tooling.model.build.BuildEnvironment;
import org.gradle.tooling.model.idea.IdeaProject;
import org.gradle.tooling.internal.consumer.DefaultGradleConnector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ide.vscode.commons.util.Assert;

/**
 * Gradle API tooling utility
 * 
 * @author Alex Boyko
 *
 */
public class GradleCore {
	
	private static final Logger log = LoggerFactory.getLogger(GradleCore.class);
	
	@FunctionalInterface
	public interface GradleConfiguration {
		void configure(GradleConnector connector);
	}
	
	public static final String GRADLE_BUILD_FILE = "build.gradle";
	public static final String GRADLE_KTS_BUILD_FILE = "build.gradle.kts";

	static final String GLOB_GRADLE_FILE = "**/*.gradle";
	
	private static GradleCore defaultInstance = null;
	
	public static GradleCore getDefault() {
		if (defaultInstance == null) {
			defaultInstance = new GradleCore();
		}
		return defaultInstance;
	}
	
	private GradleConfiguration configuration;
	
	public GradleCore() {
		this.configuration = (connector) -> {};
	}
	
	public GradleCore(GradleConfiguration configuration) {
		Assert.isNotNull(configuration);
		this.configuration = configuration;
	}
	
	static final String GRADLE_SETTINGS_FILE = "settings.gradle";
	static final String GRADLE_KTS_SETTINGS_FILE = "settings.gradle.kts";

	private static final String WRAPPER_PROPERTIES = "gradle/wrapper/gradle-wrapper.properties";

	/**
	 * @return the build file of the project in the directory, if there is one
	 */
	public static Optional<File> findBuildFile(File dir) {
		for (String name : new String[] { GRADLE_BUILD_FILE, GRADLE_KTS_BUILD_FILE }) {
			File file = new File(dir, name);
			if (file.isFile()) {
				return Optional.of(file);
			}
		}
		// non standard name of the build file
		File[] others = dir.listFiles((d, name) -> name.endsWith(".gradle") && !name.equals(GRADLE_SETTINGS_FILE));
		return others == null ? Optional.empty()
				: Arrays.stream(others).filter(File::isFile).min(Comparator.comparing(File::getName));
	}

	/**
	 * Finds the settings file of the Gradle build that the directory belongs to: the one in the directory itself or
	 * in the nearest parent directory that has one.
	 *
	 * @return the settings file, empty if the directory does not belong to a multi-project build
	 */
	public static Optional<File> findSettingsFile(File dir) {
		for (File d = dir == null ? null : dir.getAbsoluteFile(); d != null; d = d.getParentFile()) {
			Optional<File> settings = findSettingsFileIn(d);
			if (settings.isPresent()) {
				return settings;
			}
		}
		return Optional.empty();
	}

	/**
	 * @return the settings file in the directory itself, if there is one
	 */
	public static Optional<File> findSettingsFileIn(File dir) {
		for (String name : new String[] { GRADLE_SETTINGS_FILE, GRADLE_KTS_SETTINGS_FILE }) {
			File settings = new File(dir, name);
			if (settings.isFile()) {
				return Optional.of(settings);
			}
		}
		return Optional.empty();
	}

	/**
	 * The root directory of the Gradle build that the directory belongs to. The Gradle wrapper and the project model
	 * come from the root of the build, not from a subproject directory.
	 */
	public static File findBuildRoot(File dir) {
		return findSettingsFile(dir).map(File::getParentFile).orElse(dir.getAbsoluteFile());
	}

	/**
	 * The canonical path, i.e. without symbolic links. The files and directories of the Gradle model (the project
	 * and build directories of the modules, their source directories, build scripts...) are canonical paths, while
	 * the ones of the workspace, e.g. the directory of a project or a file that changed, may have symbolic links.
	 * To compare them both sides are made canonical.
	 * <p>
	 * Works for a file that does not exist (anymore) too, as far as its directories exist.
	 */
	static Path realPath(Path path) {
		try {
			return path.toFile().getCanonicalFile().toPath();
		} catch (IOException | RuntimeException e) {
			return path.toAbsolutePath().normalize();
		}
	}

	/**
	 * Whether the files are the same, e.g. one from the Gradle model and one from the workspace, see {@link #realPath(Path)}
	 */
	static boolean sameFile(File a, File b) {
		return realPath(a.toPath()).equals(realPath(b.toPath()));
	}

	/**
	 * Loads the model of the build that the directory belongs to. It is loaded from the root of the build, with the
	 * wrapper of the build, also for a subproject. It holds all projects of the build.
	 */
	public GradleBuildModel loadBuildModel(File projectDir) throws GradleException {
		File root = findBuildRoot(projectDir);
		ProjectConnection connection = null;
		try {
			GradleConnector gradleConnector = GradleConnector.newConnector().forProjectDirectory(root);
			/*
			 * Shut down Gradle daemons right away. Necessary project data is
			 * queried once and then cached, hence no need need to have the
			 * daemon running
			 */
			((DefaultGradleConnector) gradleConnector).daemonMaxIdleTime(1, TimeUnit.SECONDS);
			configuration.configure(gradleConnector);
			if (Files.exists(root.toPath().resolve(WRAPPER_PROPERTIES))) {
				gradleConnector.useBuildDistribution();
			} else {
				gradleConnector.useGradleVersion("8.5");
			}
			connection = gradleConnector.connect();
			return new GradleBuildModel(connection.getModel(IdeaProject.class), connection.getModel(BuildEnvironment.class));
		} catch (GradleConnectionException e) {
			log.error("", e);
			throw new GradleException(e);
		} finally {
			if (connection != null) {
				connection.close();
			}
		}
	}

}
