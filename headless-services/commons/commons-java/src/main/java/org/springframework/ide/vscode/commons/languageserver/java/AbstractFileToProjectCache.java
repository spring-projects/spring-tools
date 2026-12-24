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
package org.springframework.ide.vscode.commons.languageserver.java;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.MessageType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.IndefiniteProgressTask;
import org.springframework.ide.vscode.commons.languageserver.ProgressService;
import org.springframework.ide.vscode.commons.languageserver.Sts4LanguageServer;
import org.springframework.ide.vscode.commons.languageserver.util.ShowMessageException;
import org.springframework.ide.vscode.commons.util.ExceptionUtil;

import reactor.core.Disposable;

/**
 * Cache for java projects. The key for the cache is a "project" specific file
 * <p>
 * A build file whose project model cannot be loaded has no project. It is recorded as a load failure instead (see
 * {@link #loadFailures()}), and loading it is attempted again when build files change.
 * <p>
 * A project whose model cannot be loaded again after its build file changed keeps its previous model. The error is
 * recorded for the project (see {@link #loadError(IJavaProject)}) until the model can be loaded again.
 * 
 * @author Alex Boyko
 *
 * @param <P> java project sub-class
 */
public abstract class AbstractFileToProjectCache<P extends IJavaProject> extends AbstractJavaProjectCache<File, P> {
	
	private static final Logger log = LoggerFactory.getLogger(AbstractFileToProjectCache.class);

	private record LoadFailure(String reason, Disposable retrySubscription) {}

	private final Map<File, List<String>> subscriptions = new ConcurrentHashMap<>();
	private final Map<File, LoadFailure> loadFailures = new ConcurrentHashMap<>();
	private final Map<File, String> updateFailures = new ConcurrentHashMap<>();

	protected final Path projectCacheFolder;
	private boolean alwaysFireEventOnUpdate;

	private static AtomicInteger progressIdCt = new AtomicInteger(0);

	public AbstractFileToProjectCache(Sts4LanguageServer server, Path projectCacheFolder) {
		super(server);
		this.projectCacheFolder = projectCacheFolder;
	}
	
	public void setAlwaysFireEventOnFileChanged(boolean alwaysFireEventOnUpdate) {
		this.alwaysFireEventOnUpdate = alwaysFireEventOnUpdate;
	}

	/**
	 * Returns <code>null</code> for a build file whose project model cannot be loaded. Loading it is attempted again
	 * when build files change, not on lookups.
	 */
	@Override
	public P project(File file) {
		if (file == null || loadFailures.containsKey(file)) {
			return null;
		}
		return super.project(file);
	}

	/**
	 * Build files whose project model cannot be loaded, mapped to the reason
	 */
	public Map<File, String> loadFailures() {
		return loadFailures.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().reason()));
	}

	/**
	 * The reason why the model of the project cannot be loaded again after its build file changed, or
	 * <code>null</code> if the model of the project is up to date. The project keeps its previous model in that case.
	 */
	public String loadError(IJavaProject project) {
		return cache.asMap().entrySet().stream()
				.filter(entry -> entry.getValue() == project)
				.map(entry -> updateFailures.get(entry.getKey()))
				.filter(reason -> reason != null)
				.findFirst()
				.orElse(null);
	}

	@Override
	protected void projectCreationFailed(File file, Throwable error) {
		String reason = ExceptionUtil.getMessage(error);
		// a failed retry keeps the subscription for the next one
		loadFailures.compute(file, (f, previous) -> new LoadFailure(reason, previous != null
				? previous.retrySubscription()
				: getFileObserver().onAnyChange(modelFileGlobs(f), uris -> retry(f))));
		reportLoadError(file, error);
	}

	/**
	 * Glob patterns of the files the project model of the build file depends on. If the model cannot be loaded, a
	 * change to one of these files triggers another attempt.
	 */
	protected List<String> modelFileGlobs(File buildFile) {
		return List.of("**/" + buildFile.getName());
	}

	/**
	 * Registers the projects that the build of this cache's type defines in the directory: the project of the
	 * directory itself and its modules, or their projects, depending on the kind of build. Discovery of the project
	 * structure is specific to the kind of build, i.e. the cache.
	 *
	 * @return <code>true</code> if the directory holds a build of this type, i.e. projects were registered or
	 *         their registration failed. The directory subtree needs no further search then.
	 */
	public abstract boolean discoverProjects(File directory);

	/**
	 * Called when a file that the model of a build file that failed to load depends on changed
	 */
	protected void retry(File file) {
		if (file.isFile()) {
			super.project(file); // creates the project, or records the failure again
		} else {
			forgetLoadFailure(file);
		}
	}

	protected void forgetLoadFailure(File file) {
		LoadFailure failure = loadFailures.remove(file);
		if (failure != null) {
			failure.retrySubscription().dispose();
		}
	}

	@Override
	protected void attachListeners(File file, P project) {
		super.attachListeners(file, project);
		forgetLoadFailure(file); // before the project is announced
		updateFailures.remove(file);
		subscriptions.put(file, watchProject(file, project));
	}

	/**
	 * Subscribes to the changes that matter to the project: changes to its file update the project, deleting it
	 * removes the project.
	 *
	 * @return the subscriptions, which are cancelled when the project is removed
	 */
	protected List<String> watchProject(File file, P project) {
		List<String> globPattern = Arrays.asList(file.toString().replace(File.separator, "/"));
		List<String> projectSubscriptions = new ArrayList<>();
		projectSubscriptions.add(getFileObserver().onFilesChanged(globPattern, (uris) -> performUpdate(file, project)));
		projectSubscriptions.add(getFileObserver().onFilesDeleted(globPattern, (uris) -> removeProject(file, project)));
		return projectSubscriptions;
	}

	/**
	 * Removes cached projects and load failures whose build files are located under the deleted directory.
	 */
	public void removeProjectsUnder(Path directory) {
		Path normalizedDirectory = directory.toAbsolutePath().normalize();
		Predicate<File> isUnder = file -> file.toPath().toAbsolutePath().normalize().startsWith(normalizedDirectory);
		cache.asMap().forEach((file, project) -> {
			if (isUnder.test(file)) {
				removeProject(file, project);
			}
		});
		loadFailures.keySet().stream().filter(isUnder).forEach(this::forgetLoadFailure);
	}

	/**
	 * Removes all projects and load failures, as if nothing was discovered yet. The listeners are notified about the
	 * projects being deleted.
	 * <p>
	 * For when anything in the workspace may have changed without the cache having been told about it by file events:
	 * the MCP tool that refreshes the workspace (<code>refreshWorkspace</code>, e.g. after a git checkout or pull), and
	 * the file watcher of the standalone language server when it lost events. The projects are discovered again
	 * then, see {@link #discoverProjects(File)}, which is what a fresh start does.
	 */
	public void clear() {
		cache.asMap().forEach(this::removeProject);
		List.copyOf(loadFailures.keySet()).forEach(this::forgetLoadFailure);
	}

	protected void removeProject(File file, P project) {
		if (cache.asMap().remove(file, project)) {
			updateFailures.remove(file);
			notifyProjectDeleted(project);
			List<String> projectSubscriptions = subscriptions.remove(file);
			if (projectSubscriptions != null) {
				projectSubscriptions.forEach(getFileObserver()::unsubscribe);
			}
		}
	}
	
	/**
	 * Loads the model of a newly created project. If the model cannot be loaded, the exception fails the creation of
	 * the project
	 */
	protected void loadModel(P project) throws Exception {
		update(project);
	}

	protected void performUpdate(File file, P project) {
		ProgressService progressService = server.getProgressService();
		final IndefiniteProgressTask progress = progressService == null ? null
				: progressService.createIndefiniteProgressTask(getProgressId(),
						"Updating data for project '" + project.getElementName() + "'", null);

		boolean changed = updateOrReport(file, project);
		afterUpdate(project, changed, progress);
	}

	private boolean updateOrReport(File file, P project) {
		try {
			boolean changed = update(project);
			updateFailures.remove(file);
			return changed;
		} catch (Exception e) {
			updateFailures.put(file, ExceptionUtil.getMessage(e));
			// the server does not log the reported error, and drops it without a client, e.g. for agents
			log.warn("Cannot load project model from: {}", file, e);
			reportLoadError(project.getLocationUri(), e);
			return false; // the project keeps its previous model
		}
	}

	private void reportLoadError(Object location, Throwable error) {
		server.getDiagnosticService().diagnosticEvent(new ShowMessageException(
				new MessageParams(MessageType.Error, "Cannot load project model from: " + location), error));
	}
	
	private void afterUpdate(P project, boolean changed, IndefiniteProgressTask progress) {
		if (progress != null) {
			progress.done();
		}
		if (changed || alwaysFireEventOnUpdate) {
			notifyProjectChanged(project, false);
		}
	}
	
	private static String getProgressId() {
		return AbstractFileToProjectCache.class.getName()+ (progressIdCt.incrementAndGet());
	}

	
	/**
	 * Loads the project model, i.e. the classpath, of the project.
	 *
	 * @return whether the model changed
	 * @throws Exception if the model cannot be loaded, the project keeps its previous model then
	 */
	abstract protected boolean update(P project) throws Exception;
	
}
