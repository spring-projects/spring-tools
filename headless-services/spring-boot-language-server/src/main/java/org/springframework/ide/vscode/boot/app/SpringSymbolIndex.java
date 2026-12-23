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
package org.springframework.ide.vscode.boot.app;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.WorkspaceSymbol;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.ide.vscode.boot.index.SpringIndexToSymbolsConverter;
import org.springframework.ide.vscode.boot.index.SpringMetamodelIndex;
import org.springframework.ide.vscode.boot.index.cache.IndexCache;
import org.springframework.ide.vscode.boot.java.BootJavaLanguageServerComponents;
import org.springframework.ide.vscode.boot.java.handlers.SpringComponentIndexer;
import org.springframework.ide.vscode.boot.java.reconcilers.JdtReconciler;
import org.springframework.ide.vscode.boot.java.utils.CompilationUnitCache;
import org.springframework.ide.vscode.boot.java.utils.DocumentDescriptor;
import org.springframework.ide.vscode.boot.java.utils.SpringFactoriesIndexer;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexer;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerConfigFiles;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerJava;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerProvider;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerXML;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerXMLNamespaceHandler;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerXMLNamespaceHandlerBeans;
import org.springframework.ide.vscode.boot.properties.BootPropertiesReconcileEngine;
import org.springframework.ide.vscode.boot.factories.SpringFactoriesReconcileEngine;
import org.springframework.ide.vscode.boot.java.utils.SymbolHandler;
import org.springframework.ide.vscode.boot.java.utils.SymbolIndexConfig;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.java.SpringProjectUtil;
import org.springframework.ide.vscode.commons.languageserver.java.FutureProjectFinder;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.languageserver.java.ProjectObserver;
import org.springframework.ide.vscode.commons.languageserver.java.ProjectObserver.Listener;
import org.springframework.ide.vscode.commons.languageserver.reconcile.IProblemCollector;
import org.springframework.ide.vscode.commons.languageserver.util.ListenerList;
import org.springframework.ide.vscode.commons.languageserver.util.SimpleLanguageServer;
import org.springframework.ide.vscode.commons.languageserver.util.SimpleTextDocumentService;
import org.springframework.ide.vscode.commons.languageserver.util.SimpleWorkspaceService;
import org.springframework.ide.vscode.commons.protocol.spring.Bean;
import org.springframework.ide.vscode.commons.protocol.spring.BeansParams;
import org.springframework.ide.vscode.commons.protocol.spring.DocumentElement;
import org.springframework.ide.vscode.commons.protocol.spring.IndexUpdatedParams;
import org.springframework.ide.vscode.commons.protocol.spring.MatchingBeansParams;
import org.springframework.ide.vscode.commons.protocol.spring.ProjectElement;
import org.springframework.ide.vscode.commons.protocol.spring.SpringIndex;
import org.springframework.ide.vscode.commons.protocol.spring.SpringIndexElement;
import org.springframework.ide.vscode.commons.util.Futures;
import org.springframework.ide.vscode.commons.util.StringUtil;
import org.springframework.ide.vscode.commons.util.UriUtil;
import org.springframework.ide.vscode.commons.util.text.TextDocument;
import org.springframework.stereotype.Component;

import com.google.common.collect.ImmutableList;

/**
 * @author Martin Lippert
 */
@Component
public class SpringSymbolIndex implements InitializingBean, SpringIndex {

	private static final String QUERY_PARAM_LOCATION_PREFIX = "locationPrefix:";
	private static final String QUERY_PARAM_PROJECT_NAME = "projectName:";
	
	@Autowired SimpleLanguageServer server;
	@Autowired BootJavaConfig config;
	@Autowired BootLanguageServerParams params;
	@Autowired SpringComponentIndexer[] componentIndexers;
	@Autowired IndexCache cache;
	@Autowired FutureProjectFinder futureProjectFinder;
	@Autowired SpringMetamodelIndex springIndex;
	@Autowired JdtReconciler jdtReconciler;
	@Autowired CompilationUnitCache cuCache;
	@Autowired BootPropertiesReconcileEngine bootPropertiesReconcileEngine;
	@Autowired SpringFactoriesReconcileEngine springFactoriesReconcileEngine;
	@Autowired(required = false) List<SpringIndexerProvider> additionalIndexerProviders;

	private final ExecutorService updateQueue = Executors.newSingleThreadExecutor();
	private final Map<String, CompletableFuture<Void>> latestScheduledTaskByProject = new ConcurrentHashMap<String, CompletableFuture<Void>>();
	
	private SpringIndexer[] indexers;
	private SpringIndexer[] additionalIndexers = new SpringIndexer[0];

	/**
	 * Notified whenever the index changes, with the names of the projects affected by that
	 * particular change - so listeners can react only to the projects they care about, instead of
	 * blindly re-computing state for every project on every update.
	 */
	private ListenerList<Set<String>> listeners = new ListenerList<Set<String>>();
	
	private static final Logger log = LoggerFactory.getLogger(SpringSymbolIndex.class);

	private final Listener projectListener = new Listener() {
		@Override
		public void created(IJavaProject project) {
			log.info("project created event: {}", project.getElementName());
			initializeProject(project, false);
		}

		@Override
		public void changed(IJavaProject project, boolean clean) {
			log.info("project changed event: {}", project.getElementName());
			initializeProject(project, clean);
		}

		@Override
		public void deleted(IJavaProject project) {
			log.info("project deleted event: {}", project.getElementName());
			deleteProject(project);
		}
	};

	private SpringIndexerXML springIndexerXML;
	private SpringIndexerJava springIndexerJava;
	private SpringFactoriesIndexer factoriesIndexer;
	private SpringIndexerConfigFiles configFilesIndexer;

	private String watchXMLChangedRegistration;
	
	// Futures resolved when project is initialized/indexed
	private Map<URI, CompletableFuture<IJavaProject>> initializedProjects = new HashMap<>();
	

	private SimpleWorkspaceService getWorkspaceService() {
		return server.getServer().getWorkspaceService();
	}

	private ProjectObserver getProjectObserver() {
		return params.projectObserver;
	}

	@Override
	public void afterPropertiesSet() throws Exception {
		log.debug("Setting up {}", this);

		SymbolHandler handler = new SymbolHandler() {
			@Override
			public void addSymbols(IJavaProject project, String docURI, List<SpringIndexElement> beanDefinitions,
					List<Diagnostic> diagnostics) {

				if (beanDefinitions != null) {
					springIndex.updateElements(project.getElementName(), docURI, beanDefinitions.toArray(SpringIndexElement[]::new));
				}
				
				if (diagnostics != null) {
					server.getTextDocumentService().publishDiagnostics(new TextDocumentIdentifier(docURI), diagnostics);
					// TODO: need to use real TextDocumentIdentifier because of the document version
				}
			}

			@Override
			public void addSymbols(IJavaProject project,
					Map<String, List<SpringIndexElement>> beanDefinitionsByDoc, Map<String, List<Diagnostic>> diagnosticsPerDoc) {

				if (beanDefinitionsByDoc != null) {

					// add beans per doc URI
					for (Entry<String, List<SpringIndexElement>> entry : beanDefinitionsByDoc.entrySet()) {
						String docURI = entry.getKey();
						List<SpringIndexElement> elements = entry.getValue();
						
						springIndex.updateElements(project.getElementName(), docURI, elements.toArray(SpringIndexElement[]::new));
					}
				}
				
				if (diagnosticsPerDoc != null) {
					for (String docURI : diagnosticsPerDoc.keySet()) {
						server.getTextDocumentService().publishDiagnostics(new TextDocumentIdentifier(docURI), diagnosticsPerDoc.get(docURI));
						// TODO: need to use real TextDocumentIdentifier because of the document version
					}
				}
			}
			
			@Override
			public void removeSymbols(IJavaProject project, String docURI) {
				springIndex.removeElements(project.getElementName(), docURI);
				
				// TODO remove diagnostics ?!? maybe, maybe not
				
			}

		};

		Map<String, SpringIndexerXMLNamespaceHandler> namespaceHandler = new HashMap<>();
		namespaceHandler.put("http://www.springframework.org/schema/beans", new SpringIndexerXMLNamespaceHandlerBeans());
		springIndexerXML = new SpringIndexerXML(handler, namespaceHandler, this.cache, projectFinder(), config::getExcludedSourcePaths);
		
		BiFunction<TextDocument, BiConsumer<String, Diagnostic>, IProblemCollector> problemCollectorFactory = (doc, aggregator) -> server.createProblemCollector(doc, aggregator);
		springIndexerJava = new SpringIndexerJava(handler, componentIndexers, this.cache, projectFinder(), server.getProgressService(), jdtReconciler, problemCollectorFactory, config.getJavaValidationSettingsJson(), cuCache, config::getExcludedSourcePaths);
		factoriesIndexer = new SpringFactoriesIndexer(handler, cache, config::getExcludedSourcePaths);
		configFilesIndexer = new SpringIndexerConfigFiles(bootPropertiesReconcileEngine, springFactoriesReconcileEngine,
				projectFinder(), server.getTextDocumentService(),
				(doc, aggregator) -> server.createProblemCollector(doc, aggregator), config::getExcludedSourcePaths);

		// the properties metadata of projects changed: their config files need to be reconciled again.
		// The client is told when that is done, as for all the other work queued for a project, so
		// that whatever it asked about the project in the meantime it can ask again
		params.indexProvider.onChange(projects -> projects.forEach(project -> {
			if (project.getElementName() != null) {
				Set<String> affectedProjects = Set.of(project.getElementName());
				CompletableFuture<Void> future = CompletableFuture.runAsync(new InitializeProject(project, configFilesIndexer, true), this.updateQueue)
						.thenAccept(v -> {
							if (server.getClient() != null) {
								server.getClient().indexUpdated(IndexUpdatedParams.of(affectedProjects));
							}
						});
				this.latestScheduledTaskByProject.put(project.getElementName(), future);
			}
		}));

		if (additionalIndexerProviders != null) {
			this.additionalIndexers = additionalIndexerProviders.stream().map(provider -> provider.createIndexer(handler)).toArray(SpringIndexer[]::new);
		}

		this.indexers = withAdditionalIndexers(
				factoriesIndexer, // factories indexder should be the first, so that java indexers and reconcilers can rely on those indexed elements
				springIndexerJava,
				configFilesIndexer
		);

		getWorkspaceService().onDidChangeWorkspaceFolders(evt -> {
			log.debug("workspace roots have changed event arrived - added: " + evt.getEvent().getAdded() + " - removed: " + evt.getEvent().getRemoved());
		});

		if (getProjectObserver() != null) {
			getProjectObserver().addListener(projectListener);
			log.info("project listener registered");
		}

		SimpleTextDocumentService documents = server.getTextDocumentService();
		documents.onDidSave(params -> {
			TextDocument document = params.getDocument();
			// Spring Boot LS get events from boot properties files as well, so filter them out
			if (BootJavaLanguageServerComponents.LANGUAGES.contains(document.getLanguageId())) {
				String docURI = document.getId().getUri();
				String content = document.get();
				this.updateDocument(docURI, content, "didSave event");
			}
		});

		config.addListener(evt -> {
			log.info("update settings of spring indexer - start");
			
			configurationChanged(SymbolIndexConfig.builder()
					.scanXml(config.isSpringXMLSupportEnabled())
					.xmlScanFolders(config.xmlBeansFoldersToScan())
					.scanTestJavaSources(config.isScanJavaTestSourcesEnabled())
					.excludeGeneratedSources(config.isExcludeGeneratedSourcesEnabled())
					.lombokSettings(config.getLombokSettings())
					.build());
			
			log.info("update settings of spring indexer - done");
		});
		
//		server.doOnInitialized(this::registerFileListeners);
		registerFileListeners();
		server.onShutdown(this::shutdown);
	}

	public void registerFileListeners() {
		List<String> globPattern = Stream.concat(
					Stream.of(springIndexerJava.getFileWatchPatterns(), factoriesIndexer.getFileWatchPatterns(), configFilesIndexer.getFileWatchPatterns()),
					Arrays.stream(additionalIndexers).map(SpringIndexer::getFileWatchPatterns))
				.flatMap(Arrays::stream)
				.distinct()
				.collect(Collectors.toList());

		getWorkspaceService().getFileObserver().onFilesChanged(globPattern, (files) -> {
			updateDocuments(files, "file changed");
		});

		// watch for creation of files and folders (basically everything) to catch folder rename events as well
		getWorkspaceService().getFileObserver().onFilesCreated(List.of("**/*"), (files) -> {
			createDocuments(files);
		});

		// watch for deletion of files and folders (basically everything) to catch folder rename events as well
		getWorkspaceService().getFileObserver().onFilesDeleted(List.of("**/*"), (files) -> {
			deleteDocuments(files);
		});
	}

	/** the given indexers, followed by the additional ones that were contributed by {@link SpringIndexerProvider}s */
	private SpringIndexer[] withAdditionalIndexers(SpringIndexer... builtInIndexers) {
		return Stream.concat(Arrays.stream(builtInIndexers), Arrays.stream(additionalIndexers)).toArray(SpringIndexer[]::new);
	}

	public void configurationChanged(SymbolIndexConfig config) {
		CompletableFuture.runAsync(() -> configureIndexer(config), this.updateQueue);

		Collection<? extends IJavaProject> projects = projectFinder().all();
		for (IJavaProject project : projects) {
			initializeProject(project, true);
		}
	}
	
	public void configureIndexer(SymbolIndexConfig config) {
		synchronized (this) {
			if (config.isScanXml() && !(Arrays.asList(this.indexers).contains(springIndexerXML))) {
				this.indexers = withAdditionalIndexers(springIndexerJava, factoriesIndexer, configFilesIndexer, springIndexerXML);
				springIndexerXML.updateScanFolders(config.getXmlScanFolders());
				addXmlFileListeners(Arrays.asList(springIndexerXML.getFileWatchPatterns()));
			} else if (!config.isScanXml() && Arrays.asList(this.indexers).contains(springIndexerXML)) {
				this.indexers = withAdditionalIndexers(springIndexerJava, factoriesIndexer, configFilesIndexer);
				springIndexerXML.updateScanFolders(new String[0]);
				removeXmlFileListeners();
			} else if (config.isScanXml()) {
				if (springIndexerXML.updateScanFolders(config.getXmlScanFolders())) {
					// should remove the old listeners before adding the new ones
					addXmlFileListeners(Arrays.asList(springIndexerXML.getFileWatchPatterns()));
				}
			}
			springIndexerJava.setScanTestJavaSources(config.isScanTestJavaSources());
			springIndexerJava.setExcludeGeneratedSources(config.isExcludeGeneratedSources());
			springIndexerJava.setLombokSettings(config.getLombokSettings());
			springIndexerJava.setValidationSeveritySettings(this.config.getJavaValidationSettingsJson());
		}
	}
	
	private void addXmlFileListeners(List<String> globPattern) {
		removeXmlFileListeners();
		watchXMLChangedRegistration = getWorkspaceService().getFileObserver().onFilesChanged(globPattern,
				(files) -> {
					updateDocuments(files, "xml changed");
				});
	}
	
	private void removeXmlFileListeners() {
		if (watchXMLChangedRegistration != null) {
			getWorkspaceService().getFileObserver().unsubscribe(watchXMLChangedRegistration);
			watchXMLChangedRegistration = null;
		}
	}
	
	public void shutdown() {
		try {
			synchronized(this) {
				if (updateQueue != null && !updateQueue.isShutdown()) {
					updateQueue.shutdownNow();
				}

				if (getProjectObserver() != null) {
					getProjectObserver().removeListener(projectListener);
				}
			}
		} catch (Exception e) {
			log.error("{}", e);
		}
	}
	
	public CompletableFuture<Void> initializeProject(IJavaProject project, boolean clean) {
		CompletableFuture<Void> cf = _initializeProject(project, clean);
		cf.thenAccept( f -> {
			projectInitializedFuture(project).complete(null);
		});
		
		return cf;
	}
	
	private CompletableFuture<Void> _initializeProject(IJavaProject project, boolean clean) {
		try {
			if (SpringProjectUtil.isBootProject(project) || SpringProjectUtil.isSpringProject(project)) {

				if (project.getElementName() == null) {
					// Projects indexed by name. No name  - no index for it
					log.debug("Project with NULL name is being initialized");
					return CompletableFuture.completedFuture(null);
					
				} else {
					
					synchronized(this) { // synchronized since the `indexers` array can change via a settings change
						@SuppressWarnings("unchecked")
						CompletableFuture<Void>[] futures = new CompletableFuture[this.indexers.length + 1];

						// clean future
						futures[0] = CompletableFuture.runAsync(() -> {
							springIndex.removeProject(project.getElementName());
						}, this.updateQueue);
						
						// index futures
						for (int i = 0; i < this.indexers.length; i++) {
							InitializeProject initializeItem = new InitializeProject(project, this.indexers[i], clean);
							futures[i + 1] = CompletableFuture.runAsync(initializeItem, this.updateQueue);
						}
						
						CompletableFuture<Void> future = CompletableFuture.allOf(futures);
						Set<String> affectedProjects = Set.of(project.getElementName());

						future = future
								.thenAccept(v -> {
									if (server.getClient() != null) {
										server.getClient().indexUpdated(IndexUpdatedParams.of(affectedProjects));
									}
								})
								.thenAccept(v -> listeners.fire(affectedProjects));

						this.latestScheduledTaskByProject.put(project.getElementName(), future);
						return future;
					}
				}
			} else {
				return deleteProject(project);
			}
		} catch (Throwable  e) {
			log.error("", e);
			return Futures.error(e);
		}
	}

	public SpringIndexerJava getJavaIndexer() {
		return springIndexerJava;
	}

	/** the indexers that were contributed by {@link SpringIndexerProvider}s, next to the built-in ones (the one for Kotlin, for example) */
	public SpringIndexer[] getAdditionalIndexers() {
		return additionalIndexers.clone();
	}

	public SpringIndexerConfigFiles getConfigFilesIndexer() {
		return configFilesIndexer;
	}
	
	public CompletableFuture<Void> deleteProject(IJavaProject project) {
		try {
			if (project.getElementName() == null) {
				// Projects indexed by name. No name  - no index for it
				log.debug("Project with NULL name is being removed");
				return CompletableFuture.completedFuture(null);
			} else {
				DeleteProject initializeItem = new DeleteProject(project, this.indexers);
				CompletableFuture<Void> future = CompletableFuture.runAsync(initializeItem, this.updateQueue);
				this.latestScheduledTaskByProject.put(project.getElementName(), future);

				return future;
			}
		} catch (Throwable  e) {
			log.error("", e);
			return Futures.error(e);
		}
	}

	public CompletableFuture<Void> createDocument(String docURI) {
		String[] docURIs = unfold(docURI);
		return createDocuments(docURIs);
	}

	public CompletableFuture<Void> createDocuments(String[] docURIs) {
		synchronized(this) {
			List<CompletableFuture<Void>> futures = new ArrayList<>();
			
			docURIs = unfold(docURIs);
			
			Set<String> affectedProjects = new LinkedHashSet<>();

			for (SpringIndexer indexer : this.indexers) {
				String[] interestingDocs = getDocumentsInterestingForIndexer(indexer, docURIs);
				Map<String, IJavaProject> projectsForDocs = getProjectsForDocs(interestingDocs);
				Map<IJavaProject, List<String>> projectMapping = getProjectMapping(projectsForDocs);
				
				for (IJavaProject project : projectMapping.keySet()) {
					List<String> docs = projectMapping.get(project);
					
					try {
						DocumentDescriptor[] updatedDocs = docs.stream().map(doc -> DocumentDescriptor.createFromUri(doc)).toArray(DocumentDescriptor[]::new);
						futures.add(updateItems(project, updatedDocs, indexer));
					}
					catch (Exception e) {
						log.error("{}", e);
					}
					
					affectedProjects.add(project.getElementName());
				}
			}

			CompletableFuture<Void> future = CompletableFuture.allOf((CompletableFuture[]) futures.toArray(new CompletableFuture[futures.size()]));
			future = future
					.thenAccept(v -> {
						if (server.getClient() != null) {
							server.getClient().indexUpdated(IndexUpdatedParams.of(affectedProjects));
						}
					})
					.thenAccept(v -> listeners.fire(affectedProjects));
			return future;
		}
	}

	public static String[] unfold(String... docURIs) {
		Set<String> result = new HashSet<>();
		
		for (int i = 0; i < docURIs.length; i++) {
			File file = UriUtil.toFile(docURIs[i]);
			Path path = file.toPath();
			
			if (Files.isRegularFile(path)) {
				result.add(docURIs[i]);
			}
			else if (Files.isDirectory(path)) {
				try (Stream<Path> walk = Files.walk(path)) {
					walk
						.filter(Files::isRegularFile)
						.map(filePath -> filePath.toAbsolutePath().toString())
						.map(filePath -> UriUtil.toUri(new File(filePath)).toASCIIString())
						.forEach(docURI -> result.add(docURI));
				} catch (IOException e) {
					log.error("error unfolding: " + path.toString(), e);
				}
			}
		}
		
		return (String[]) result.toArray(new String[result.size()]);
	}

	private JavaProjectFinder projectFinder() {
		return params.projectFinder;
	}

	public CompletableFuture<Void> updateDocument(String docURI, String content, String reason) {
		log.info("Update document [{}]: {}", reason, docURI);
		
		synchronized(this) {
			List<CompletableFuture<Void>> futures = new ArrayList<>();
			Set<String> affectedProjects = new LinkedHashSet<>();

			for (SpringIndexer indexer : this.indexers) {
				if (indexer.isInterestedIn(docURI)) {
					Optional<IJavaProject> maybeProject = projectFinder().find(new TextDocumentIdentifier(docURI));
					if (maybeProject.isPresent()) {
						try {
							DocumentDescriptor updatedDoc = DocumentDescriptor.createFromUri(docURI);
							futures.add(updateItem(maybeProject.get(), updatedDoc, content, indexer));
						}
						catch (Exception e) {
							log.error("{}", e);
						}
						affectedProjects.add(maybeProject.get().getElementName());
					}
				}
			}
			CompletableFuture<Void> future = CompletableFuture.allOf((CompletableFuture[]) futures.toArray(new CompletableFuture[futures.size()]));
			future = future
					.thenAccept(v -> {
						if (server.getClient() != null) {
							server.getClient().indexUpdated(IndexUpdatedParams.of(affectedProjects));
						}
					})
					.thenAccept(v -> listeners.fire(affectedProjects));
			return future;
		}
	}

	public CompletableFuture<Void> updateDocuments(String[] docURIs, String reason) {
		for (String docURI : docURIs) {
			log.info("Update document [{}]: {}", reason, docURI);
		}
		
		synchronized(this) {
			List<CompletableFuture<Void>> futures = new ArrayList<>();
			Set<String> affectedProjects = new LinkedHashSet<>();

			for (SpringIndexer indexer : this.indexers) {
				String[] interestingDocs = getDocumentsInterestingForIndexer(indexer, docURIs);
				Map<String, IJavaProject> projectsForDocs = getProjectsForDocs(interestingDocs);
				Map<IJavaProject, List<String>> projectMapping = getProjectMapping(projectsForDocs);
				
				for (IJavaProject project : projectMapping.keySet()) {
					List<String> docs = projectMapping.get(project);
					
					try {
						DocumentDescriptor[] updatedDocs = docs.stream().map(doc -> DocumentDescriptor.createFromUri(doc)).toArray(DocumentDescriptor[]::new);
						futures.add(updateItems(project, updatedDocs, indexer));
					}
					catch (Exception e) {
						log.error("{}", e);
					}
					
					affectedProjects.add(project.getElementName());
				}
			}
			CompletableFuture<Void> future = CompletableFuture.allOf((CompletableFuture[]) futures.toArray(new CompletableFuture[futures.size()]));
			future = future
					.thenAccept(v -> {
						if (server.getClient() != null) {
							server.getClient().indexUpdated(IndexUpdatedParams.of(affectedProjects));
						}
					})
					.thenAccept(v -> listeners.fire(affectedProjects));
			return future;
		}
	}
	
	private Map<String, IJavaProject> getProjectsForDocs(String[] docURIs) {
		Map<String, IJavaProject> result = new HashMap<>();
		
		for (String docURI : docURIs) {
			Optional<IJavaProject> project = projectFinder().find(new TextDocumentIdentifier(docURI));
			if (project.isPresent()) {
				result.put(docURI, project.get());
			}
		}
		return result;
	}

	private Map<IJavaProject, List<String>> getProjectMapping(Map<String, IJavaProject> docsToProject) {
		return docsToProject.keySet().stream().collect(Collectors.groupingBy(docURI -> docsToProject.get(docURI)));
	}

	private Map<IJavaProject, Set<String>> getDocsPerProjectFromPaths(String[] paths) {
		Map<IJavaProject, Set<String>> result = new HashMap<>();
		if (paths == null || paths.length == 0) {
			return result;
		}

		Map<String, IJavaProject> projectByName = new HashMap<>();
		for (IJavaProject project : projectFinder().all()) {
			if (project.getElementName() != null) {
				projectByName.put(project.getElementName(), project);
			}
		}

		Collection<ProjectElement> projects = springIndex.getProjects();
		for (ProjectElement projectElement : projects) {
			IJavaProject javaProject = projectByName.get(projectElement.getProjectName());
			if (javaProject == null) {
				continue;
			}
			Set<String> docsForProject = result.computeIfAbsent(javaProject, p -> new HashSet<>());
			for (SpringIndexElement child : projectElement.getChildren()) {
				if (child instanceof DocumentElement) {
					DocumentElement docElement = (DocumentElement) child;
					String docURI = docElement.getDocURI();
					for (String path : paths) {
						if (docURI.startsWith(path)) {
							docsForProject.add(docURI);
							break;
						}
					}
				}
			}
		}
		return result;
	}

	/** whether the document is in one of the excluded source paths, so that it is not indexed */
	private boolean isExcluded(IJavaProject project, String docURI) {
		return config.getExcludedSourcePaths().matches(project, docURI);
	}

	private String[] getDocumentsInterestingForIndexer(SpringIndexer indexer, String[] docURIs) {
		return Arrays.stream(docURIs).filter(docURI -> indexer.isInterestedIn(docURI)).toArray(String[]::new);
	}

	public CompletableFuture<Void> deleteDocument(String deletedDocURI) {
		return deleteDocuments(new String[] {deletedDocURI});
	}

	public CompletableFuture<Void> deleteDocuments(String[] deletedPathURIs) {
		synchronized(this) {
			try {
				List<CompletableFuture<Void>> futures = new ArrayList<>();
				Set<String> affectedProjects = new LinkedHashSet<>();
				Map<IJavaProject, Set<String>> projectMapping = getDocsPerProjectFromPaths(deletedPathURIs);

				// the documents the indexers keep something about though they have no elements in the index
				for (IJavaProject project : projectFinder().all()) {
					if (project.getElementName() != null) {
						for (SpringIndexer indexer : this.indexers) {
							Collection<String> tracked = indexer.getTrackedDocuments(project, deletedPathURIs);
							if (!tracked.isEmpty()) {
								projectMapping.computeIfAbsent(project, p -> new HashSet<>()).addAll(tracked);
							}
						}
					}
				}
				
				for (IJavaProject project : projectMapping.keySet()) {
					Set<String> docURIs = projectMapping.get(project);
					
					if (docURIs != null && docURIs.size() > 0) {
						DeleteItems deleteItems = new DeleteItems(project, (String[]) docURIs.toArray(new String[docURIs.size()]), this.indexers);
						CompletableFuture<Void> future = CompletableFuture.runAsync(deleteItems, this.updateQueue);
	
						this.latestScheduledTaskByProject.put(project.getElementName(), future);
						futures.add(future);
						
						affectedProjects.add(project.getElementName());
					}
				}

				if (futures.size() > 0) {
					CompletableFuture<Void> future = CompletableFuture.allOf((CompletableFuture[]) futures.toArray(new CompletableFuture[futures.size()]));
					future = future
							.thenAccept(v -> {
								if (server.getClient() != null) {
									server.getClient().indexUpdated(IndexUpdatedParams.of(affectedProjects));
								}
							})
							.thenAccept(v -> listeners.fire(affectedProjects));
					return future;
				}
				else {
					return CompletableFuture.completedFuture(null);
				}
			}
			catch (Exception e) {
				log.error("", e);
				return Futures.error(e);
			}
		}
	}

	public List<WorkspaceSymbol> getAllSymbols(String query) {
		long start = System.currentTimeMillis();

		try {
			return getAllSymbolsFromMetamodelIndex(query);
		}
		finally {
			long end = System.currentTimeMillis();
			log.info("workspace symbols computation took " + (end - start) + "ms");
		}
	}
	
	private List<WorkspaceSymbol> getAllSymbolsFromMetamodelIndex(String query) {
		Collection<ProjectElement> projects = springIndex.getProjects();
		Predicate<DocumentElement> documentPredicate = (document) -> true;

		if (query.startsWith(QUERY_PARAM_LOCATION_PREFIX)) {
			String locationPrefix = extractQueryParamValue(query, QUERY_PARAM_LOCATION_PREFIX);
			query = removeQueryParam(query);

			documentPredicate = (document) -> document.getDocURI().startsWith(locationPrefix);
		}
		else if (query.startsWith(QUERY_PARAM_PROJECT_NAME)) {
			String projectName = extractQueryParamValue(query, QUERY_PARAM_PROJECT_NAME);
			query = removeQueryParam(query);

			ProjectElement project = springIndex.getProject(projectName);
			projects = project != null ? List.of(project) : List.of();
		}

		if (query.startsWith("*")) {
			query = query.substring(1);
		}

		final String finalQuery = query;
		Predicate<DocumentSymbol> symbolPredicate = query.length() > 0 ? (symbol) -> StringUtil.containsCharactersCaseInsensitive(symbol.getName(), finalQuery) : (symbol) -> true;
		
		List<WorkspaceSymbol> workspaceSymbols = SpringIndexToSymbolsConverter.createWorkspaceSymbols(projects, documentPredicate, symbolPredicate);
		return workspaceSymbols;
	}
	
	/**
	 * Extracts the value of a query parameter of the form {@code <param>:<value>?<query>}
	 * (with the {@code ?<query>} part being optional).
	 */
	private static String extractQueryParamValue(String query, String param) {
		int separatorIndex = query.indexOf("?");
		return separatorIndex > 0
				? query.substring(param.length(), separatorIndex)
				: query.substring(param.length());
	}

	/**
	 * Removes the leading {@code <param>:<value>?} part from the query
	 * and returns the remaining symbol query (empty if there is none).
	 */
	private static String removeQueryParam(String query) {
		int separatorIndex = query.indexOf("?");
		return separatorIndex > 0 ? query.substring(separatorIndex + 1) : "";
	}

	synchronized private CompletableFuture<IJavaProject> projectInitializedFuture(IJavaProject project) {
		if (project == null) {
			return CompletableFuture.completedFuture(null);
		} else {
			URI uri = project.getLocationUri();
			return initializedProjects.computeIfAbsent(uri, u -> CompletableFuture.completedFuture(project));
		}
	}
	
	public List<? extends WorkspaceSymbol> getSymbols(String docURI) {
		return getWorkspaceSymbolsFromMetamodelIndex(docURI);
	}
	
	public List<? extends DocumentSymbol> getDocumentSymbols(String docURI) {
		return getDocumentSymbolsFromMetamodelIndex(docURI);
	}
	
	public List<? extends WorkspaceSymbol> getWorkspaceSymbolsFromMetamodelIndex(String docURI) {
		List<WorkspaceSymbol> result = new ArrayList<>();
		
		Deque<DocumentSymbol> remainingSymbols = new ArrayDeque<>();
		List<? extends DocumentSymbol> documentSymbols = getDocumentSymbolsFromMetamodelIndex(docURI);
		
		remainingSymbols.addAll(documentSymbols);
		
		while (!remainingSymbols.isEmpty()) {
			DocumentSymbol documentSymbol = remainingSymbols.poll();
			
			WorkspaceSymbol workspaceSymbol = new WorkspaceSymbol();
			workspaceSymbol.setName(documentSymbol.getName());
			workspaceSymbol.setKind(documentSymbol.getKind());
			workspaceSymbol.setTags(documentSymbol.getTags());
			
			Location location = new Location(docURI, documentSymbol.getRange());
			workspaceSymbol.setLocation(Either.forLeft(location));
			
			result.add(workspaceSymbol);

			if (documentSymbol.getChildren() != null) {
				remainingSymbols.addAll(documentSymbol.getChildren());
			}
		}
		
		return result;
	}
	
	public List<? extends DocumentSymbol> getDocumentSymbolsFromMetamodelIndex(String docURI) {
		try {
			TextDocument doc = server.getTextDocumentService().getLatestSnapshot(docURI);
			URI uri = URI.create(docURI);

			CompletableFuture<IJavaProject> projectInitialized = futureProjectFinder.findFuture(uri).thenCompose(project -> projectInitializedFuture(project));
			IJavaProject project = projectInitialized.get(15, TimeUnit.SECONDS);

			ImmutableList.Builder<DocumentSymbol> builder = ImmutableList.builder();

			if (project != null && doc != null) {

				// Collect symbols from the opened document
				synchronized(this) {
					for (SpringIndexer indexer : this.indexers) {
						if (indexer.isInterestedIn(docURI) && !isExcluded(project, docURI)) {
							try {
								List<DocumentSymbol> adhocDocumentSymbols = indexer.computeDocumentSymbols(project, docURI, doc.get());
								builder.addAll(adhocDocumentSymbols);
							} catch (Exception e) {
								log.error("{}", e);
							}
						}
					}
				}

			} else {
				
				// Take symbols from the index if there is no opened document.
				DocumentElement document = springIndex.getDocument(docURI);
				if (document != null) {
					List<SpringIndexElement> children = document.getChildren();
					builder.addAll(SpringIndexToSymbolsConverter.createDocumentSymbols(children));
				}

			}
			return builder.build();
		} catch (Exception e) {
			log.warn("", e);
			return Collections.emptyList();
		}
	}
	
	@Override
	public CompletableFuture<List<Bean>> beans(BeansParams params) {
		String projectName = params.getProjectName();
		CompletableFuture<Void> latestTask = this.latestScheduledTaskByProject.get(projectName);

		if (latestTask != null) {
			return latestTask.thenApply((e) -> {
				Bean[] beansOfProject = springIndex.getBeansOfProject(projectName);
				return beansOfProject != null ? Arrays.asList(beansOfProject) : Collections.emptyList();
			});
		}
		else {
			return CompletableFuture.completedFuture(null);
		}
	}

	@Override
	public CompletableFuture<List<Bean>> matchingBeans(MatchingBeansParams params) {
		String projectName = params.getProjectName();
		String matchType = params.getBeanTypeToMatch();

		CompletableFuture<Void> latestTask = this.latestScheduledTaskByProject.get(projectName);

		if (latestTask != null) {
			return latestTask.thenApply((e) -> {
				Bean[] matchingBeans = springIndex.getMatchingBeans(projectName, matchType);
				return matchingBeans != null ? Arrays.asList(matchingBeans) : Collections.emptyList();
			});
		}
		else {
			return CompletableFuture.completedFuture(null);
		}
	}

	/**
	 * inserts a noop operation into the worker/update quene, which allows invokers to use the
	 * returned future to wait for the queue items in the queue to be completed which got inserted before
	 * this noop.
	 */
	public CompletableFuture<Void> waitOperation() {
		return CompletableFuture.runAsync(new Runnable() {
			@Override
			public void run() {
			}
		}, this.updateQueue);
	}

	/**
	 * Like {@link #waitOperation()}, but only for the given projects: the returned future completes
	 * once the latest work queued for each of them is done, without waiting for the work queued for
	 * other projects after that - so waiting for a project that has been indexed already does not
	 * wait for the rest of the workspace. Since the queue works off its items in order, everything
	 * queued for these projects before is done by then as well.
	 */
	public CompletableFuture<Void> waitOperation(Collection<String> projectNames) {
		return waitForProjects(latestScheduledTaskByProject, projectNames, this::waitOperation);
	}

	/**
	 * Waits for the latest task of every given project - a failed one counts as done, like the
	 * tasks before a {@link #waitOperation()} do. Falls back to waiting for the whole queue if a
	 * project has no task: a project that appeared just now may not have had its initialization
	 * queued yet, and its index is not to be taken as complete before that.
	 */
	static CompletableFuture<Void> waitForProjects(Map<String, CompletableFuture<Void>> latestTaskByProject,
			Collection<String> projectNames, Supplier<CompletableFuture<Void>> waitForAll) {
		List<CompletableFuture<Void>> tasks = new ArrayList<>(projectNames.size());
		for (String projectName : projectNames) {
			CompletableFuture<Void> latestTask = projectName == null ? null : latestTaskByProject.get(projectName);
			if (latestTask == null) {
				return waitForAll.get();
			}
			tasks.add(latestTask.exceptionally(error -> null));
		}
		return CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new));
	}


	//
	//
	// worker queue items to initialize, update, or delete symbols for files and projects
	//
	//

	private class InitializeProject implements Runnable {

		private final IJavaProject project;
		private final SpringIndexer indexer;
		private final boolean clean;

		public InitializeProject(IJavaProject project, SpringIndexer indexer, boolean clean) {
			this.project = project;
			this.indexer = indexer;
			this.clean = clean;
			log.debug("{} created ", indexer.getClass().getSimpleName());
		}

		@Override
		public void run() {
			log.debug("{} starting...", indexer.getClass().getSimpleName());
			try {
				indexer.initializeProject(project, this.clean);

				log.debug("{} completed", indexer.getClass().getSimpleName());
			} catch (Throwable e) {
				log.error("{} threw exception", indexer.getClass().getSimpleName(), e);
			}
		}
	}

	CompletableFuture<Void> updateItem(IJavaProject project, DocumentDescriptor updatedDoc, String content, SpringIndexer indexer) {
		log.debug("scheduling updateItem {}. {},  {}, {}", project.getElementName(), updatedDoc.getDocURI(), updatedDoc.getLastModified(), indexer);

		CompletableFuture<Void> future = CompletableFuture.runAsync(() -> {
			try {
				log.debug("updateItem {}. {},  {}, {}", project.getElementName(), updatedDoc.getDocURI(), updatedDoc.getLastModified(), indexer);
				if (isExcluded(project, updatedDoc.getDocURI())) {
					indexer.excludedFilesChanged(project, new DocumentDescriptor[] { updatedDoc });
				} else {
					indexer.updateFile(project, updatedDoc, content);
				}
			} catch (Exception e) {
				log.error("{}", e);
			}
		}, this.updateQueue);
		
		this.latestScheduledTaskByProject.put(project.getElementName(), future);
		return future;
	}

	CompletableFuture<Void> updateItems(IJavaProject project, DocumentDescriptor[] updatedDoc, SpringIndexer indexer) {
		for (DocumentDescriptor doc : updatedDoc) {
			log.debug("scheduling updateItem {}. {},  {}, {}", project.getElementName(), doc.getDocURI(), doc.getLastModified(), indexer);
		}

		CompletableFuture<Void> future = CompletableFuture.runAsync(() -> {
			
			try {
				for (DocumentDescriptor doc : updatedDoc) {
					log.debug("updateItem {}. {},  {}, {}", project.getElementName(), doc.getDocURI(), doc.getLastModified(), indexer);
				}

				Map<Boolean, List<DocumentDescriptor>> byExclusion = Arrays.stream(updatedDoc)
						.collect(Collectors.partitioningBy(doc -> isExcluded(project, doc.getDocURI())));

				if (!byExclusion.get(false).isEmpty()) {
					indexer.updateFiles(project, byExclusion.get(false).toArray(DocumentDescriptor[]::new));
				}
				if (!byExclusion.get(true).isEmpty()) {
					indexer.excludedFilesChanged(project, byExclusion.get(true).toArray(DocumentDescriptor[]::new));
				}
			} catch (Exception e) {
				log.error("{}", e);
			}
		}, this.updateQueue);
		
		this.latestScheduledTaskByProject.put(project.getElementName(), future);
		return future;
	}

	private class DeleteItems implements Runnable {

		private final String[] docURIs;
		private final IJavaProject project;
		private final SpringIndexer[] indexer;

		public DeleteItems(IJavaProject project, String[] docURIs, SpringIndexer[] indexer) {
			this.project = project;
			this.docURIs = docURIs;
			this.indexer = indexer;
		}

		@Override
		public void run() {
			try {
				for (String doc : this.docURIs) {
					springIndex.removeElements(project.getElementName(), doc);
				}
				
				for (SpringIndexer index : this.indexer) {
					index.removeFiles(project, docURIs);
				}

			} catch (Exception e) {
				log.error("{}", e);
			}
		}
	}

	private class DeleteProject implements Runnable {

		private final IJavaProject project;
		private final SpringIndexer[] indexer;

		public DeleteProject(IJavaProject project, SpringIndexer[] indexer) {
			this.project = project;
			this.indexer = indexer;
			log.debug("{} created ", this);
		}

		@Override
		public void run() {
			log.debug("{} starting...", this);
			try {
				for (SpringIndexer index : this.indexer) {
					index.removeProject(project);
				}
				springIndex.removeProject(project.getElementName());

				if (server.getClient() != null) {
					server.getClient().indexUpdated(IndexUpdatedParams.of(project.getElementName()));
				}

				listeners.fire(Set.of(project.getElementName()));

				log.debug("{} completed", this);
			} catch (Throwable e) {
				log.error("{} threw exception", this, e);
			}
		}

	}

	/**
	 * Registers a listener that is notified whenever the index changes, with the names of the
	 * projects affected by that particular change.
	 */
	public void onUpdate(Consumer<Set<String>> listener) {
		listeners.add(listener);
	}

}
