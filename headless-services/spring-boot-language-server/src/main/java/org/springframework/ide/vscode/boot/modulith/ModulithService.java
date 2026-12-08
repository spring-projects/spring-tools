/*******************************************************************************
 * Copyright (c) 2023, 2026 VMware, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     VMware, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.modulith;

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.MessageType;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ide.vscode.boot.app.BootJavaConfig;
import org.springframework.ide.vscode.boot.app.SpringSymbolIndex;
import org.springframework.ide.vscode.boot.index.SpringMetamodelIndex;
import org.springframework.ide.vscode.boot.java.Boot3JavaProblemType;
import org.springframework.ide.vscode.boot.java.beans.SpringBootApplicationIndexElement;
import org.springframework.ide.vscode.boot.java.handlers.BootJavaReconcileEngine;
import org.springframework.ide.vscode.commons.java.IClasspathUtil;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.java.JavaUtils;
import org.springframework.ide.vscode.commons.java.SpringProjectUtil;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.languageserver.java.ProjectObserver;
import org.springframework.ide.vscode.commons.languageserver.reconcile.ProblemCategory.Toggle.Option;
import org.springframework.ide.vscode.commons.languageserver.util.SimpleLanguageServer;
import org.springframework.ide.vscode.commons.protocol.java.Classpath;
import org.springframework.ide.vscode.commons.protocol.java.Jre;
import org.springframework.ide.vscode.commons.protocol.spring.BeansParams;
import org.springframework.ide.vscode.commons.protocol.spring.IndexUpdatedParams;
import org.springframework.ide.vscode.commons.util.ExternalProcess;
import org.springframework.ide.vscode.commons.util.text.TextDocument;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import reactor.core.Disposable;

public class ModulithService {
	
	private static long regenCount = 0;
		
	private static final Duration DEBOUNCE_TIME = Duration.ofMillis(500L);

	private static final Logger log = LoggerFactory.getLogger(ModulithService.class);
	
	private static final String CMD_MODULITH_REFRESH = "sts/modulith/metadata/refresh";
	private static final String CMD_LIST_MODULITH_PROJECTS = "sts/modulith/projects";
	
	private final ExecutorService executor;
	private final ProjectObserver.Listener projectListener;
	private final ProjectObserver projectObserver;
	private final JavaProjectFinder projectFinder;
	
	private final SimpleLanguageServer server;
	private final SpringSymbolIndex springIndexer;
	private final SpringMetamodelIndex springIndex;
	private final BootJavaReconcileEngine reconciler;
	private final BootJavaConfig config;
	private boolean autoTrackingProjects;
	
	private Map<URI, AppModules> cache;
	// why the metadata of a project is missing or outdated - outdated metadata in the cache is marked
	// with the same problem, see AppModules#getProblem()
	private Map<URI, ModulithMetadataProblem> problems;
	private Map<URI, CompletableFuture<Boolean>> metadataRequested;
	private Map<URI, Disposable> classFilesListeners;

	public ModulithService(
			SimpleLanguageServer server,
			JavaProjectFinder projectFinder,
			ProjectObserver projectObserver,
			SpringSymbolIndex springIndexer,
			SpringMetamodelIndex springIndex,
			BootJavaReconcileEngine reconciler,
			BootJavaConfig config
	) {
		this.projectFinder = projectFinder;
		this.projectObserver = projectObserver;
		this.config = config;
		this.cache = new ConcurrentHashMap<>();
		this.problems = new ConcurrentHashMap<>();
		this.metadataRequested = new ConcurrentHashMap<>();
		this.classFilesListeners = new ConcurrentHashMap<>();
		this.server = server;
		this.springIndexer = springIndexer;
		this.springIndex = springIndex;
		this.reconciler = reconciler;
		this.executor = Executors.newCachedThreadPool();
		this.autoTrackingProjects = false;
		
		this.projectListener = new ProjectObserver.Listener() {
			
			@Override
			public void deleted(IJavaProject project) {
				stopListening(project);
				removeFromCache(project);
			}
			
			@Override
			public void created(IJavaProject project) {
				projectAdded(project);
			}
			
			@Override
			public void changed(IJavaProject project, boolean clean) {
				if (!isModulithDependentProject(project)) {
					removeFromCache(project);
					stopListening(project);
				} else {
					// Keep in sync with projectAdded: when there is nothing to read yet, still
					// attach listeners; when output exists, refresh metadata first.
					if (anyClassFilesPresent(project)) {
						requestMetadata(project, DEBOUNCE_TIME).thenAccept(res -> startListening(project));
					} else {
						startListening(project);
					}
				}
			}
		};
		
		server.onCommand(CMD_MODULITH_REFRESH, params -> {
			if (params.getArguments() == null || params.getArguments().isEmpty()) {
				return CompletableFuture.completedFuture("false");
			}
			String uri = ((JsonElement) params.getArguments().get(0)).getAsString();
			return projectFinder.find(new TextDocumentIdentifier(uri)).map(this::refreshMetadata).orElse(CompletableFuture.completedFuture(false)).thenApply(String::valueOf);
		});
		
		server.onCommand(CMD_LIST_MODULITH_PROJECTS, params -> {
			return CompletableFuture.completedFuture(projectFinder.all()
					.stream()
					.filter(ModulithService::isModulithDependentProject)
					.collect(Collectors.toMap(p -> p.getElementName(), p -> p.getLocationUri().toASCIIString()))
			);
		});
		
		config.addListener(v -> setAutoTrackingProjects(config.isModulithAutoProjectTrackingEnabled()));
		
	}
	
	private void projectAdded(IJavaProject project) {
		if (isModulithDependentProject(project)) {
			if (anyClassFilesPresent(project)) {
				requestMetadata(project, DEBOUNCE_TIME).thenAccept(res -> startListening(project));
			} else {
				startListening(project);
			}
		}
	}
	
	private void setAutoTrackingProjects(boolean autoTrackingProjects) {
		if (this.autoTrackingProjects != autoTrackingProjects) {
			this.autoTrackingProjects = autoTrackingProjects;
			if (autoTrackingProjects) {
				projectObserver.addListener(projectListener);
				projectFinder.all().forEach(this::projectAdded);
			} else {
				projectObserver.removeListener(projectListener);
				projectFinder.all().forEach(this::stopListening);
			}
		}
	}
	
	private boolean startListening(IJavaProject project) {
		URI uri = project.getLocationUri();
		if (classFilesListeners.containsKey(uri)) {
			return false;
		} else {
			final List<Path> outputFolders = getNonTestClassOutputFolders(project).collect(Collectors.toList());
			Disposable packagInfoDisposable = server.getWorkspaceService().getFileObserver().onCreatedOrChanged(outputFolders.stream().map(p -> p.toString() + "/**/package-info.class").collect(Collectors.toList()), files -> {
				log.info("%d MODULITH METADATA REFRESH SCHEDULED due to change/create in: file %s".formatted(++regenCount, files[0]));
				requestMetadata(project, DEBOUNCE_TIME);
			});
			String classFilesSubscription = server.getWorkspaceService().getFileObserver().onFilesCreated(
				outputFolders.stream().map(p -> p.toString() + "/**/*.class").collect(Collectors.toList()),
				files -> {
					AppModules modules = getModulesData(project);
					if (modules == null) {
						log.info("%d MODULITH METADATA REFRESH SCHEDULED due to no metadata present".formatted(++regenCount));
						requestMetadata(project, DEBOUNCE_TIME);
					} else {
						for (String f : files) {
							Path p = Path.of(URI.create(f));
							// Exclude 'package-info.class' files as they are handled separately
							if (!"package-info.class".equals(p.getFileName().toString())) {
								for (Path of : outputFolders) {
									if (p.startsWith(of) ) {
										Path parentFolder = of.relativize(p).getParent();
										String packageName = parentFolder == null ? "" : parentFolder.toString().replace(of.getFileSystem().getSeparator(), ".");
										Optional<AppModule> moduleOpt = modules.getModuleForPackage(packageName);
										if (moduleOpt.isPresent()) {
											log.info("%d MODULITH METADATA REFRESH SCHEDULED due to change/create in: %s for file %s".formatted(++regenCount, packageName, f));
											requestMetadata(project, DEBOUNCE_TIME);
											return;
										}
										break;
									}
								}
							}
						}
					}
			});
			classFilesListeners.put(uri, () -> {
				packagInfoDisposable.dispose();
				server.getWorkspaceService().getFileObserver().unsubscribe(classFilesSubscription);
			});
			return true;
		}
	}
	
	private boolean stopListening(IJavaProject project) {
		Disposable subscription = classFilesListeners.remove(project.getLocationUri());
		if (subscription != null) {
			subscription.dispose();
		}
		return subscription != null;
	}
	
	public AppModules getModulesData(IJavaProject project) {
		return cache.get(project.getLocationUri());
	}
	
	/**
	 * @return why the metadata of the project is missing or outdated, {@code null} if it is
	 *         neither (or has not been requested yet)
	 */
	public ModulithMetadataProblem getProblem(IJavaProject project) {
		return problems.get(project.getLocationUri());
	}
	
	private CompletableFuture<Boolean> refreshMetadata(IJavaProject project) {
		if (!isModulithDependentProject(project)) {
			server.getClient().showMessage(new MessageParams(MessageType.Error, "Project '" + project.getElementName() + "' does not depend on spring-modulith."));
			return CompletableFuture.completedFuture(false);
		}
		if (!anyClassFilesPresent(project)) {
			server.getClient().showMessage(new MessageParams(MessageType.Error, "Project '" + project.getElementName() + "' output folder does not contain any '.class' files. Consider re-building."));
			return CompletableFuture.completedFuture(false);
		}
		
		return requestMetadata(project, Duration.ZERO).whenComplete((refreshed, throwable) -> {
			ModulithMetadataProblem problem = getProblem(project);
			if (throwable != null) {
				server.getClient().showMessage(new MessageParams(MessageType.Error, "Project '" + project.getElementName() + "' Modulith metadata refresh has failed. " + throwable.getMessage()));
			} else if (problem != null) {
				server.getClient().showMessage(new MessageParams(MessageType.Warning, "Project '" + project.getElementName() + "': " + problem.message()));
			} else {
				if (refreshed) {
					server.getClient().showMessage(new MessageParams(MessageType.Info, "Project '" + project.getElementName() + "' Modulith metadata has been changed."));
				} else {
					server.getClient().showMessage(new MessageParams(MessageType.Info, "Project '" + project.getElementName() + "' Modulith metadata has been refreshed but it has not changed."));
				}
			}
		});
	}
	
	/**
	 * Loads the Modulith metadata of the project. The returned future completes with whether the
	 * metadata changed, and - if it did - only after the Java sources of the project have been
	 * re-indexed with it, so that callers waiting for it see a consistent index afterwards.
	 */
	public CompletableFuture<Boolean> requestMetadata(IJavaProject p, Duration delay) {
		clearMetadataRequest(p);
		CompletableFuture<Boolean> f = loadModulesMetadata(p, delay).thenCompose(result -> updateAppModulesCache(p, result));
		metadataRequested.put(p.getLocationUri(), f);
		return f;
	}
	
	private CompletableFuture<Boolean> updateAppModulesCache(IJavaProject project, LoadResult result) {
		URI uri = project.getLocationUri();
		if (result.problem() == null) {
			boolean hadProblem = problems.remove(uri) != null;
			if (!Objects.equals(result.modules(), cache.put(uri, result.modules()))) {
				return validate(project).thenApply(v -> true);
			}
			if (hadProblem) {
				notifyProblemChanged(project);
			}
			return CompletableFuture.completedFuture(hadProblem);
		}
		log.warn("Modulith metadata of project '{}' is missing or outdated: {}", project.getElementName(), result.problem().message());
		// keep the metadata known so far, marked as outdated
		boolean changed = !result.problem().equals(problems.put(uri, result.problem()));
		cache.computeIfPresent(uri, (u, modules) -> modules.withProblem(result.problem()));
		if (changed) {
			notifyProblemChanged(project);
		}
		return CompletableFuture.completedFuture(changed);
	}
	
	/**
	 * A problem coming or going changes what the structure view shows without any source being
	 * re-indexed, which is what clients reload on.
	 */
	private void notifyProblemChanged(IJavaProject project) {
		var client = server.getClient();
		if (client != null) {
			client.indexUpdated(IndexUpdatedParams.of(project.getElementName()));
		}
	}
	
	private AppModules removeFromCache(IJavaProject project) {
		clearMetadataRequest(project);
		problems.remove(project.getLocationUri());
		return cache.remove(project.getLocationUri());
	}
	
	private void clearMetadataRequest(IJavaProject project) {
		CompletableFuture<Boolean> f = metadataRequested.remove(project.getLocationUri());
		if (f != null && !f.isDone()) {
			f.cancel(true);
		}
	}
	
	/**
	 * @return completes once the project's Java sources are re-indexed (and the open ones
	 *         re-validated) - a failure of that does not fail the future, the metadata did change
	 */
	private CompletableFuture<Void> validate(IJavaProject project) {
		if (server.getDiagnosticSeverityProvider().getDiagnosticSeverity(Boot3JavaProblemType.MODULITH_TYPE_REF_VIOLATION) != null
				&& config.getProblemApplicability(Boot3JavaProblemType.MODULITH_TYPE_REF_VIOLATION) != Option.OFF) {
			
			List<Path> javaSources = IClasspathUtil.getProjectJavaSourceFoldersWithoutTests(project.getClasspath())
				.flatMap(sourceFolder -> {
					try {
						return Files.walk(sourceFolder.toPath()).filter(p -> p.toString().endsWith(".java") && Files.isRegularFile(p));
					} catch (IOException e) {
						log.error("", e);
						return Stream.empty();
					}
				}).collect(Collectors.toList());
			List<String> fileUriToUpdate = new ArrayList<>(javaSources.size());
			for (Path javaSource : javaSources) {
				String docUri = javaSource.toUri().toASCIIString();
				TextDocument doc = server.getTextDocumentService().getLatestSnapshot(docUri);
				if (doc == null) {
					fileUriToUpdate.add(docUri);
				} else {
					server.validateWith(doc.getId(), reconciler);
				}
			}
			String[] uris = fileUriToUpdate.toArray(new String[fileUriToUpdate.size()]);
			return springIndexer.deleteDocuments(uris)
					.thenCompose(v -> springIndexer.updateDocuments(uris, "Modulith Metadata Changed"))
					.exceptionally(e -> {
						log.error("re-indexing after Modulith metadata change failed for project: " + project.getElementName(), e);
						return null;
					});
		}
		return CompletableFuture.completedFuture(null);
	}

	/**
	 * Either the up-to-date modules or the reason why there are none.
	 */
	private record LoadResult(AppModules modules, ModulithMetadataProblem problem) {
		static LoadResult failed(ModulithMetadataProblem problem) {
			return new LoadResult(null, problem);
		}
	}

	private CompletableFuture<LoadResult> loadModulesMetadata(IJavaProject project, Duration delay) {
		log.info("Loading Modulith metadata for project '" + project.getElementName() + "'...");
		return findRootPackages(project, delay).thenComposeAsync(packages -> {
			if (!anyClassFilesPresent(project)) {
				return CompletableFuture.completedFuture(LoadResult.failed(ModulithMetadataProblem.noClassFiles()));
			}
			if (packages.isEmpty()) {
				return CompletableFuture.completedFuture(LoadResult.failed(ModulithMetadataProblem.noApplicationClass()));
			}
			try {
				Jre jre = project.getClasspath().getJre();
				String exec = jre == null ? ProcessHandle.current().info().command().orElseThrow()
						: JavaUtils.findJavaExecutable(Paths.get(jre.installationPath()).toFile()).toString();
				String classpathStr = project.getClasspath().getClasspathEntries().stream().map(cpe -> {
					if (Classpath.ENTRY_KIND_SOURCE.equals(cpe.getKind())) {
						return cpe.getOutputFolder();
					} else {
						return cpe.getPath();
					}
				}).collect(Collectors.joining(System.getProperty("path.separator")));
				List<CompletableFuture<LoadResult>> exports = packages.stream()
						.map(pkg -> CompletableFuture.supplyAsync(() -> computeAppModules(project.getElementName(), exec, classpathStr, pkg), executor))
						.toList();
				return CompletableFuture.allOf(exports.toArray(CompletableFuture[]::new)).thenApply(r -> {
					List<AppModule> allAppModules = new ArrayList<>();
					for (CompletableFuture<LoadResult> export : exports) {
						LoadResult exportResult = export.join();
						if (exportResult.problem() != null) {
							return exportResult;
						}
						exportResult.modules().stream().forEach(allAppModules::add);
					}
					return new LoadResult(new AppModules(allAppModules), null);
				});
			} catch (Exception e) {
				log.error("", e);
				return CompletableFuture.completedFuture(LoadResult.failed(ModulithMetadataProblem.exportFailed(e)));
			}
		}, executor);
	}
	
	private LoadResult computeAppModules(String projectName, String javaCmd,
			String cp, String pkg) {
		try {
			File outputFile = File.createTempFile(projectName + "-" + pkg, "json");
			ProcessBuilder pb = new ProcessBuilder(
					javaCmd, "-cp", cp,
					"org.springframework.modulith.core.util.ApplicationModulesExporter",
					pkg, outputFile.toString());
			Process process = pb.start();
			// Both streams must be drained concurrently to prevent the OS pipe buffer
			// (~64KB) from filling up and deadlocking the subprocess. StreamGobler
			// starts a background reader thread immediately in its constructor.
			ExternalProcess.StreamGobler stdoutGobler = new ExternalProcess.StreamGobler(process.getInputStream());
			ExternalProcess.StreamGobler stderrGobler = new ExternalProcess.StreamGobler(process.getErrorStream());
			int exitValue = process.waitFor();
			String stdout = stdoutGobler.getContents();
			String stderr = stderrGobler.getContents();
			if (exitValue == 0) {
				if (stdout != null && !stdout.isBlank()) {
					log.debug("[ApplicationModulesExporter stdout]\n{}", stdout);
				}
				log.info("Updating Modulith metadata for project '" + projectName + "'");
				JsonObject json;
				try (FileReader reader = new FileReader(outputFile)) {
					json = JsonParser.parseReader(reader).getAsJsonObject();
				}
				log.info("Modulith metadata: " + new GsonBuilder().setPrettyPrinting().create().toJson(json));
				return new LoadResult(new AppModules(loadAppModules(json)), null);
			} else {
				log.error("Failed to generate modulith metadata for project '{}'. Modulith Exporter process exited with code {}\n--- stdout ---\n{}\n--- stderr ---\n{}", projectName, exitValue, stdout, stderr);
				return LoadResult.failed(ModulithMetadataProblem.exportFailed(exitValue, stderr));
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return LoadResult.failed(ModulithMetadataProblem.exportFailed(e));
		} catch (Exception e) {
			log.error("", e);
			return LoadResult.failed(ModulithMetadataProblem.exportFailed(e));
		}
	}
	
//	private CompletableFuture<Set<String>> findRootPackages(IJavaProject project, Duration delay) {
//		return CompletableFuture.supplyAsync(() -> {
//			Set<String> rootPackages = springIndex.getNodesOfType(project.getElementName(), SpringBootApplicationIndexElement.class)
//					.stream()
//					.map(element -> element.getPackageName())
//					.collect(Collectors.toSet());
//
//			return rootPackages;
//		}, CompletableFuture.delayedExecutor(delay.toSeconds(), TimeUnit.SECONDS, executor));
//	}
	
	
	private CompletableFuture<Set<String>> findRootPackages(IJavaProject project, Duration delay) {
		return CompletableFuture.supplyAsync(() -> {
			BeansParams params = new BeansParams();
			params.setProjectName(project.getElementName());
			return params;
		}, CompletableFuture.delayedExecutor(delay.toSeconds(), TimeUnit.SECONDS, executor))
		.thenComposeAsync(params -> springIndexer.beans(params), executor)
		.thenApply(beansOfProject -> {
//			HashSet<String> packages = new HashSet<>();
//			if (beansOfProject != null) {
//				for (Bean bean : beansOfProject) {
//					String beanType = bean.getType();
//					if (beanType != null) {
//						if (Arrays.stream(bean.getAnnotations())
//								.map(annotation -> annotation.getAnnotationType())
//								.anyMatch(Annotations.BOOT_APP::equals)) {
//							packages.add(getPackageNameFromTypeFQName(beanType));
//						}
//					}
//				}
//			}
//			return packages;
			
			Set<String> rootPackages = springIndex.getNodesOfType(project.getElementName(), SpringBootApplicationIndexElement.class)
					.stream()
					.map(element -> element.getPackageName())
					.collect(Collectors.toSet());

			return rootPackages;

		});
	}
	
	
	
	
	
	
	
	public static String getPackageNameFromTypeFQName(String fqn) {
		int idx = 0;
		for (; idx < fqn.length() - 1; idx++) {
			char c = fqn.charAt(idx);
			if (c == '.' && Character.isUpperCase(fqn.charAt(idx + 1))) {
				return fqn.substring(0, idx);
			}
		}
		return fqn;
	}
	
	private static List<AppModule> loadAppModules(JsonObject json) {
		return json.keySet()
				.stream()
				.map(name -> loadAppModule(name, json.get(name).getAsJsonObject()))
				.collect(Collectors.toList());
	}
	
	private static AppModule loadAppModule(String name, JsonObject json) {
		String basePackage = json.get("basePackage").getAsString();
		String displayName = json.get("displayName").getAsString();
		JsonObject nameInterfacesJson = json.get("namedInterfaces").getAsJsonObject();

		List<NamedInterface> namedInterfaces = nameInterfacesJson.keySet().stream()
				.map(interfaceName -> new NamedInterface(interfaceName, nameInterfacesJson.get(interfaceName).getAsJsonArray().asList().stream().map(jsonElement -> jsonElement.getAsString()).toList()))
				.toList();
//		nameInterfacesJson.keySet()
//				.stream()
//				,map(k -> new NamedInterface())
//				.flatMap(k -> nameInterfacesJson.get(k).getAsJsonArray().asList().stream().map(js -> js.getAsString()))
//				.collect(Collectors.toList());
		return new AppModule(name, displayName, basePackage, namedInterfaces);
	}
	
	private static boolean anyClassFilesPresent(IJavaProject p) {
		return getNonTestClassOutputFolders(p).anyMatch(path -> {
			if (!Files.exists(path)) {
				return false;
			}
			try (Stream<Path> walk = Files.walk(path)) {
				return walk.anyMatch(f -> f.getFileName().toString().endsWith(".class") && Files.isRegularFile(f));
			} catch (IOException e) {
				log.error("", e);
				return false;
			}
		});
	}
	
	private static Stream<Path> getNonTestClassOutputFolders(IJavaProject p) {
		try {
			return p.getClasspath().getClasspathEntries()
				.stream()
				.filter(cpe -> Classpath.ENTRY_KIND_SOURCE.equals(cpe.getKind()) && cpe.isJavaContent() && cpe.isOwn() && !cpe.isTest())
				.map(cpe -> Paths.get(cpe.getOutputFolder()));
		} catch (Exception e) {
			log.error("", e);
			return Stream.empty();
		}
	}
	
	public static boolean isModulithDependentProject(IJavaProject project) {
		return SpringProjectUtil.hasDependencyStartingWith(project, "spring-modulith-core", cpe -> !cpe.isSystem() && !cpe.isTest() && !cpe.isOwn());
	}
}
