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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.springframework.ide.vscode.commons.maven.MavenBuilder;
import org.springframework.ide.vscode.commons.util.ExternalCommand;
import org.springframework.ide.vscode.commons.util.ExternalProcess;

/**
 * Builds the test projects in parallel, before the tests run. The Maven build of this module calls
 * it when it is about to run all the tests, see the <code>prebuild-test-projects</code> execution
 * in the pom.
 *
 * <p>Everything still works without it: {@link ProjectsHarness} builds each test project that has not
 * been built up front when a test asks for it. That is what happens in the IDE, for single tests
 * (<code>-Dtest=...</code>), for projects missing in <code>prebuilt-test-projects.txt</code>, and for
 * projects whose build failed here.
 *
 * @author Martin Lippert
 */
public class TestProjectsPrebuild {

	/**
	 * System property of the test JVMs, identifies the Maven build they belong to.
	 */
	private static final String BUILD_ID_PROPERTY = "test-projects.build-id";

	private static final String MARKER_FILE = "target/.prebuilt";

	/**
	 * @param args folder of the test projects, file with the names of the projects to build, build id
	 */
	public static void main(String[] args) throws Exception {
		Path testProjects = Path.of(args[0]);
		String buildId = args[2];
		List<Path> projects = Files.readAllLines(Path.of(args[1])).stream()
				.map(String::strip)
				.filter(line -> !line.isEmpty() && !line.startsWith("#"))
				.map(testProjects::resolve)
				.toList();

		long start = System.currentTimeMillis();
		int threads = Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 2, 8);
		ExecutorService executor = Executors.newFixedThreadPool(threads);
		try {
			runAll(executor, installMavenDistributions(projects));
			long built = runAll(executor, projects.stream().<Callable<Void>>map(project -> () -> build(project, buildId)).toList());
			System.out.println("Built %d of %d test projects in %d s, %d at a time".formatted(
					built, projects.size(), (System.currentTimeMillis() - start) / 1000, threads));
		} finally {
			executor.shutdown();
		}
	}

	/**
	 * @return whether the project has been built up front by the Maven build that runs this JVM. Results
	 *         of previous builds don't count, tests may have changed them.
	 */
	static boolean isPrebuilt(Path project) {
		return isPrebuilt(project, System.getProperty(BUILD_ID_PROPERTY));
	}

	static boolean isPrebuilt(Path project, String buildId) {
		try {
			Path marker = project.resolve(MARKER_FILE);
			return buildId != null && Files.isRegularFile(marker) && buildId.equals(Files.readString(marker));
		} catch (IOException e) {
			return false;
		}
	}

	private static Void build(Path project, String buildId) throws Exception {
		try {
			// removes the marker of a previous build as well
			MavenBuilder.newBuilder(project).clean().pack().skipTests().execute();
		} catch (Exception e) {
			// the message contains the complete output of the failed build
			throw new IOException("build of " + project.getFileName() + " failed: " + e.toString().lines().filter(l -> l.startsWith("[ERROR]")).findFirst().orElse(e.getClass().getName()));
		}
		Path marker = project.resolve(MARKER_FILE);
		Files.createDirectories(marker.getParent()); // projects with packaging 'pom' don't have it
		Files.writeString(marker, buildId);
		return null;
	}

	/**
	 * Runs the wrapper once for each Maven version in use, so that the parallel builds don't all
	 * download and install the same missing distribution at the same time.
	 */
	private static List<Callable<Void>> installMavenDistributions(List<Path> projects) throws IOException {
		Map<String, Path> projectByWrapperConfig = new LinkedHashMap<>();
		for (Path project : projects) {
			Path config = project.resolve(".mvn/wrapper/maven-wrapper.properties");
			if (Files.isRegularFile(config)) {
				projectByWrapperConfig.putIfAbsent(Files.readString(config), project);
			}
		}
		List<Callable<Void>> tasks = new ArrayList<>();
		for (Path project : projectByWrapperConfig.values()) {
			tasks.add(() -> {
				boolean windows = System.getProperty("os.name").toLowerCase().startsWith("win");
				Path mvnw = project.resolve(windows ? "mvnw.cmd" : "mvnw").toAbsolutePath();
				mvnw.toFile().setExecutable(true);
				new ExternalProcess(project.toFile(), new ExternalCommand(mvnw.toString(), "--version"), true);
				return null;
			});
		}
		return tasks;
	}

	/**
	 * Failures are only reported, the harness builds the project again when a test needs it.
	 *
	 * @return number of tasks that succeeded
	 */
	private static long runAll(ExecutorService executor, List<Callable<Void>> tasks) throws InterruptedException {
		long succeeded = 0;
		for (Future<Void> result : executor.invokeAll(tasks)) {
			if (result.state() == Future.State.SUCCESS) {
				succeeded++;
			} else {
				System.err.println("Test project not built up front: " + result.exceptionNow().getMessage());
			}
		}
		return succeeded;
	}

}
