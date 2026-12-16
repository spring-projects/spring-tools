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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.MessageType;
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
 * 
 * @author Alex Boyko
 *
 * @param <P> java project sub-class
 */
public abstract class AbstractFileToProjectCache<P extends IJavaProject> extends AbstractJavaProjectCache<File, P> {
	
	private record LoadFailure(String reason, Disposable retrySubscription) {}

	private final Map<File, List<String>> subscriptions = new ConcurrentHashMap<>();
	private final Map<File, LoadFailure> loadFailures = new ConcurrentHashMap<>();
	protected boolean asyncUpdate;
	protected final Path projectCacheFolder;
	private boolean alwaysFireEventOnUpdate;

	private static AtomicInteger progressIdCt = new AtomicInteger(0);

	public AbstractFileToProjectCache(Sts4LanguageServer server, boolean asyncUpdate, Path projectCacheFolder) {
		super(server);
		this.projectCacheFolder = projectCacheFolder;
		this.asyncUpdate = asyncUpdate;
	}
	
	
	final public void setAlwaysFireEventOnFileChanged(boolean alwaysFireEventOnUpdate) {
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

	private void retry(File file) {
		if (file.isFile()) {
			super.project(file); // creates the project, or records the failure again
		} else {
			forgetLoadFailure(file);
		}
	}

	private void forgetLoadFailure(File file) {
		LoadFailure failure = loadFailures.remove(file);
		if (failure != null) {
			failure.retrySubscription().dispose();
		}
	}

	@Override
	protected void attachListeners(File file, P project) {
		super.attachListeners(file, project);
		forgetLoadFailure(file); // before the project is announced
		List<String> globPattern = Arrays.asList(file.toString().replace(File.separator, "/"));
		List<String> projectSubscriptions = new ArrayList<>();
		projectSubscriptions.add(getFileObserver().onFilesChanged(globPattern, (uris) -> performUpdate(project, asyncUpdate, true)));
		projectSubscriptions.add(getFileObserver().onFilesDeleted(globPattern, (uris) -> removeProject(file, project)));
		subscriptions.put(file, projectSubscriptions);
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

	private void removeProject(File file, P project) {
		if (cache.asMap().remove(file, project)) {
			notifyProjectDeleted(project);
			List<String> projectSubscriptions = subscriptions.remove(file);
			if (projectSubscriptions != null) {
				projectSubscriptions.forEach(getFileObserver()::unsubscribe);
			}
		}
	}
	
	/**
	 * Loads the model of a newly created project. If the model cannot be loaded, the exception fails the creation of
	 * the project, unless the model is loaded asynchronously.
	 */
	final protected void loadModel(P project) throws Exception {
		if (asyncUpdate) {
			performUpdate(project, true, true);
		} else {
			update(project);
		}
	}

	final protected void performUpdate(P project, boolean async, boolean notify) {
		final ProgressService progressService = server.getProgressService();
		final IndefiniteProgressTask progress = progressService == null ? null
				: progressService.createIndefiniteProgressTask(getProgressId(),
						"Updating data for project '" + project.getElementName() + "'", null);
		if (async) {
			CompletableFuture.supplyAsync(() -> updateOrReport(project)).thenAccept((changed) -> afterUpdate(project, changed, notify, progress));
		} else {
			boolean changed = updateOrReport(project);
			afterUpdate(project, changed, notify, progress);
		}
	}

	private boolean updateOrReport(P project) {
		try {
			return update(project);
		} catch (Exception e) {
			reportLoadError(project.getLocationUri(), e);
			return false; // the project keeps its previous model
		}
	}

	private void reportLoadError(Object location, Throwable error) {
		server.getDiagnosticService().diagnosticEvent(new ShowMessageException(
				new MessageParams(MessageType.Error, "Cannot load project model from: " + location), error));
	}
	
	private void afterUpdate(P project, boolean changed, boolean notify, IndefiniteProgressTask progress) {
		if (progress != null) {
			progress.done();
		}
		if (changed || alwaysFireEventOnUpdate) {
			if (notify) {
				notifyProjectChanged(project, false);
			}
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
