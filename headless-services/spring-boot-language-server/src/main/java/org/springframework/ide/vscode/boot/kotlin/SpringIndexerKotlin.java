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
package org.springframework.ide.vscode.boot.kotlin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.lsp4j.DocumentSymbol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ide.vscode.boot.index.SpringIndexToSymbolsConverter;
import org.springframework.ide.vscode.boot.java.annotations.AnnotationHierarchies;
import org.springframework.ide.vscode.boot.java.beans.CachedIndexElement;
import org.springframework.ide.vscode.boot.java.handlers.SpringComponentIndexer;
import org.springframework.ide.vscode.boot.java.lombok.LombokSettings;
import org.springframework.ide.vscode.boot.java.reconcilers.ReconcilingIndex;
import org.springframework.ide.vscode.boot.java.utils.DocumentDescriptor;
import org.springframework.ide.vscode.boot.java.utils.DocumentUtils;
import org.springframework.ide.vscode.boot.java.utils.ExcludedSourcePaths;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexer;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerJavaAstScanner;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerJavaContext;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerJavaDependencyTracker;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerJavaScanResult;
import org.springframework.ide.vscode.boot.java.utils.SymbolHandler;
import org.springframework.ide.vscode.boot.kotlin.ast.KotlinDomBuilder;
import org.springframework.ide.vscode.boot.kotlin.bindings.KotlinDeclarationIndex;
import org.springframework.ide.vscode.boot.kotlin.bindings.KotlinTypeResolver;
import org.springframework.ide.vscode.boot.kotlin.syntax.KotlinSyntaxReader;
import org.springframework.ide.vscode.boot.kotlin.syntax.KotlinSyntaxApiReader;
import org.springframework.ide.vscode.boot.kotlin.syntax.KotlinSyntax;
import org.springframework.ide.vscode.commons.jandex.JandexClasspath;
import org.springframework.ide.vscode.commons.protocol.java.Classpath;
import org.springframework.ide.vscode.commons.protocol.java.Classpath.CPE;
import org.springframework.ide.vscode.commons.java.ClasspathIndex;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.java.JavaProject;
import org.springframework.ide.vscode.commons.languageserver.reconcile.IProblemCollector;
import org.springframework.ide.vscode.commons.languageserver.reconcile.ReconcileProblem;
import org.springframework.ide.vscode.commons.util.FileObserver;
import org.springframework.ide.vscode.commons.util.UriUtil;
import org.springframework.ide.vscode.commons.util.text.TextDocument;

/**
 * Indexes Kotlin source files the way {@code SpringIndexerJava} indexes Java source files: the
 * Kotlin file is parsed into an AST that the indexers of the Java side understand, and the very
 * same {@link SpringComponentIndexer}s run on it. This indexer is a separate implementation that
 * does not share any state with the Java one, so it can be switched on and off on its own (see
 * {@code BootJavaConfig#isKotlinSupportEnabled()}).
 * <p>
 * The nodes of the Kotlin AST resolve to JDT bindings that are adapters over the Kotlin type
 * resolution (see {@link KotlinDomBuilder}), so the indexers of the Java side run on it unchanged.
 * <p>
 * The classes of a project can refer to the classes in the Kotlin sources of the modules it depends
 * on: the source folders of other workspace projects on its classpath (a module of the same Maven
 * build in the standalone language server, a project reference in JDT LS). Those files are read for
 * the classes they declare, which come after the ones of the project itself and before the
 * classpath, they are not indexed for the project. When one of them changes, every project that
 * depends on it learns about it.
 * <p>
 * It is a prototype: there is no persistent cache, and nothing is reconciled. A file that changes
 * is indexed again on its own, not the files that depend on it.
 *
 * @author Martin Lippert
 */
public class SpringIndexerKotlin implements SpringIndexer {

	private static final Logger log = LoggerFactory.getLogger(SpringIndexerKotlin.class);

	private static final IProblemCollector NO_OP_PROBLEM_COLLECTOR = new IProblemCollector() {
		@Override public void beginCollecting() {}
		@Override public void endCollecting() {}
		@Override public void accept(ReconcileProblem problem) {}
	};

	private final SymbolHandler symbolHandler;
	private final BooleanSupplier enabled;
	private final BooleanSupplier scanTestSources;
	private final Supplier<ExcludedSourcePaths> excludedSourcePaths;

	/** reads the Kotlin files, the parser is set up when the first file is read */
	private final KotlinSyntaxReader reader = new KotlinSyntaxApiReader();
	private final KotlinDomBuilder domBuilder = new KotlinDomBuilder();
	private final SpringIndexerJavaAstScanner astScanner;

	private final Supplier<FileObserver> fileObserver;

	private final Map<String, ProjectState> projects = new ConcurrentHashMap<>();

	/** what is known about the Kotlin sources of a project */
	private static class ProjectState {
		/** the classes in the Kotlin sources of the modules the project depends on */
		final KotlinDeclarationIndex dependencyDeclarations = new KotlinDeclarationIndex();
		/** the classes in the Kotlin sources of the project, which come before the ones of the modules it depends on */
		final KotlinDeclarationIndex declarations = new KotlinDeclarationIndex(dependencyDeclarations);
		final KotlinTypeResolver resolver;
		/** where the types of the classpath come from, see the constructor */
		final ClasspathIndex classpath;
		final Set<String> publishedDocs = ConcurrentHashMap.newKeySet();

		/** the source folders of the modules the project depends on, see {@link SpringIndexerKotlin#dependencySourceFolders} */
		final Set<Path> dependencyFolders;

		/** the index of the classpath this state created for itself, null if it uses the one of the project */
		private final JandexClasspath ownIndex;

		/**
		 * The types of the classpath come from a Jandex index of the classpath, as the Java indexer
		 * reads them from the jars of the classpath as well. A project that is backed by JDT LS has
		 * an index that asks the client for every type (one request per type, with what JDT LS
		 * reports about it), so a Jandex index of its classpath is created instead.
		 * <p>
		 * The index of such a project is not even asked for: creating it registers a listener with
		 * the project cache, which must not happen while the cache notifies its listeners.
		 */
		ProjectState(IJavaProject project, FileObserver fileObserver, Set<Path> dependencyFolders) {
			this.dependencyFolders = dependencyFolders;
			this.ownIndex = project instanceof JavaProject ? null : new JandexClasspath(project.getClasspath(), fileObserver, null);
			this.classpath = ownIndex != null ? ownIndex : project.getIndex();
			this.resolver = new KotlinTypeResolver(classpath, declarations);
		}

		boolean isInDependencyFolders(String file) {
			Path path = Paths.get(file).toAbsolutePath().normalize();
			return dependencyFolders.stream().anyMatch(path::startsWith);
		}

		void dispose() {
			if (ownIndex != null) {
				ownIndex.dispose();
			}
		}
	}

	/**
	 * @param componentIndexers the indexers that run on the Kotlin files, the ones of the Java side
	 * @param enabled whether Kotlin files are indexed at all
	 * @param scanTestSources whether the Kotlin files in the test source folders are indexed
	 * @param fileObserver watches the output folders for the Jandex index of the classpath
	 */
	public SpringIndexerKotlin(SymbolHandler symbolHandler, SpringComponentIndexer[] componentIndexers, BooleanSupplier enabled,
			BooleanSupplier scanTestSources, Supplier<FileObserver> fileObserver) {
		this(symbolHandler, componentIndexers, enabled, scanTestSources, fileObserver, () -> ExcludedSourcePaths.NONE, () -> false);
	}

	/**
	 * @param excludedSourcePaths source files in these paths are not indexed. They still take part in the type resolution
	 *        (as of the initialization of the project), as the files of the modules the project depends on do.
	 * @param excludeGeneratedTypes whether types that are marked as generated (see {@link org.springframework.ide.vscode.boot.java.utils.ASTUtils#isGenerated}) are left out of the index
	 */
	public SpringIndexerKotlin(SymbolHandler symbolHandler, SpringComponentIndexer[] componentIndexers, BooleanSupplier enabled,
			BooleanSupplier scanTestSources, Supplier<FileObserver> fileObserver, Supplier<ExcludedSourcePaths> excludedSourcePaths,
			BooleanSupplier excludeGeneratedTypes) {
		this.excludedSourcePaths = excludedSourcePaths;
		this.symbolHandler = symbolHandler;
		this.fileObserver = fileObserver;
		this.enabled = enabled;
		this.scanTestSources = scanTestSources;
		this.astScanner = new SpringIndexerJavaAstScanner(componentIndexers, new SpringIndexerJavaDependencyTracker(), (context, index) -> {}, excludeGeneratedTypes);
	}

	@Override
	public String[] getFileWatchPatterns() {
		return new String[] { "**/*.kt" };
	}

	/**
	 * Kotlin files, while the Kotlin support is on. Decides by the name only, so it can be asked about
	 * any path, also a repository-relative one (see {@code WorkingTreeStatus}).
	 */
	@Override
	public boolean isInterestedIn(String resource) {
		return enabled.getAsBoolean() && resource.endsWith(".kt");
	}

	@Override
	public void initializeProject(IJavaProject project, boolean clean) throws Exception {
		String projectName = project.getElementName();

		if (!enabled.getAsBoolean()) {
			ProjectState previous = projects.remove(projectName);
			if (previous != null) {
				previous.publishedDocs.forEach(docURI -> symbolHandler.removeSymbols(project, docURI));
				previous.dispose();
			}
			return;
		}

		long start = System.currentTimeMillis();

		Set<Path> ownFolders = kotlinSourceFolders(project);
		Set<Path> dependencyFolders = dependencySourceFolders(project, ownFolders);

		ProjectState state = new ProjectState(project, fileObserver.get(), dependencyFolders);
		ProjectState previous = projects.put(projectName, state);
		if (previous != null) {
			previous.publishedDocs.forEach(docURI -> symbolHandler.removeSymbols(project, docURI));
			previous.dispose();
		}

		ExcludedSourcePaths excluded = excludedSourcePaths.get();
		Map<Boolean, List<Path>> ownFiles = kotlinFiles(ownFolders).stream().collect(Collectors.partitioningBy(path -> excluded.matches(project, path)));

		List<DocumentDescriptor> docs = ownFiles.get(false).stream()
				.map(path -> DocumentDescriptor.createFromFile(path.toString()))
				.toList();

		// a file in a source folder of a module that is nested in a source folder of the project is the project's own
		Stream<Path> dependencyFiles = kotlinFiles(dependencyFolders).stream()
				.filter(path -> ownFolders.stream().noneMatch(own -> path.startsWith(own.toAbsolutePath().normalize())));

		// the own files that are excluded from the index are read for the classes they declare, as the ones of the modules the project depends on
		List<DocumentDescriptor> dependencyDocs = Stream.concat(dependencyFiles, ownFiles.get(true).stream())
				.map(path -> DocumentDescriptor.createFromFile(path.toString()))
				.toList();

		log.info("scan kotlin files for symbols for project: {} - no. of files: {} - no. of files of the modules it depends on: {}",
				projectName, docs.size(), dependencyDocs.size());

		for (DocumentDescriptor dependencyDoc : dependencyDocs) {
			KotlinSyntax.File syntax = read(dependencyDoc, null);
			if (syntax != null) {
				state.dependencyDeclarations.put(dependencyDoc.getDocURI(), syntax);
			}
		}

		scan(project, state, docs, null);

		log.info("scan kotlin files for symbols for project: {} took ms: {}", projectName, System.currentTimeMillis() - start);
	}

	@Override
	public void removeProject(IJavaProject project) throws Exception {
		ProjectState previous = projects.remove(project.getElementName());
		if (previous != null) {
			previous.dispose();
		}
	}

	@Override
	public void updateFile(IJavaProject project, DocumentDescriptor updatedDoc, String content) throws Exception {
		if (updatedDoc != null) {
			updateFiles(project, new DocumentDescriptor[] { updatedDoc }, content);
		}
	}

	@Override
	public void updateFiles(IJavaProject project, DocumentDescriptor[] updatedDocs) throws Exception {
		updateFiles(project, updatedDocs, null);
	}

	private void updateFiles(IJavaProject project, DocumentDescriptor[] updatedDocs, String content) throws Exception {
		if (!enabled.getAsBoolean() || updatedDocs == null) {
			return;
		}

		updateDependentProjects(project, updatedDocs, content);

		// A project without a state is one that was not initialized, and whether a project is indexed
		// at all is decided where it is initialized (it has to be a Spring project). So the change of
		// a file does not index it, the projects that depend on it have heard about the file above.
		ProjectState state = projects.get(project.getElementName());
		if (state == null) {
			return;
		}

		List<DocumentDescriptor> docs = Arrays.stream(updatedDocs)
				.filter(doc -> isInterestedIn(doc.getDocURI()))
				.filter(doc -> isInSourceFolders(project, doc.getFile()))
				.toList();

		for (DocumentDescriptor doc : docs) {
			symbolHandler.removeSymbols(project, doc.getDocURI());
		}

		scan(project, state, docs, content);
	}

	/**
	 * Tells the projects that depend on the module of the files about their new content: the files
	 * are in the source folders of the modules these projects depend on.
	 *
	 * @param content the content of the document if there is exactly one document, and its content
	 *        is not the one on disk, null otherwise
	 */
	private void updateDependentProjects(IJavaProject project, DocumentDescriptor[] updatedDocs, String content) {
		Map<DocumentDescriptor, Optional<KotlinSyntax.File>> syntaxes = new HashMap<>();

		for (Map.Entry<String, ProjectState> entry : projects.entrySet()) {
			if (entry.getKey().equals(project.getElementName())) {
				continue;
			}

			ProjectState dependent = entry.getValue();
			boolean changed = false;
			for (DocumentDescriptor doc : updatedDocs) {
				if (isInterestedIn(doc.getDocURI()) && dependent.isInDependencyFolders(doc.getFile())) {
					// read once, for all the projects that depend on the file
					Optional<KotlinSyntax.File> syntax = syntaxes.computeIfAbsent(doc, d -> Optional.ofNullable(read(d, updatedDocs.length == 1 ? content : null)));
					if (syntax.isPresent()) {
						dependent.dependencyDeclarations.put(doc.getDocURI(), syntax.get());
					}
					else {
						dependent.dependencyDeclarations.remove(doc.getDocURI());
					}
					changed = true;
				}
			}

			if (changed) {
				dependent.resolver.clearCaches();
			}
		}
	}

	/** @return null if the file cannot be read or parsed */
	private KotlinSyntax.File read(DocumentDescriptor doc, String content) {
		try {
			String text = content != null ? content : Files.readString(Paths.get(doc.getFile()), StandardCharsets.UTF_8);
			return reader.read(fileName(doc.getFile()), text);
		}
		catch (IOException | RuntimeException e) {
			log.error("error parsing kotlin file {}", doc.getFile(), e);
			return null;
		}
	}

	@Override
	public void removeFiles(IJavaProject project, String[] docURIs) throws Exception {
		ProjectState state = projects.get(project.getElementName());
		if (state != null) {
			for (String docURI : docURIs) {
				state.declarations.remove(docURI);
				state.publishedDocs.remove(docURI);
			}
			state.resolver.clearCaches();
		}

		// the projects that depend on the module of the files, which can be this project as well: it
		// is asked to remove the files of a module it depends on if that module is not indexed itself
		for (ProjectState dependent : projects.values()) {
			boolean removed = false;
			for (String docURI : docURIs) {
				removed |= dependent.dependencyDeclarations.remove(docURI);
			}
			if (removed) {
				dependent.resolver.clearCaches();
			}
		}
	}

	/**
	 * Every Kotlin file of the project takes part in the type resolution, also one that has nothing
	 * in the index: a file with constants only, or with classes that are no Spring components. The
	 * index does not know about such a file, so nobody would ask to remove it when it is deleted,
	 * and its classes and constants would still be found.
	 */
	@Override
	public Collection<String> getTrackedDocuments(IJavaProject project, String[] pathURIs) {
		ProjectState state = projects.get(project.getElementName());
		if (state == null || pathURIs == null) {
			return List.of();
		}

		return Stream.concat(state.declarations.files().stream(), state.dependencyDeclarations.files().stream())
				.filter(docURI -> Arrays.stream(pathURIs).anyMatch(docURI::startsWith))
				.collect(Collectors.toSet());
	}

	@Override
	public List<DocumentSymbol> computeDocumentSymbols(IJavaProject project, String docURI, String content) throws Exception {
		if (!enabled.getAsBoolean() || content == null || !isInterestedIn(docURI)) {
			return Collections.emptyList();
		}

		// The symbols are computed while the symbol index is locked, on a request thread. So the state
		// of a project that is not indexed yet is not created here: that sets up the index of the
		// classpath, and it must not hold up (or block) the indexing of the project, which needs the
		// same lock. The outline is empty until the project is indexed.
		ProjectState state = projects.get(project.getElementName());
		if (state == null) {
			return Collections.emptyList();
		}

		String file = UriUtil.toFileString(docURI);
		KotlinSyntax.File syntax = reader.read(fileName(file), content);

		// The file takes part with what the editor has, which may never be saved. So it does not go
		// into the declarations of the project, which the indexing of the other files works with (on
		// another thread): it comes on top of them, for this outline only. A class that the editor does
		// not have anymore is still found there as the one that was saved.
		KotlinDeclarationIndex withEditorContent = new KotlinDeclarationIndex(state.declarations);
		withEditorContent.put(docURI, syntax);
		KotlinTypeResolver resolver = new KotlinTypeResolver(state.classpath, withEditorContent);

		SpringIndexerJavaScanResult result = new SpringIndexerJavaScanResult(project, new String[] { file });
		scanFile(project, new AnnotationHierarchies(), resolver, docURI, file, 0, content, syntax, result);

		return SpringIndexToSymbolsConverter.createDocumentSymbols(result.getGeneratedIndexElements().stream()
				.map(CachedIndexElement::getIndexElement)
				.filter(element -> element != null)
				.toList());
	}

	/**
	 * Indexes the documents in two passes: all of them are parsed first and registered in the
	 * declarations of the project, since the classes in the files refer to each other. Then they
	 * are indexed.
	 *
	 * @param content the content of the document if there is exactly one document, and its content
	 *        is not the one on disk, null otherwise
	 */
	private void scan(IJavaProject project, ProjectState state, List<DocumentDescriptor> docs, String content) {
		Map<DocumentDescriptor, String> contents = new java.util.LinkedHashMap<>();
		Map<DocumentDescriptor, KotlinSyntax.File> syntaxes = new java.util.LinkedHashMap<>();

		for (DocumentDescriptor doc : docs) {
			try {
				String text = content != null && docs.size() == 1 ? content : Files.readString(Paths.get(doc.getFile()), StandardCharsets.UTF_8);
				KotlinSyntax.File syntax = reader.read(fileName(doc.getFile()), text);

				contents.put(doc, text);
				syntaxes.put(doc, syntax);
				state.declarations.put(doc.getDocURI(), syntax);
			}
			catch (IOException | RuntimeException e) {
				log.error("error parsing kotlin file {}", doc.getFile(), e);
			}
		}

		state.resolver.clearCaches();

		SpringIndexerJavaScanResult result = new SpringIndexerJavaScanResult(project, docs.stream().map(DocumentDescriptor::getFile).toArray(String[]::new));
		AnnotationHierarchies hierarchies = new AnnotationHierarchies();

		for (DocumentDescriptor doc : syntaxes.keySet()) {
			try {
				scanFile(project, hierarchies, state.resolver, doc.getDocURI(), doc.getFile(), doc.getLastModified(), contents.get(doc), syntaxes.get(doc), result);
				state.publishedDocs.add(doc.getDocURI());
			}
			catch (RuntimeException e) {
				log.error("error indexing kotlin file {}", doc.getFile(), e);
			}
		}

		result.publishResults(symbolHandler);
	}

	private void scanFile(IJavaProject project, AnnotationHierarchies hierarchies, KotlinTypeResolver resolver, String docURI, String file,
			long lastModified, String content, KotlinSyntax.File syntax, SpringIndexerJavaScanResult result) {

		KotlinDomBuilder.Result built = domBuilder.build(syntax, resolver);
		AnnotationHierarchies.set(built.compilationUnit(), hierarchies);

		TextDocument doc = DocumentUtils.createTempTextDocument(docURI, content);
		SpringIndexerJavaContext context = new SpringIndexerJavaContext(project, built.compilationUnit(), docURI, file, lastModified, doc,
				content, NO_OP_PROBLEM_COLLECTOR, new ArrayList<>(), true, false, result, LombokSettings.DISABLED);

		astScanner.scanAST(context, false, new ReconcilingIndex(), false);
	}

	/** the Kotlin files in the given folders */
	private List<Path> kotlinFiles(Collection<Path> folders) {
		List<Path> files = new ArrayList<>();
		for (Path root : folders) {
			if (Files.isDirectory(root)) {
				try (Stream<Path> walk = Files.walk(root)) {
					walk.filter(path -> path.getFileName().toString().endsWith(".kt")).filter(Files::isRegularFile).forEach(files::add);
				}
				catch (IOException e) {
					log.error("error looking for kotlin files in {}", root, e);
				}
			}
		}
		return files.stream().map(Path::toAbsolutePath).distinct().sorted().toList();
	}

	private Set<Path> kotlinSourceFolders(IJavaProject project) {
		Set<Path> roots = new java.util.LinkedHashSet<>();

		// all source folders of the project, not just the ones with Java content: a Gradle project
		// reports a folder with Kotlin files as one without Java content
		sourceFolders(project).map(File::toPath).forEach(folder -> {
			roots.add(folder);
			if ("java".equals(folder.getFileName().toString()) && folder.getParent() != null) {
				roots.add(folder.getParent().resolve("kotlin"));
			}
		});

		// the usual places, also for projects whose build does not name them as source folders
		if (project.getLocationUri() != null) {
			try {
				Path base = Paths.get(project.getLocationUri());
				roots.add(base.resolve("src").resolve("main").resolve("kotlin"));
				if (scanTestSources.getAsBoolean()) {
					roots.add(base.resolve("src").resolve("test").resolve("kotlin"));
				}
			}
			catch (RuntimeException e) {
				log.debug("cannot determine the location of project {}", project.getElementName(), e);
			}
		}

		return roots;
	}

	/**
	 * The source folders of the modules of the workspace the project depends on: the classpath has
	 * them as source folders that are not the project's own (the modules of the same build for
	 * Maven in the standalone language server, the referenced projects for JDT LS). Like for the
	 * own source folders, a {@code kotlin} folder that sits beside a {@code java} source folder
	 * counts as well, and {@code src/main/kotlin} of the module where its location is known. Not
	 * the test source folders of the modules, and none of the own source folders of the project.
	 */
	private Set<Path> dependencySourceFolders(IJavaProject project, Set<Path> ownFolders) {
		Set<Path> roots = new java.util.LinkedHashSet<>();
		try {
			if (project.getClasspath() != null) {
				for (CPE cpe : project.getClasspath().getClasspathEntries()) {
					if (Classpath.isSource(cpe) && !cpe.isOwn() && !cpe.isTest() && cpe.getPath() != null) {
						Path folder = Paths.get(cpe.getPath()).toAbsolutePath().normalize();
						roots.add(folder);
						if (folder.getFileName() != null && "java".equals(folder.getFileName().toString()) && folder.getParent() != null) {
							roots.add(folder.getParent().resolve("kotlin"));
						}
						if (cpe.getProjectLocation() != null) {
							roots.add(Paths.get(cpe.getProjectLocation()).toAbsolutePath().normalize().resolve("src").resolve("main").resolve("kotlin"));
						}
					}
				}
			}
		}
		catch (Exception e) {
			log.debug("cannot determine the source folders of the modules project {} depends on", project.getElementName(), e);
		}

		Set<Path> own = ownFolders.stream().map(folder -> folder.toAbsolutePath().normalize()).collect(Collectors.toSet());
		roots.removeAll(own);
		return roots;
	}

	private Stream<File> sourceFolders(IJavaProject project) {
		boolean withTests = scanTestSources.getAsBoolean();
		try {
			if (project.getClasspath() != null) {
				return project.getClasspath().getClasspathEntries().stream()
						.filter(Classpath::isProjectSource)
						.filter(cpe -> withTests || !cpe.isTest())
						.map(cpe -> new File(cpe.getPath()));
			}
		}
		catch (Exception e) {
			log.debug("cannot determine the source folders of project {}", project.getElementName(), e);
		}
		return Stream.empty();
	}

	private boolean isInSourceFolders(IJavaProject project, String file) {
		Path path = Paths.get(file).toAbsolutePath();
		return kotlinSourceFolders(project).stream().anyMatch(root -> path.startsWith(root.toAbsolutePath()));
	}

	private static String fileName(String file) {
		return new File(file).getName();
	}

}
