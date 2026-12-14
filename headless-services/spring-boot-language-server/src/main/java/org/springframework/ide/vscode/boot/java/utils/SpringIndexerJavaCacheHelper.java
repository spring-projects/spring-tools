/*******************************************************************************
 * Copyright (c) 2026 Broadcom
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Broadcom - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.java.utils;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.ide.vscode.boot.index.cache.IndexCache;
import org.springframework.ide.vscode.boot.index.cache.IndexCacheKey;
import org.springframework.ide.vscode.boot.java.beans.CachedIndexElement;
import org.springframework.ide.vscode.boot.java.lombok.LombokSettings;
import org.springframework.ide.vscode.boot.java.reconcilers.CachedDiagnostic;
import org.springframework.ide.vscode.commons.java.IClasspath;
import org.springframework.ide.vscode.commons.java.IClasspathUtil;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.protocol.java.Classpath;
import org.springframework.ide.vscode.commons.util.UriUtil;

import com.google.common.collect.Multimap;
import com.google.gson.JsonObject;

/**
 * Cache keys, freshness checks, and index/diagnostics {@link IndexCache} operations for {@link SpringIndexerJava}.
 *
 * @author Martin Lippert
 */
public class SpringIndexerJavaCacheHelper {

	public static final String INDEX_KEY = "index";
	public static final String DIAGNOSTICS_KEY = "diagnostics";

	private final IndexCache cache;
	private final String generation;
	private JsonObject validationSeveritySettings;
	private LombokSettings lombokSettings = LombokSettings.DISABLED;
	private volatile boolean excludeGeneratedSources = true;
	private final Map<IJavaProject, Map<String, IndexCacheKey>> cachedKeys = new ConcurrentHashMap<>();

	public SpringIndexerJavaCacheHelper(IndexCache cache, String generation, JsonObject validationSeveritySettings) {
		this.cache = cache;
		this.generation = generation;
		this.validationSeveritySettings = validationSeveritySettings;
	}

	public void setValidationSeveritySettings(JsonObject validationSeveritySettings) {
		this.validationSeveritySettings = validationSeveritySettings;
		this.cachedKeys.clear();
	}

	public LombokSettings getLombokSettings() {
		return lombokSettings;
	}

	public void setLombokSettings(LombokSettings lombokSettings) {
		this.lombokSettings = lombokSettings;
		this.cachedKeys.clear();
	}

	public boolean isExcludeGeneratedSources() {
		return excludeGeneratedSources;
	}

	public void setExcludeGeneratedSources(boolean excludeGeneratedSources) {
		this.excludeGeneratedSources = excludeGeneratedSources;
		this.cachedKeys.clear();
	}

	public IndexCacheKey getCacheKey(IJavaProject project, String elementType) {
		return cachedKeys
				.computeIfAbsent(project, p -> new ConcurrentHashMap<>())
				.computeIfAbsent(elementType, et -> computeCacheKey(project, et));
	}

	private IndexCacheKey computeCacheKey(IJavaProject project, String elementType) {
		IClasspath classpath = project.getClasspath();
		Stream<File> classpathEntries = IClasspathUtil.getBinaryRoots(classpath, cpe -> !Classpath.ENTRY_KIND_SOURCE.equals(cpe.getKind())).stream();

		String classpathIdentifier = classpathEntries
				.filter(file -> file.exists())
				.map(file -> file.getAbsolutePath() + "#" + file.lastModified())
				.collect(Collectors.joining(","));

		return new IndexCacheKey(project.getElementName(), "java", elementType,
				DigestUtils.md5Hex(generation + "-" + validationSeveritySettings.toString() + "-" + classpathIdentifier + "-" + lombokSettings + "-" + excludeGeneratedSources).toUpperCase());
	}

	public boolean isCacheOutdated(IndexCacheKey cacheKey, String docURI, long modifiedTimestamp) {
		long cachedModificationTimestamp = cache.getModificationTimestamp(cacheKey, UriUtil.toFileString(docURI));
		return modifiedTimestamp > cachedModificationTimestamp;
	}

	public boolean isIndexOrDiagnosticsCacheOutdated(IJavaProject project, String docURI, long modifiedTimestamp) {
		return isCacheOutdated(getCacheKey(project, INDEX_KEY), docURI, modifiedTimestamp)
				|| isCacheOutdated(getCacheKey(project, DIAGNOSTICS_KEY), docURI, modifiedTimestamp);
	}

	/**
	 * Keeps documents that are Java sources, in scope, and stale in either the index or diagnostics cache.
	 */
	public DocumentDescriptor[] filterDocumentsNeedingRefresh(IJavaProject project, DocumentDescriptor[] updatedDocs,
			BiPredicate<IJavaProject, String> shouldProcessDocument) {
		return Arrays.stream(updatedDocs)
				.filter(doc -> doc.getDocURI().endsWith(".java"))
				.filter(doc -> shouldProcessDocument.test(project, doc.getDocURI()))
				.filter(doc -> isIndexOrDiagnosticsCacheOutdated(project, doc.getDocURI(), doc.getLastModified()))
				.toArray(DocumentDescriptor[]::new);
	}

	public void removeProjectCaches(IJavaProject project) {
		cache.remove(getCacheKey(project, INDEX_KEY));
		cache.remove(getCacheKey(project, DIAGNOSTICS_KEY));
		cachedKeys.remove(project);
	}

	/**
	 * Removes cached keys for any stale project instances that share the same element name
	 * as the given project but are no longer the current instance. This covers the case where
	 * a classpath change replaces the IJavaProject object without going through removeProjectCaches.
	 */
	public void evictStaleKeys(IJavaProject currentProject) {
		cachedKeys.keySet().removeIf(p ->
				p != currentProject &&
				currentProject.getElementName().equals(p.getElementName()));
	}

	public void removeFilesFromCaches(IJavaProject project, String[] absolutePaths) {
		cache.removeFiles(getCacheKey(project, INDEX_KEY), absolutePaths, CachedIndexElement.class);
		cache.removeFiles(getCacheKey(project, DIAGNOSTICS_KEY), absolutePaths, CachedDiagnostic.class);
	}

	public void updateAfterSingleFileScan(IJavaProject project, String file, long lastModified, SpringIndexerJavaScanResult result,
			Set<QualifiedTypeName> dependencies) {
		cache.update(getCacheKey(project, INDEX_KEY), file, lastModified, result.getGeneratedIndexElements(), dependencies, CachedIndexElement.class);
		cache.update(getCacheKey(project, DIAGNOSTICS_KEY), file, lastModified, result.getGeneratedDiagnostics(), dependencies, CachedDiagnostic.class);
	}

	public void updateAfterBatchScan(IJavaProject project, String[] javaFiles, long[] lastModified, SpringIndexerJavaScanResult result,
			Multimap<SourceJavaFile, QualifiedTypeName> dependencies) {
		cache.update(getCacheKey(project, INDEX_KEY), javaFiles, lastModified, result.getGeneratedIndexElements(), dependencies, CachedIndexElement.class);
		cache.update(getCacheKey(project, DIAGNOSTICS_KEY), javaFiles, lastModified, result.getGeneratedDiagnostics(), dependencies, CachedDiagnostic.class);
	}

	public FullScanRetrieveResult retrieveForFullScan(IJavaProject project, String[] javaFiles) {
		Pair<CachedIndexElement[], Multimap<SourceJavaFile, QualifiedTypeName>> indexElements = cache.retrieve(getCacheKey(project, INDEX_KEY), javaFiles,
				CachedIndexElement.class);
		Pair<CachedDiagnostic[], Multimap<SourceJavaFile, QualifiedTypeName>> diagnostics = cache.retrieve(getCacheKey(project, DIAGNOSTICS_KEY), javaFiles,
				CachedDiagnostic.class);
		return new FullScanRetrieveResult(indexElements, diagnostics);
	}

	public void storeFullScanResults(IJavaProject project, String[] javaFiles, SpringIndexerJavaScanResult result,
			Multimap<SourceJavaFile, QualifiedTypeName> allDependencies) {
		cache.store(getCacheKey(project, INDEX_KEY), javaFiles, result.getGeneratedIndexElements(), allDependencies, CachedIndexElement.class);
		cache.store(getCacheKey(project, DIAGNOSTICS_KEY), javaFiles, result.getGeneratedDiagnostics(), allDependencies, CachedDiagnostic.class);
	}

	public void updateDiagnosticsAfterReconcile(IJavaProject project, String[] javaFiles, long[] modificationTimestamps,
			List<CachedDiagnostic> diagnostics, Multimap<SourceJavaFile, QualifiedTypeName> allDependencies) {
		cache.update(getCacheKey(project, DIAGNOSTICS_KEY), javaFiles, modificationTimestamps, diagnostics, allDependencies, CachedDiagnostic.class);
	}

	/**
	 * Returns all diagnostics currently held in the cache for the given project
	 * without any staleness check. This is suitable for on-demand read access
	 * where best-effort data is acceptable.
	 */
	public List<CachedDiagnostic> getAllCachedDiagnostics(IJavaProject project) {
		return cache.retrieveAll(getCacheKey(project, DIAGNOSTICS_KEY), CachedDiagnostic.class);
	}

	public record FullScanRetrieveResult(
			Pair<CachedIndexElement[], Multimap<SourceJavaFile, QualifiedTypeName>> indexElements,
			Pair<CachedDiagnostic[], Multimap<SourceJavaFile, QualifiedTypeName>> diagnostics) {
	}
}
