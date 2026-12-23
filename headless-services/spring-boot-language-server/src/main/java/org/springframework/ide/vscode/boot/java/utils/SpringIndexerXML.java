/*******************************************************************************
 * Copyright (c) 2019, 2026 Pivotal, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Pivotal, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.java.utils;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.io.FileUtils;
import org.eclipse.lemminx.dom.DOMDocument;
import org.eclipse.lemminx.dom.DOMNode;
import org.eclipse.lemminx.dom.DOMParser;
import org.eclipse.lsp4j.DocumentSymbol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ide.vscode.boot.index.SpringIndexToSymbolsConverter;
import org.springframework.ide.vscode.boot.index.cache.IndexCache;
import org.springframework.ide.vscode.boot.index.cache.IndexCacheKey;
import org.springframework.ide.vscode.boot.java.beans.CachedIndexElement;
import org.springframework.ide.vscode.commons.java.IClasspath;
import org.springframework.ide.vscode.commons.java.IClasspathUtil;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.protocol.spring.SpringIndexElement;
import org.springframework.ide.vscode.commons.util.UriUtil;
import org.springframework.ide.vscode.commons.util.text.TextDocument;

/**
 * @author Martin Lippert
 */
public class SpringIndexerXML implements SpringIndexer {

	private static final Logger log = LoggerFactory.getLogger(SpringIndexerJava.class);
	
	// whenever the implementation of the indexer changes in a way that the stored data in the cache is no longer valid,
	// we need to change the generation - this will result in a re-indexing due to no up-to-date cache data being found
	private static final String GENERATION = "GEN-13";

	private static final String INDEX_KEY = "index";

	private final SymbolHandler symbolHandler;
	private final Map<String, SpringIndexerXMLNamespaceHandler> namespaceHandler;
	private final IndexCache cache;
	private final JavaProjectFinder projectFinder;
	
	private final Supplier<ExcludedSourcePaths> excludedSourcePaths;

	private String[] scanFolders = new String[0];

	public SpringIndexerXML(SymbolHandler handler, Map<String, SpringIndexerXMLNamespaceHandler> namespaceHandler,
			IndexCache cache, JavaProjectFinder projectFinder, Supplier<ExcludedSourcePaths> excludedSourcePaths) {
		this.excludedSourcePaths = excludedSourcePaths;
		this.symbolHandler = handler;
		this.namespaceHandler = namespaceHandler;
		this.cache = cache;
		this.projectFinder = projectFinder;
	}

	public boolean updateScanFolders(String[] scanFoldes) {
		if (!Arrays.equals(this.scanFolders, scanFoldes)) {
			clearIndex();
			this.scanFolders = scanFoldes;
			populateIndex();
			return true;
		}
		return false;
	}

	@Override
	public String[] getFileWatchPatterns() {
		String[] patterns = new String[scanFolders.length * 2];
		for (int i = 0; i < scanFolders.length; i+=2) {
			StringBuilder sb = new StringBuilder();
			sb.append("**/");
			sb.append(scanFolders[i]);
			sb.append('/');
			StringBuilder pattern1 = new StringBuilder(sb);
			pattern1.append("*.xml");
			patterns[i] = pattern1.toString();
			
			StringBuilder pattern2 = new StringBuilder(sb);
			pattern2.append("**/");
			pattern2.append("*.xml");
			patterns[i + 1] = pattern2.toString();
		}
		return patterns;
	}

	@Override
	public boolean isInterestedIn(String resource) {
		return resource.endsWith(".xml");
	}

	@Override
	public void initializeProject(IJavaProject project, boolean clean) throws Exception {
		long startTime = System.currentTimeMillis();
		String[] files = this.getFiles(project);

		log.info("scan xml files for symbols for project: " + project.getElementName() + " - no. of files: " + files.length);

		IndexCacheKey indexCacheKey = getCacheKey(project, INDEX_KEY);

		CachedIndexElement[] indexElements = this.cache.retrieveSymbols(indexCacheKey, files, CachedIndexElement.class);

		if (indexElements == null || clean) {
			List<CachedIndexElement> generatedIndexElements = new ArrayList<CachedIndexElement>();

			for (String file : files) {
				scanFile(project, file, generatedIndexElements);
			}

			this.cache.store(indexCacheKey, files, generatedIndexElements, null, CachedIndexElement.class);

			indexElements = (CachedIndexElement[]) generatedIndexElements.toArray(new CachedIndexElement[generatedIndexElements.size()]);
		}
		else {
			log.info("scan xml files used cached data: " + project.getElementName() + " - no. of cached symbols retrieved: " + indexElements.length);
		}

		if (indexElements != null) {
			Map<String, List<SpringIndexElement>> allIndexElements = Arrays.stream(indexElements).filter(cachedIndexElement -> cachedIndexElement.getIndexElement() != null).collect(Collectors.groupingBy(CachedIndexElement::getDocURI, Collectors.mapping(CachedIndexElement::getIndexElement, Collectors.toList())));
			symbolHandler.addSymbols(project, allIndexElements, null);
		}

		long endTime = System.currentTimeMillis();

		log.info("scan xml files for symbols for project: " + project.getElementName() + " took ms: " + (endTime - startTime) + " Symbols Found: " + indexElements.length);
	}

	@Override
	public void removeProject(IJavaProject project) throws Exception {
		IndexCacheKey indexCacheKey = getCacheKey(project, INDEX_KEY);
		this.cache.remove(indexCacheKey);
	}

	@Override
	public void updateFile(IJavaProject project, DocumentDescriptor updatedDoc, String content) throws Exception {

		this.symbolHandler.removeSymbols(project, updatedDoc.getDocURI());

		List<CachedIndexElement> generatedIndexElements = new ArrayList<CachedIndexElement>();

		String docURI = updatedDoc.getDocURI();

		scanFile(project, content, docURI, updatedDoc.getLastModified(), generatedIndexElements);

		IndexCacheKey indexCacheKey = getCacheKey(project, INDEX_KEY);

		String file = new File(new URI(docURI)).getAbsolutePath();
		this.cache.update(indexCacheKey, file, updatedDoc.getLastModified(), generatedIndexElements, null, CachedIndexElement.class);

		List<SpringIndexElement> indexElements = generatedIndexElements.stream().filter(cachedBean -> cachedBean.getIndexElement() != null).map(cachedBean -> cachedBean.getIndexElement()).toList();
		symbolHandler.addSymbols(project, docURI, indexElements, null);
	}

	@Override
	public void updateFiles(IJavaProject project, DocumentDescriptor[] updatedDocs) throws Exception {

		for (DocumentDescriptor updatedDoc : updatedDocs) {
			String docURI = updatedDoc.getDocURI();
			
			this.symbolHandler.removeSymbols(project, docURI);

			Path path = new File(new URI(docURI)).toPath();
			String content = new String(Files.readAllBytes(path));

			List<CachedIndexElement> generatedIndexElements = new ArrayList<CachedIndexElement>();
			scanFile(project, content, docURI, updatedDoc.getLastModified(), generatedIndexElements);
	
			IndexCacheKey indexCacheKey = getCacheKey(project, INDEX_KEY);

			String file = new File(new URI(docURI)).getAbsolutePath();
			this.cache.update(indexCacheKey, file, updatedDoc.getLastModified(), generatedIndexElements, null, CachedIndexElement.class);
			
			List<SpringIndexElement> indexElements = generatedIndexElements.stream().filter(cachedBean -> cachedBean.getIndexElement() != null).map(cachedBean -> cachedBean.getIndexElement()).toList();
			symbolHandler.addSymbols(project, docURI, indexElements, null);
		}
	}

	@Override
	public void removeFiles(IJavaProject project, String[] docURIs) throws Exception {
		String[] files = Arrays.stream(docURIs).map(docURI -> {
			try {
				return new File(new URI(docURI)).getAbsolutePath();
			} catch (URISyntaxException e) {
				throw new RuntimeException(e);
			}
		}).toArray(String[]::new);

		IndexCacheKey indexCacheKey = getCacheKey(project, INDEX_KEY);
		this.cache.removeFiles(indexCacheKey, files, CachedIndexElement.class);
	}
	
	@Override
	public List<DocumentSymbol> computeDocumentSymbols(IJavaProject project, String docURI, String content) throws Exception {
		if (content != null) {
	        List<CachedIndexElement> generatedIndexElements = new ArrayList<>();

	        scanFile(project, content, docURI, 0, generatedIndexElements);
	        
	        return SpringIndexToSymbolsConverter.createDocumentSymbols(generatedIndexElements.stream().map(cachedIndexElement -> cachedIndexElement.getIndexElement()).toList());
		}

		return Collections.emptyList();
	}

	private void scanFile(IJavaProject project, String fileName, List<CachedIndexElement> generatedIndexElements) {
		log.debug("starting to parse XML file for Spring symbol indexing: {}", fileName);

		try {
			File file = new File(fileName);
			long lastModified = file.lastModified();

			String docURI = UriUtil.toUri(file).toASCIIString();
			String fileContent = FileUtils.readFileToString(file, Charset.defaultCharset());

	        scanFile(project, fileContent, docURI, lastModified, generatedIndexElements);
		}
		catch (Exception e) {
			log.error("error parsing XML file: ", e);
		}
	}

	private void scanFile(IJavaProject project, String fileContent, String docURI, long lastModified,
			List<CachedIndexElement> generatedIndexElements) throws Exception {
		DOMParser parser = DOMParser.getInstance();
		DOMDocument document = parser.parse(fileContent, "", null);

		TextDocument doc = DocumentUtils.createTempTextDocument(docURI, fileContent);
		scanNode(document, project, docURI, lastModified, doc, fileContent, generatedIndexElements);
	}

	private void scanNode(DOMNode node, IJavaProject project, String docURI, long lastModified, TextDocument doc, String content,
			List<CachedIndexElement> generatedIndexElements) throws Exception {

		String namespaceURI = node.getNamespaceURI();

		if (namespaceURI != null && this.namespaceHandler.containsKey(namespaceURI)) {
			SpringIndexerXMLNamespaceHandler namespaceHandler = this.namespaceHandler.get(namespaceURI);

			namespaceHandler.processNode(node, project, docURI, lastModified, doc, generatedIndexElements);
		}


//		if ("http://www.springframework.org/schema/beans".equals(namespaceURI)) {
//			List<DOMAttr> attributeNodes = node.getAttributeNodes();
//			if (attributeNodes != null) {
//				for (DOMAttr attribute : attributeNodes) {
//				}
//			}
//		}

		List<DOMNode> children = node.getChildren();
		for (DOMNode child : children) {
			scanNode(child, project, docURI, lastModified, doc, content, generatedIndexElements);
		}

	}

	private String[] getFiles(IJavaProject project) throws Exception {
		long start = System.currentTimeMillis();
		Path projectPath = new File(project.getLocationUri()).toPath().normalize();
		ExcludedSourcePaths excluded = excludedSourcePaths.get();
		String[] xmlFiles = Arrays.stream(scanFolders)
			.map(folder -> projectPath.resolve(folder).normalize())
			.filter(folder -> isContainedIn(projectPath, folder))
			.filter(Files::isDirectory)
			.flatMap(folder -> {
				try {
					return Files.walk(folder);
				} catch (IOException e) {
					log.error("error scanning folder for xml files: " + folder, e);
					return Stream.empty();
				}
			})
			.filter(file -> file.getFileName().toString().endsWith(".xml"))
			.filter(Files::isRegularFile)
			.filter(file -> !excluded.matches(project, file))
			.map(file -> file.toString())
			.toArray(String[]::new);
		
		log.info("Found {} XML files to scan in {}ms", xmlFiles.length, System.currentTimeMillis() - start);
		return xmlFiles;
	}

	private boolean isContainedIn(Path projectPath, Path resolvedFolder) {
		if (resolvedFolder.startsWith(projectPath)) {
			return true;
		}
		log.warn("ignoring XML scan folder outside of the project root: {}", resolvedFolder);
		return false;
	}

	private IndexCacheKey getCacheKey(IJavaProject project, String elementType) {
		IClasspath classpath = project.getClasspath();
		Stream<File> classpathEntries = IClasspathUtil.getAllBinaryRoots(classpath).stream();

		String classpathIdentifier = classpathEntries
				.filter(file -> file.exists())
				.map(file -> file.getAbsolutePath() + "#" + file.lastModified())
				.collect(Collectors.joining(","));

		return new IndexCacheKey(project.getElementName(), "xml", elementType, DigestUtils.md5Hex(GENERATION + "-" + classpathIdentifier).toUpperCase());
	}
	
	private void clearIndex() {
		for (IJavaProject project : projectFinder.all()) {
			try {
				String[] files = getFiles(project);
				
				if (files.length > 0) {
					String[] docURIs = new String[files.length];
					for (int i = 0; i < files.length; i++) {

						String docURI = UriUtil.toUri(new File(files[i])).toASCIIString();
						symbolHandler.removeSymbols(project, docURI);
						docURIs[i] = docURI;
					}
					
					removeFiles(project, docURIs);
				}
			} catch (Exception e) {
				log.error("{}", e);
			}
		}
	}
	
	private void populateIndex() {
		for (IJavaProject project : projectFinder.all()) {
			try {
				initializeProject(project, true);
			} catch (Exception e) {
				log.error("{}", e);
			}
		}
	}

}
