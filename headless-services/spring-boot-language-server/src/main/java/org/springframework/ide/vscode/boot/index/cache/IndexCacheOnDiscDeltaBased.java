/*******************************************************************************
 * Copyright (c) 2024, 2026 Broadcom
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Broadcom - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.index.cache;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;
import java.lang.reflect.Array;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Collectors;

import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Range;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ide.vscode.boot.java.beans.CachedIndexElement;
import org.springframework.ide.vscode.boot.java.reconcilers.CachedDiagnostic;
import org.springframework.ide.vscode.boot.java.utils.JavaDependencyMultimaps;
import org.springframework.ide.vscode.boot.java.utils.QualifiedTypeName;
import org.springframework.ide.vscode.boot.java.utils.SourceJavaFile;
import org.springframework.ide.vscode.commons.RegisteredSubtypesJsonReader;
import org.springframework.ide.vscode.commons.RegisteredSubtypesJsonWriter;
import org.springframework.ide.vscode.commons.protocol.spring.SpringIndexElement;
import org.springframework.ide.vscode.commons.util.UriUtil;

import com.google.common.collect.ImmutableMultimap;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Multimap;
import com.google.common.collect.MultimapBuilder;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

/**
 * @author Martin Lippert
 */
public class IndexCacheOnDiscDeltaBased implements IndexCache {

	private static final Set<String> STANDARD_ELEMENT_TYPES = Set.of(
			CachedIndexElement.class.getName(),
			CachedDiagnostic.class.getName()
	);

	private final File cacheDirectory;
	private final Map<IndexCacheKey, ConcurrentMap<InternalFileIdentifier, Long>> timestamps;
	private final Map<IndexCacheKey, Integer> compactingCounter;
	private final int compactingCounterBoundary;
	private final Set<String> categoriesToRemoveAllCacheFiles;
	private final Gson gson;

	private static final int DEFAULT_COMPACTING_TRIGGER = 20;
	private static final Set<String> CATEGORIES_TO_REMOVE_ALL_CACHE_FILES = Set.of("symbols");

	private static final Logger log = LoggerFactory.getLogger(IndexCacheOnDiscDeltaBased.class);

	public IndexCacheOnDiscDeltaBased(File cacheDirectory) {
		this(cacheDirectory, CATEGORIES_TO_REMOVE_ALL_CACHE_FILES, STANDARD_ELEMENT_TYPES);
	}

	/**
	 * Constructor for testing that allows specifying which categories should have all cache files removed.
	 */
	public IndexCacheOnDiscDeltaBased(File cacheDirectory, Set<String> categoriesToRemoveAllCacheFiles) {
		this(cacheDirectory, categoriesToRemoveAllCacheFiles, STANDARD_ELEMENT_TYPES);
	}

	/**
	 * Constructor for testing that allows specifying both the categories to remove and the set of
	 * allowed element types for deserialization.
	 */
	public IndexCacheOnDiscDeltaBased(File cacheDirectory, Set<String> categoriesToRemoveAllCacheFiles, Set<String> allowedElementTypes) {
		this.cacheDirectory = cacheDirectory;
		this.categoriesToRemoveAllCacheFiles = categoriesToRemoveAllCacheFiles == null ? Collections.emptySet() : categoriesToRemoveAllCacheFiles;
		this.gson = createGson(allowedElementTypes);

		if (!this.cacheDirectory.exists()) {
			this.cacheDirectory.mkdirs();
		}

		if (!this.cacheDirectory.exists()) {
			log.warn("symbol cache directory does not exist and cannot be created: " + this.cacheDirectory.toString());
		}
		
		this.timestamps = new ConcurrentHashMap<>();
		this.compactingCounter = new ConcurrentHashMap<>();
		this.compactingCounterBoundary = DEFAULT_COMPACTING_TRIGGER;
	}

	@Override
	public <T extends IndexCacheable> void store(IndexCacheKey cacheKey, String[] files, List<T> elements, Multimap<SourceJavaFile, QualifiedTypeName> dependencies, Class<T> type) {
		if (dependencies == null) {
			dependencies = ImmutableMultimap.of();
		}

		SortedMap<String, Long> timestampedFiles = new TreeMap<>();

		timestampedFiles = Arrays.stream(files)
				.filter(file -> new File(file).exists())
				.collect(Collectors.toMap(file -> file, file -> {
					try {
						return Files.getLastModifiedTime(new File(file).toPath()).toMillis();
					} catch (IOException e) {
						throw new RuntimeException(e);
					}
				}, (v1,v2) -> { throw new RuntimeException(String.format("Duplicate key for values %s and %s", v1, v2));}, TreeMap::new));

		IndexCacheStore<T> store = new IndexCacheStore<T>(timestampedFiles, elements, JavaDependencyMultimaps.toSerializationMap(dependencies), type);
		persist(cacheKey, new DeltaSnapshot<T>(store), false);
		
		// update local timestamp cache
		ConcurrentMap<InternalFileIdentifier, Long> timestampMap = timestampedFiles.entrySet().stream()
				.collect(Collectors.toConcurrentMap(e -> InternalFileIdentifier.fromPath(e.getKey()), e -> e.getValue()));
		this.timestamps.put(cacheKey, timestampMap);

		this.compactingCounter.put(cacheKey, 0);
	}

	@SuppressWarnings("unchecked")
	@Override
	public <T extends IndexCacheable> Pair<T[], Multimap<SourceJavaFile, QualifiedTypeName>> retrieve(IndexCacheKey cacheKey, String[] files, Class<T> type) {
		File cacheStore = new File(cacheDirectory, cacheKey.toString() + ".json");
		if (cacheStore.exists()) {

			Pair<IndexCacheStore<T>, Integer> result = retrieveStoreFromIncrementalStorage(cacheKey, type);
			IndexCacheStore<T> store = result.getLeft();

			SortedMap<String, Long> timestampedFiles = Arrays.stream(files)
					.filter(file -> new File(file).exists())
					.collect(Collectors.toMap(file -> file, file -> {
						try {
							return Files.getLastModifiedTime(new File(file).toPath()).toMillis();
						} catch (IOException e) {
							throw new RuntimeException(e);
						}
					},  (v1,v2) -> { throw new RuntimeException(String.format("Duplicate key for values %s and %s", v1, v2));}, TreeMap::new));

			if (isFileMatch(timestampedFiles, store.getTimestampedFiles())) {

				List<T> symbols = store.getSymbols();

				Map<String, Collection<String>> storedDependencies = store.getDependencies();
				Multimap<SourceJavaFile, QualifiedTypeName> dependencies = JavaDependencyMultimaps.fromSerializationMap(storedDependencies);

				// update local timestamp cache
				ConcurrentMap<InternalFileIdentifier, Long> timestampMap = timestampedFiles.entrySet().stream()
						.collect(Collectors.toConcurrentMap(e -> InternalFileIdentifier.fromPath(e.getKey()), e -> e.getValue()));
				this.timestamps.put(cacheKey, timestampMap);
				this.compactingCounter.put(cacheKey, result.getRight());
				compact(cacheKey, type);

				return Pair.of(
						(T[]) symbols.toArray((T[]) Array.newInstance(type, symbols.size())),
						MultimapBuilder.hashKeys().hashSetValues().build(dependencies)
						);
			}
		}
		return null;
	}

	@Override
	public <T extends IndexCacheable> void removeFile(IndexCacheKey cacheKey, String file, Class<T> type) {
		removeFiles(cacheKey, new String[] {file}, type);
	}

	@Override
	public <T extends IndexCacheable> void removeFiles(IndexCacheKey cacheKey, String[] files, Class<T> type) {
		persist(cacheKey, new DeltaDelete<T>(files), true);
		
		// update local timestamp cache
		Map<InternalFileIdentifier, Long> timestampsMap = this.timestamps.get(cacheKey);
		if (timestampsMap != null) {
			for (String file : files) {
				timestampsMap.remove(InternalFileIdentifier.fromPath(file));
			}
		}
		
		this.compactingCounter.merge(cacheKey, 1, Integer::sum);
		compact(cacheKey, type);
	}

	@Override
	public void remove(IndexCacheKey cacheKey) {
		File cacheStore = new File(cacheDirectory, cacheKey.toString() + ".json");
		if (cacheStore.exists()) {
			cacheStore.delete();
		}
		
		// update local timestamp cache
		this.timestamps.remove(cacheKey);
		this.compactingCounter.remove(cacheKey);
	}

	@Override
	public <T extends IndexCacheable> void update(IndexCacheKey cacheKey, String file, long lastModified,
			List<T> generatedSymbols, Set<QualifiedTypeName> dependencies, Class<T> type) {
		if (dependencies == null) {
			dependencies = ImmutableSet.of();
		}

		// creating and storing delta
		SortedMap<String, Long> timestampsDelta = new TreeMap<>();
		timestampsDelta.put(file, lastModified);

		Map<String, Collection<String>> dependenciesDelta = new HashMap<>();
		dependenciesDelta.put(file, ImmutableSet.copyOf(
				dependencies.stream().map(QualifiedTypeName::name).collect(Collectors.toSet())));

		IndexCacheStore<T> deltaStore = new IndexCacheStore<T>(timestampsDelta, generatedSymbols, dependenciesDelta, type);
		persist(cacheKey, new DeltaUpdate<T>(deltaStore), true);
		
		// update local timestamp cache
		Map<InternalFileIdentifier, Long> timestampsMap = this.timestamps.computeIfAbsent(cacheKey, (s) -> new ConcurrentHashMap<>());
		timestampsMap.put(InternalFileIdentifier.fromPath(file), lastModified);
		this.compactingCounter.merge(cacheKey, 1, Integer::sum);
		compact(cacheKey, type);
	}

	@Override
	public <T extends IndexCacheable> void update(IndexCacheKey cacheKey, String[] files, long[] lastModified,
			List<T> generatedSymbols, Multimap<SourceJavaFile, QualifiedTypeName> dependencies, Class<T> type) {
		if (dependencies == null) {
			dependencies = ImmutableMultimap.of();
		}

		// creating and storing delta
		SortedMap<String, Long> timestampsDelta = new TreeMap<>();
		Map<String, Collection<String>> dependenciesDelta = new HashMap<>();

		for (int i = 0; i < files.length; i++) {
			timestampsDelta.put(files[i], lastModified[i]);
			Collection<QualifiedTypeName> depsForFile = dependencies.get(SourceJavaFile.of(files[i]));
			dependenciesDelta.put(files[i], ImmutableSet.copyOf(
					depsForFile.stream().map(QualifiedTypeName::name).collect(Collectors.toSet())));
		}

		IndexCacheStore<T> deltaStore = new IndexCacheStore<T>(timestampsDelta, generatedSymbols, dependenciesDelta, type);
		persist(cacheKey, new DeltaUpdate<T>(deltaStore), true);
		
		// update local timestamp cache
		Map<InternalFileIdentifier, Long> timestampsMap = this.timestamps.computeIfAbsent(cacheKey, (s) -> new ConcurrentHashMap<>());
		for (int i = 0; i < files.length; i++) {
			timestampsMap.put(InternalFileIdentifier.fromPath(files[i]), lastModified[i]);
		}
		this.compactingCounter.merge(cacheKey, 1, Integer::sum);
		compact(cacheKey, type);
	}

	@Override
	public long getModificationTimestamp(IndexCacheKey cacheKey, String file) {
		InternalFileIdentifier fileID = InternalFileIdentifier.fromPath(file);
		
		Map<InternalFileIdentifier, Long> timestampsMap = this.timestamps.get(cacheKey);
		if (timestampsMap != null) {
			Long result = timestampsMap.get(fileID);
			if (result != null) {
				return result;
			}
		}

		return 0;
	}
	
	@Override
	public <T extends IndexCacheable> List<T> retrieveAll(IndexCacheKey cacheKey, Class<T> type) {
		return List.copyOf(retrieveStoreFromIncrementalStorage(cacheKey, type).getLeft().getSymbols());
	}

	public int getCompactingCounterBoundary() {
		return compactingCounterBoundary;
	}

	private boolean isFileMatch(SortedMap<String, Long> files1, SortedMap<String, Long> files2) {
		if (files1.size() != files2.size()) return false;

		for (String file : files1.keySet()) {
			if (!files2.containsKey(file)) return false;
			if (!files1.get(file).equals(files2.get(file))) return false;
		}

		return true;
	}
	
	public <T extends IndexCacheable> void compactNow(IndexCacheKey cacheKey, Class<T> type) {
		log.info("compacting...");

		IndexCacheStore<T> compactedData = retrieveStoreFromIncrementalStorage(cacheKey, type).getLeft();
		persist(cacheKey, new DeltaSnapshot<T>(compactedData), false);
		this.compactingCounter.put(cacheKey, 0);

		deleteOutdatedCacheFiles(cacheKey);
	}

	private <T extends IndexCacheable> void compact(IndexCacheKey cacheKey, Class<T> type) {
		if (this.compactingCounter.get(cacheKey) > this.compactingCounterBoundary) {
			compactNow(cacheKey, type);
		}
	}

	private void deleteOutdatedCacheFiles(IndexCacheKey cacheKey) {
		File[] cacheFiles = this.cacheDirectory.listFiles();
		if (cacheFiles == null) {
			return;
		}

		for (int i = 0; i < cacheFiles.length; i++) {
			String fileName = cacheFiles[i].getName();
			IndexCacheKey key = IndexCacheKey.parse(fileName);

			// Remove all cache files for categories in the removal set
			if (key != null && categoriesToRemoveAllCacheFiles.contains(key.getCategory())) {
				cacheFiles[i].delete();
			}
			else if (key != null && !key.equals(cacheKey)
					&& key.getProject().equals(cacheKey.getProject())
					&& key.getIndexer().equals(cacheKey.getIndexer())
					&& key.getCategory().equals(cacheKey.getCategory())) {
				cacheFiles[i].delete();
			}
			// cleanup old cache files without category information (pre 4.19.1 release)
			else if (key != null && !key.equals(cacheKey)
					&& key.getProject().equals(cacheKey.getProject())
					&& key.getIndexer().equals(cacheKey.getIndexer())
					&& key.getCategory().equals("")) {
				cacheFiles[i].delete();
			}
		}
	}
	
	private <T extends IndexCacheable> void persist(IndexCacheKey cacheKey, DeltaElement<T> delta, boolean append) {
		File cacheFile = new File(cacheDirectory, cacheKey.toString() + ".json");
		long lengthBefore = append ? cacheFile.length() : 0;
		boolean written = false;
		SerializationContext previousContext = SerializationContext.begin();

		try {
			try (Writer writer = new BufferedWriter(new FileWriter(cacheFile, append)))
			{
				// the index elements straight to the stream, not via a JSON tree each
				gson.toJson(new DeltaStorage<T>(delta), DeltaStorage.class, new RegisteredSubtypesJsonWriter(writer));
				
				writer.write("\n");
			}
			written = true;
		}
		catch (Exception e) {
			log.error("cannot write symbol cache", e);
		}
		finally {
			SerializationContext.end(previousContext);

			// after errors, too (like a stack overflow), which are left to the caller
			if (!written) {
				removeIncompleteDelta(cacheFile, lengthBefore);
			}
		}
	}

	/**
	 * Removes what has been written of a delta that couldn't be written completely, so that the deltas before it can still
	 * be read: truncates the cache file to its length before the delta - or deletes it, if the delta has been the first
	 * one, like a snapshot, which must not leave the data of an earlier snapshot behind
	 */
	private void removeIncompleteDelta(File cacheFile, long lengthBefore) {
		if (lengthBefore == 0) {
			try {
				Files.deleteIfExists(cacheFile.toPath());
				return;
			}
			catch (IOException e) {
				log.error("cannot delete incomplete symbol cache, truncating it instead", e);
			}
		}

		try (FileChannel channel = FileChannel.open(cacheFile.toPath(), StandardOpenOption.WRITE)) {
			channel.truncate(lengthBefore);
		}
		catch (IOException e) {
			log.error("cannot remove incomplete delta from symbol cache", e);
		}
	}
	
	private <T extends IndexCacheable> Pair<IndexCacheStore<T>, Integer> retrieveStoreFromIncrementalStorage(IndexCacheKey cacheKey, Class<T> type) {
		IndexCacheStore<T> store = new IndexCacheStore<>(new TreeMap<>(), new ArrayList<T>(), new HashMap<>(), type);
		int deltaCounter = 0;

		File cacheStore = new File(cacheDirectory, cacheKey.toString() + ".json");
		if (cacheStore.exists()) {

			SerializationContext previousContext = SerializationContext.begin();

			// the index elements straight from the stream, not via a JSON tree each
			try (JsonReader reader = new RegisteredSubtypesJsonReader(new BufferedReader(new FileReader(cacheStore)))) {
				reader.setStrictness(Strictness.LENIENT);
				while (reader.peek() != JsonToken.END_DOCUMENT) {
					DeltaStorage<T> delta = gson.fromJson(reader, DeltaStorage.class);
					store = delta.storedElement.apply(store);
					deltaCounter++;
				}
				
			}
			catch (Exception e) {
				log.error("error reading cached symbols", e);
			}
			finally {
				SerializationContext.end(previousContext);
			}
		}
		return Pair.of(store, deltaCounter);
	}



	/**
	 * just keep a md5 hash internally for identifying files to save memory 
	 */
	private static class InternalFileIdentifier {
		
		public static InternalFileIdentifier fromPath(String fileName) {
			byte[] id = DigestUtils.md5(fileName);
			return new InternalFileIdentifier( id);
		}

		private byte[] id;

		private InternalFileIdentifier(byte[] id) {
			this.id = id;
		}

		@Override
		public int hashCode() {
			return Arrays.hashCode(id);
		}

		@Override
		public boolean equals(Object obj) {
			if (this == obj)
				return true;
			if (obj == null)
				return false;
			if (getClass() != obj.getClass())
				return false;
			InternalFileIdentifier other = (InternalFileIdentifier) obj;
			return Arrays.equals(id, other.id);
		}
		
	}
	

	

	/**
	 * internal storage structure
	 */
	private static class IndexCacheStore<T extends IndexCacheable> {

		@SuppressWarnings("unused")
		private final String elementType;

		private final SortedMap<String, Long> timestampedFiles;
		private final List<T> elements;
		private final Map<String, Collection<String>> dependencies;

		public IndexCacheStore(SortedMap<String, Long> timestampedFiles, List<T> elements, Map<String, Collection<String>> dependencies, Class<T> elementType) {
			this.timestampedFiles = timestampedFiles;
			this.elements = elements;
			this.dependencies = dependencies;
			this.elementType = elementType.getName();
		}

		public Map<String, Collection<String>> getDependencies() {
			return dependencies;
		}

		public List<T> getSymbols() {
			return elements;
		}

		public SortedMap<String, Long> getTimestampedFiles() {
			return timestampedFiles;
		}
		
	}
	

	//
	//
	// internal delta-based storage structure: snapshots, updates, and deletions
	//
	//
	
	
	private static record DeltaStorage<T extends IndexCacheable> (DeltaElement<T> storedElement) {}
	
	private static interface DeltaElement<T extends IndexCacheable> {
		public IndexCacheStore<T> apply(IndexCacheStore<T> store);
	}
	
	private static class DeltaSnapshot<T extends IndexCacheable> implements DeltaElement<T> {
		
		private IndexCacheStore<T> store;

		public DeltaSnapshot(IndexCacheStore<T> store) {
			this.store = store;
		}
		
		@Override
		public IndexCacheStore<T> apply(IndexCacheStore<T> store) {
			return this.store;
		}
	}
	
	private static class DeltaDelete<T extends IndexCacheable> implements DeltaElement<T> {
		
		private final String[] files;
		
		public DeltaDelete(String[] files) {
			this.files = files;
		}
		
		@Override
		public IndexCacheStore<T> apply(IndexCacheStore<T> store) {
			SortedMap<String, Long> timestampedFiles = store.getTimestampedFiles();
			Map<String, Collection<String>> changedDeps = store.getDependencies();

			Set<String> docURIs = new HashSet<>();
			
			for (String file : files) {
				String docURI = UriUtil.toUri(new File(file)).toASCIIString();
				docURIs.add(docURI);

				timestampedFiles.remove(file);
				changedDeps.remove(file);
			}
			
			// in one pass - removing the symbols one by one shifts the rest of the list for each of them
			store.getSymbols().removeIf(symbol -> docURIs.contains(symbol.getDocURI()));

			return store;
		}
		
	}
	
	private static class DeltaUpdate<T extends IndexCacheable> implements DeltaElement<T> {

		private IndexCacheStore<T> deltaStore;

		public DeltaUpdate(IndexCacheStore<T> deltaStore) {
			this.deltaStore = deltaStore;
		}
		
		@Override
		public IndexCacheStore<T> apply(IndexCacheStore<T> store) {
			SortedMap<String, Long> deltaTimestamps = deltaStore.getTimestampedFiles();
			if (deltaTimestamps.isEmpty()) {
				return store;
			}
			
			SortedMap<String, Long> storeTimestamps = store.getTimestampedFiles();
			
			Map<String, Collection<String>> deltaDependencies = deltaStore.getDependencies();
			Map<String, Collection<String>> storeDependencies = store.getDependencies();
			
			Set<String> allDocURIs = new HashSet<>();
			
			for (Map.Entry<String, Long> entry : deltaTimestamps.entrySet()) {
				String file = entry.getKey();
				
				// update cache internal map of timestamps per file
				allDocURIs.add(UriUtil.toUri(new File(file)).toASCIIString());
				storeTimestamps.put(file, entry.getValue());

				// update cache internal map of dependencies per file
				Collection<String> updatedDependencies = deltaDependencies.get(file);
				if (updatedDependencies == null || updatedDependencies.isEmpty()) {
					storeDependencies.remove(file);
				} else {
					storeDependencies.put(file, ImmutableSet.copyOf(updatedDependencies));
				}
			}
			
			// update cache internal list of cached symbols: replace the ones of all files of this delta at once
			// (doing this per file of the delta grows with the cube of the number of files in it)
			List<T> storeSymbols = store.getSymbols();
			storeSymbols.removeIf(symbol -> allDocURIs.contains(symbol.getDocURI()));
			storeSymbols.addAll(deltaStore.getSymbols());
			
			return store;
		}
		
	}
	

	//
	//
	// GSON type adapter for the deltas: reads and writes them as a stream, without a JSON tree of a whole delta
	//
	//


	private static final String DELTA_SNAPSHOT = DeltaSnapshot.class.getName();
	private static final String DELTA_UPDATE = DeltaUpdate.class.getName();
	private static final String DELTA_DELETE = DeltaDelete.class.getName();

	static Gson createGson(Set<String> allowedElementTypes) {
		return new GsonBuilder()
				.registerTypeAdapterFactory(new DeltaStorageTypeAdapterFactory(allowedElementTypes))
				.registerTypeAdapterFactory(IndexGsonTypeFactories.springIndexElements())
				.registerTypeAdapterFactory(IndexGsonTypeFactories.pathPrefixPredicates())
				.registerTypeAdapterFactory(IndexGsonTypeFactories.canonicalNameSets())
				.registerTypeAdapterFactory(IndexGsonTypeFactories.sharedNoChildren())
				.registerTypeAdapterFactory(IndexGsonTypeFactories.sharedNoAttributes())
				.registerTypeAdapterFactory(new CachedIndexElementTypeAdapterFactory())
				.registerTypeAdapterFactory(new LocationTypeAdapterFactory())
				.create();
	}

	/**
	 * The state of reading or writing one cache file, for the type adapters of the elements in it. In a thread local,
	 * because some adapters don't read and write the values they contain via the reader and writer of the file, but via
	 * a JSON tree - like the one of lsp4j for the locations of workspace symbols.
	 */
	private static final class SerializationContext {

		private static final ThreadLocal<SerializationContext> CURRENT = new ThreadLocal<>();

		// the URI of a document is in every location in it: one instance of each, the way the indexer creates them
		private final Map<String, String> uris = new HashMap<>();

		// the URI of the document of the cached index element read or written at the moment
		private String document;

		/**
		 * Begins a new context for the current thread, returns the one before it
		 */
		static SerializationContext begin() {
			SerializationContext previous = CURRENT.get();
			CURRENT.set(new SerializationContext());
			return previous;
		}

		static void end(SerializationContext previous) {
			if (previous != null) {
				CURRENT.set(previous);
			}
			else {
				CURRENT.remove();
			}
		}

		static SerializationContext current() {
			return CURRENT.get();
		}

		String canonicalUri(String uri) {
			if (uri == null) {
				return null;
			}
			String canonical = uris.putIfAbsent(uri, uri);
			return canonical != null ? canonical : uri;
		}
	}

	/**
	 * Writes the URI of the document of a cached index element before the element, so that the locations in it don't
	 * need to repeat it:
	 *
	 * <pre>
	 * {"docURI":"file:///...","indexElement":{..."location":{"range":{...}}...}}
	 * </pre>
	 *
	 * Reads the fields in any order, the element via a tree if it comes first (like in the files of earlier versions,
	 * whose locations all have their URI).
	 */
	private static class CachedIndexElementTypeAdapterFactory implements TypeAdapterFactory {

		@SuppressWarnings("unchecked")
		@Override
		public <A> TypeAdapter<A> create(Gson gson, TypeToken<A> type) {
			if (type.getRawType() != CachedIndexElement.class) {
				return null;
			}

			TypeAdapter<SpringIndexElement> indexElementAdapter = gson.getAdapter(SpringIndexElement.class);
			TypeAdapter<JsonElement> jsonElementAdapter = gson.getAdapter(JsonElement.class);

			return (TypeAdapter<A>) new TypeAdapter<CachedIndexElement>() {

				@Override
				public void write(JsonWriter out, CachedIndexElement element) throws IOException {
					if (element == null) {
						out.nullValue();
						return;
					}

					out.beginObject();
					out.name("docURI").value(element.getDocURI());
					out.name("indexElement");
					inDocument(element.getDocURI(), () -> indexElementAdapter.write(out, element.getIndexElement()));
					out.endObject();
				}

				@Override
				public CachedIndexElement read(JsonReader in) throws IOException {
					if (in.peek() == JsonToken.NULL) {
						in.nextNull();
						return null;
					}

					String docURI = null;
					SpringIndexElement indexElement = null;
					JsonElement indexElementBeforeDocURI = null;

					in.beginObject();
					while (in.hasNext()) {
						switch (in.nextName()) {
							case "docURI" -> docURI = readDocURI(in);
							case "indexElement" -> {
								if (docURI != null) {
									String document = docURI;
									indexElement = inDocument(document, () -> indexElementAdapter.read(in));
								}
								else {
									indexElementBeforeDocURI = jsonElementAdapter.read(in);
								}
							}
							default -> in.skipValue();
						}
					}
					in.endObject();

					if (indexElementBeforeDocURI != null) {
						JsonElement tree = indexElementBeforeDocURI;
						indexElement = inDocument(docURI, () -> indexElementAdapter.fromJsonTree(tree));
					}
					return new CachedIndexElement(docURI, indexElement);
				}

				private String readDocURI(JsonReader in) throws IOException {
					if (in.peek() == JsonToken.NULL) {
						in.nextNull();
						return null;
					}
					SerializationContext context = SerializationContext.current();
					return context != null ? context.canonicalUri(in.nextString()) : in.nextString();
				}
			};
		}

		private static <R> R inDocument(String document, IOSupplier<R> action) throws IOException {
			SerializationContext context = SerializationContext.current();
			if (context == null) {
				return action.get();
			}

			String previous = context.document;
			context.document = document;
			try {
				return action.get();
			}
			finally {
				context.document = previous;
			}
		}

		private static void inDocument(String document, IORunnable action) throws IOException {
			inDocument(document, () -> {
				action.run();
				return null;
			});
		}

		@FunctionalInterface
		private interface IOSupplier<R> {
			R get() throws IOException;
		}

		@FunctionalInterface
		private interface IORunnable {
			void run() throws IOException;
		}
	}

	/**
	 * Reads and writes the locations like the reflective type adapter, but without the URI of a location in the document
	 * of the cached index element it belongs to - and with one instance of each URI per cache file read, instead of one
	 * per location. (Gson prefers this adapter of the declared type over the reflective one of the runtime type: fields
	 * of subclasses of {@link Location} would not be written - there are none.)
	 * <p>
	 * A location without URI is read as one in the document of its element. It can't be one whose URI is null: lsp4j
	 * doesn't create those.
	 */
	private static class LocationTypeAdapterFactory implements TypeAdapterFactory {

		@SuppressWarnings("unchecked")
		@Override
		public <A> TypeAdapter<A> create(Gson gson, TypeToken<A> type) {
			if (type.getRawType() != Location.class) {
				return null;
			}

			TypeAdapter<Location> delegate = gson.getDelegateAdapter(this, TypeToken.get(Location.class));
			TypeAdapter<Range> rangeAdapter = gson.getAdapter(Range.class);

			return (TypeAdapter<A>) new TypeAdapter<Location>() {

				@Override
				public void write(JsonWriter out, Location location) throws IOException {
					SerializationContext context = SerializationContext.current();
					// not without range, too: lsp4j couldn't tell the left from the right of an Either<Location, WorkspaceSymbolLocation> anymore
					if (location != null && location.getRange() != null && context != null && context.document != null
							&& context.document.equals(location.getUri())) {
						out.beginObject();
						out.name("range");
						rangeAdapter.write(out, location.getRange());
						out.endObject();
					}
					else {
						delegate.write(out, location);
					}
				}

				@Override
				public Location read(JsonReader in) throws IOException {
					Location location = delegate.read(in);
					SerializationContext context = SerializationContext.current();
					if (location != null && context != null) {
						String uri = location.getUri() != null ? context.canonicalUri(location.getUri()) : context.document;
						if (uri != null) {
							location.setUri(uri);
						}
					}
					return location;
				}
			};
		}
	}

	private static class DeltaStorageTypeAdapterFactory implements TypeAdapterFactory {

		private final Set<String> allowedElementTypes;

		private DeltaStorageTypeAdapterFactory(Set<String> allowedElementTypes) {
			this.allowedElementTypes = allowedElementTypes;
		}

		@SuppressWarnings("unchecked")
		@Override
		public <A> TypeAdapter<A> create(Gson gson, TypeToken<A> type) {
			if (type.getRawType() != DeltaStorage.class) {
				return null;
			}
			return (TypeAdapter<A>) new DeltaStorageTypeAdapter(gson, allowedElementTypes).nullSafe();
		}
	}

	/**
	 * Reads and writes the deltas field by field and leaves the elements, timestamps and dependencies to the adapters of
	 * their types. A snapshot of a large project can be tens of megabytes, which this doesn't turn into a tree first.
	 * Writes the same JSON as the serialization of the fields of the delta classes did before:
	 *
	 * <pre>
	 * {"type":"...$DeltaSnapshot","data":{"store":{"elementType":"...","timestampedFiles":{...},"elements":[...],"dependencies":{...}}}}
	 * {"type":"...$DeltaUpdate","data":{"deltaStore":{...the same...}}}
	 * {"type":"...$DeltaDelete","data":{"files":[...]}}
	 * </pre>
	 *
	 * Reads the fields in any order, but checks the types of the delta and its elements before reading the rest.
	 * <p>
	 * The index elements themselves are polymorphic: their type adapter factory reads and writes them as a stream, too,
	 * with a {@link RegisteredSubtypesJsonReader} and a {@link RegisteredSubtypesJsonWriter} - and via a JSON tree each
	 * with other readers and writers.
	 */
	private static class DeltaStorageTypeAdapter extends TypeAdapter<DeltaStorage<?>> {

		private final Gson gson;
		private final Set<String> allowedElementTypes;

		private final TypeAdapter<JsonElement> jsonElementAdapter;
		private final TypeAdapter<String[]> filesAdapter;
		private final TypeAdapter<SortedMap<String, Long>> timestampsAdapter;
		private final TypeAdapter<List<IndexCacheable>> elementsWriteAdapter;
		private final TypeAdapter<Map<String, Collection<String>>> dependenciesWriteAdapter;
		private final TypeAdapter<HashMap<String, Collection<String>>> dependenciesReadAdapter;

		private DeltaStorageTypeAdapter(Gson gson, Set<String> allowedElementTypes) {
			this.gson = gson;
			this.allowedElementTypes = allowedElementTypes;

			this.jsonElementAdapter = gson.getAdapter(JsonElement.class);
			this.filesAdapter = gson.getAdapter(String[].class);
			this.timestampsAdapter = gson.getAdapter(new TypeToken<SortedMap<String, Long>>() {});

			// the declared types of the fields of the store - the elements get written with the adapters of their runtime types
			this.elementsWriteAdapter = gson.getAdapter(new TypeToken<List<IndexCacheable>>() {});
			this.dependenciesWriteAdapter = gson.getAdapter(new TypeToken<Map<String, Collection<String>>>() {});

			// a mutable map, like the one the store has been read into before
			this.dependenciesReadAdapter = gson.getAdapter(new TypeToken<HashMap<String, Collection<String>>>() {});
		}

		@Override
		public void write(JsonWriter out, DeltaStorage<?> deltaStorage) throws IOException {
			DeltaElement<?> delta = deltaStorage.storedElement();

			out.beginObject();
			out.name("type").value(delta.getClass().getName());
			out.name("data");
			out.beginObject();

			switch (delta) {
				case DeltaSnapshot<?> snapshot -> {
					out.name("store");
					writeStore(out, snapshot.store);
				}
				case DeltaUpdate<?> update -> {
					out.name("deltaStore");
					writeStore(out, update.deltaStore);
				}
				case DeltaDelete<?> delete -> {
					out.name("files");
					filesAdapter.write(out, delete.files);
				}
				default -> throw new IllegalArgumentException("cannot serialize delta of unknown type " + delta.getClass().getName());
			}

			out.endObject();
			out.endObject();
		}

		@SuppressWarnings("unchecked")
		private void writeStore(JsonWriter out, IndexCacheStore<?> store) throws IOException {
			if (store == null) {
				out.nullValue();
				return;
			}

			out.beginObject();
			out.name("elementType").value(store.elementType);
			out.name("timestampedFiles");
			timestampsAdapter.write(out, store.timestampedFiles);
			out.name("elements");
			elementsWriteAdapter.write(out, (List<IndexCacheable>) store.elements);
			out.name("dependencies");
			dependenciesWriteAdapter.write(out, store.dependencies);
			out.endObject();
		}

		@Override
		public DeltaStorage<?> read(JsonReader in) throws IOException {
			String type = null;
			DeltaElement<?> delta = null;
			JsonElement dataBeforeType = null;

			in.beginObject();
			while (in.hasNext()) {
				switch (in.nextName()) {
					case "type" -> type = checkDeltaType(in.nextString());
					case "data" -> {
						if (type != null) {
							delta = readDelta(in, type);
						}
						else {
							dataBeforeType = jsonElementAdapter.read(in);
						}
					}
					default -> in.skipValue();
				}
			}
			in.endObject();

			if (type == null) {
				throw new JsonParseException("cannot parse delta storage: missing type");
			}
			if (dataBeforeType != null) {
				delta = readDelta(dataBeforeType, type);
			}
			if (delta == null) {
				throw new JsonParseException("cannot parse delta storage: missing data");
			}
			return new DeltaStorage<>(delta);
		}

		/**
		 * Reads the data of a delta from the tree it has been buffered in, because it came before the type of the delta
		 */
		private DeltaElement<?> readDelta(JsonElement data, String type) {
			TypeAdapter<DeltaElement<?>> dataAdapter = new TypeAdapter<>() {
				@Override
				public void write(JsonWriter out, DeltaElement<?> value) {
					throw new UnsupportedOperationException();
				}

				@Override
				public DeltaElement<?> read(JsonReader in) throws IOException {
					return readDelta(in, type);
				}
			};
			return dataAdapter.fromJsonTree(data);
		}

		private String checkDeltaType(String type) {
			if (!DELTA_SNAPSHOT.equals(type) && !DELTA_UPDATE.equals(type) && !DELTA_DELETE.equals(type)) {
				throw new JsonParseException("cannot parse delta storage: type '" + type
						+ "' is not in the list of known delta element types");
			}
			return type;
		}

		private DeltaElement<?> readDelta(JsonReader in, String type) throws IOException {
			if (in.peek() == JsonToken.NULL) {
				in.nextNull();
				return null;
			}

			String field = DELTA_DELETE.equals(type) ? "files" : DELTA_SNAPSHOT.equals(type) ? "store" : "deltaStore";
			String[] files = null;
			IndexCacheStore<?> store = null;

			in.beginObject();
			while (in.hasNext()) {
				if (field.equals(in.nextName())) {
					if (DELTA_DELETE.equals(type)) {
						files = filesAdapter.read(in);
					}
					else {
						store = readStore(in);
					}
				}
				else {
					in.skipValue();
				}
			}
			in.endObject();

			if (files == null && store == null) {
				throw new JsonParseException("cannot parse delta storage: missing '" + field + "'");
			}
			return DELTA_DELETE.equals(type) ? new DeltaDelete<>(files) : DELTA_SNAPSHOT.equals(type) ? new DeltaSnapshot<>(store) : new DeltaUpdate<>(store);
		}

		@SuppressWarnings({ "rawtypes", "unchecked" })
		private IndexCacheStore<?> readStore(JsonReader in) throws IOException {
			if (in.peek() == JsonToken.NULL) {
				in.nextNull();
				return null;
			}

			Class<? extends IndexCacheable> elementType = null;
			SortedMap<String, Long> timestampedFiles = null;
			List<?> elements = null;
			JsonElement elementsBeforeType = null;
			Map<String, Collection<String>> dependencies = null;

			in.beginObject();
			while (in.hasNext()) {
				switch (in.nextName()) {
					case "elementType" -> elementType = elementType(in.nextString());
					case "timestampedFiles" -> timestampedFiles = timestampsAdapter.read(in);
					case "elements" -> {
						if (elementType != null) {
							elements = elementsReadAdapter(elementType).read(in);
						}
						else {
							elementsBeforeType = jsonElementAdapter.read(in);
						}
					}
					case "dependencies" -> dependencies = dependenciesReadAdapter.read(in);
					default -> in.skipValue();
				}
			}
			in.endObject();

			if (elementType == null) {
				throw new JsonParseException("cannot parse index cache: missing element type");
			}
			if (elementsBeforeType != null) {
				elements = elementsReadAdapter(elementType).fromJsonTree(elementsBeforeType);
			}

			// written by every version, an incomplete store has to be a broken cache file
			if (timestampedFiles == null || elements == null || dependencies == null) {
				throw new JsonParseException("cannot parse index cache: incomplete store");
			}
			return new IndexCacheStore(timestampedFiles, elements, dependencies, elementType);
		}

		private Class<? extends IndexCacheable> elementType(String className) {
			if (!allowedElementTypes.contains(className)) {
				throw new JsonParseException("cannot parse index cache: element type '" + className
						+ "' is not in the list of known types");
			}

			try {
				return Class.forName(className).asSubclass(IndexCacheable.class);
			} catch (ClassNotFoundException | ClassCastException e) {
				throw new JsonParseException("cannot parse data from index cache with element type: " + className, e);
			}
		}

		@SuppressWarnings("unchecked")
		private TypeAdapter<List<?>> elementsReadAdapter(Class<? extends IndexCacheable> elementType) {
			return (TypeAdapter<List<?>>) gson.getAdapter(TypeToken.getParameterized(List.class, elementType));
		}

	}

}
