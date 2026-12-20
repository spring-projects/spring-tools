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
package org.springframework.ide.vscode.boot.index.cache.test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DiagnosticRelatedInformation;
import org.eclipse.lsp4j.DiagnosticSeverity;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.SymbolTag;
import org.eclipse.lsp4j.WorkspaceSymbol;
import org.eclipse.lsp4j.WorkspaceSymbolLocation;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ide.vscode.boot.index.cache.IndexCacheKey;
import org.springframework.ide.vscode.boot.index.cache.IndexCacheOnDiscDeltaBased;
import org.springframework.ide.vscode.boot.index.cache.IndexCacheable;
import org.springframework.ide.vscode.boot.java.beans.CachedIndexElement;
import org.springframework.ide.vscode.boot.java.reconcilers.CachedDiagnostic;
import org.springframework.ide.vscode.boot.java.requestmapping.RequestMappingIndexElement;
import org.springframework.ide.vscode.boot.java.utils.QualifiedTypeName;
import org.springframework.ide.vscode.boot.java.utils.SourceJavaFile;
import org.springframework.ide.vscode.commons.protocol.spring.AbstractSpringIndexElement;
import org.springframework.ide.vscode.commons.protocol.spring.AnnotationAttributeValue;
import org.springframework.ide.vscode.commons.protocol.spring.AnnotationMetadata;
import org.springframework.ide.vscode.commons.protocol.spring.Bean;
import org.springframework.ide.vscode.commons.protocol.spring.DocumentElement;
import org.springframework.ide.vscode.commons.protocol.spring.InjectionPoint;
import org.springframework.ide.vscode.commons.protocol.spring.ProjectElement;
import org.springframework.ide.vscode.commons.protocol.spring.SimpleSymbolElement;
import org.springframework.ide.vscode.commons.protocol.spring.SpringIndexElement;
import org.springframework.ide.vscode.commons.util.UriUtil;

import com.google.common.collect.ImmutableMultimap;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.TypeAdapter;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;

/**
 * Pins the format of the files of {@link IndexCacheOnDiscDeltaBased}, so that the language server keeps reading the
 * caches it has written before. The expected files in <code>src/test/resources/index-cache-format</code> have
 * <code>${...}</code> placeholders for the file paths and document URIs, which differ by platform:
 * <ul>
 * <li><code>earlier-index-*.json</code> and <code>diagnostics-deltas.json</code>: written by the implementation that
 * serialized every delta via a JSON tree, with the URI of the document in every location</li>
 * <li><code>index-*.json</code>: the same, but with the URI of the document of a cached index element before the
 * element, and not in its locations</li>
 * </ul>
 *
 * @author Martin Lippert
 */
public class IndexCacheOnDiscDeltaBasedFormatTest {

	static final IndexCacheKey INDEX_KEY = new IndexCacheKey("formatProject", "someIndexer", "index", "1");
	static final IndexCacheKey DIAGNOSTICS_KEY = new IndexCacheKey("formatProject", "someIndexer", "diagnostics", "1");

	// files that don't exist: the cache doesn't look at them, other than for the timestamps of the files of a full scan
	static final String FILE_A = new File("/project/src/main/java/com/example/GreetingController.java").getAbsolutePath();
	static final String FILE_B = new File("/project/src/main/java/com/example/GreetingService.java").getAbsolutePath();
	static final String FILE_C = new File("/project/src/main/java/com/example/Removed.java").getAbsolutePath();

	static final String DOC_A = UriUtil.toUri(new File(FILE_A)).toASCIIString();
	static final String DOC_B = UriUtil.toUri(new File(FILE_B)).toASCIIString();
	static final String DOC_C = UriUtil.toUri(new File(FILE_C)).toASCIIString();

	static final Map<String, String> PLACEHOLDERS = Map.of(
			"${DOC_A}", DOC_A, "${DOC_B}", DOC_B, "${DOC_C}", DOC_C,
			"${FILE_A}", jsonEscaped(FILE_A), "${FILE_B}", jsonEscaped(FILE_B), "${FILE_C}", jsonEscaped(FILE_C));

	private static final String CACHED_INDEX_ELEMENT = CachedIndexElement.class.getName();
	private static final String DOCUMENT_ELEMENT = DocumentElement.class.getName();
	private static final String DELTA_SNAPSHOT = IndexCacheOnDiscDeltaBased.class.getName() + "$DeltaSnapshot";

	@TempDir
	Path cacheDir;

	private IndexCacheOnDiscDeltaBased cache;

	@BeforeEach
	void setup() {
		cache = new IndexCacheOnDiscDeltaBased(cacheDir.toFile(), null);
	}

	//
	// the format
	//

	@Test
	void testWritesIndexDeltas() throws Exception {
		writeIndexDeltas(cache);
		assertEquals(expected("index-deltas.json"), cacheFileContent(INDEX_KEY));

		cache.compactNow(INDEX_KEY, CachedIndexElement.class);
		assertEquals(expected("index-snapshot.json"), cacheFileContent(INDEX_KEY));
	}

	@ParameterizedTest
	@ValueSource(strings = {"index-deltas.json", "earlier-index-deltas.json"})
	void testReadsIndexDeltas(String deltas) throws Exception {
		Files.writeString(cacheFile(INDEX_KEY), expected(deltas));

		List<CachedIndexElement> elements = cache.retrieveAll(INDEX_KEY, CachedIndexElement.class);
		assertEquals(List.of(DOC_B, DOC_A), elements.stream().map(CachedIndexElement::getDocURI).toList());

		Bean service = (Bean) elements.get(0).getIndexElement().getChildren().get(0);
		assertEquals("greetingService", service.getName());
		assertTrue(service.isTypeCompatibleWith("com.example.Api"));
		assertFalse(service.isTypeCompatibleWith(Object.class.getName()), "an interface");
		assertEquals(0, service.getInjectionPoints().length);

		// the location of the other symbol and its data are in the snapshot written again below
		DocumentSymbol locatedSymbol = ((SimpleSymbolElement) elements.get(0).getIndexElement().getChildren().get(1)).getDocumentSymbol();
		assertEquals("@+ 'greetingService' (@Service) GreetingService", locatedSymbol.getName());
		assertEquals(SymbolKind.Interface, locatedSymbol.getKind());
		assertEquals(List.of(SymbolTag.Deprecated), locatedSymbol.getTags());
		assertEquals(range(6, 0, 6, 20), locatedSymbol.getRange());

		DocumentSymbol unlocatedSymbol = ((SimpleSymbolElement) elements.get(0).getIndexElement().getChildren().get(2)).getDocumentSymbol();
		assertEquals("@/greeting", unlocatedSymbol.getName());
		assertEquals(new Range(), unlocatedSymbol.getRange());

		DocumentElement document = (DocumentElement) elements.get(1).getIndexElement();
		assertEquals(DOC_A, document.getDocURI());

		Bean controller = (Bean) document.getChildren().get(0);
		assertEquals("greetingController", controller.getName());
		assertEquals("com.example.GreetingController", controller.getType());
		assertEquals(location(DOC_A, 10, 0, 10, 30), controller.getLocation());
		assertEquals("@+ 'greetingController' (@RestController) GreetingController", controller.getSymbolLabel());
		assertTrue(controller.isTypeCompatibleWith("com.example.Base"));
		assertTrue(controller.isTypeCompatibleWith(Object.class.getName()), "a class");
		assertFalse(controller.isConfiguration());

		AnnotationMetadata restController = controller.getAnnotations()[0];
		assertEquals("RestController", restController.getAnnotationName());
		assertEquals("org.springframework.web.bind.annotation.RestController", restController.getAnnotationType());
		assertFalse(restController.isMetaAnnotation());
		AnnotationAttributeValue value = restController.getAttributes().get("value")[0];
		assertEquals("'greeting' <controller> & more: \u00e4 \u20ac", value.getName());
		assertEquals(location(DOC_A, 9, 16, 9, 40), value.getLocation());

		AnnotationMetadata metaAnnotation = controller.getAnnotations()[1];
		assertTrue(metaAnnotation.isMetaAnnotation());
		assertNull(metaAnnotation.getLocation());

		InjectionPoint injectionPoint = controller.getInjectionPoints()[0];
		assertEquals("service", injectionPoint.getName());
		assertEquals("com.example.GreetingService", injectionPoint.getType());
		assertEquals("Autowired", injectionPoint.getAnnotations()[0].getAnnotationName());

		RequestMappingIndexElement mapping = (RequestMappingIndexElement) controller.getChildren().get(0);
		assertEquals("/greeting", mapping.getPath());
		assertArrayEquals(new String[] {"GET", "POST"}, mapping.getHttpMethods());
		assertArrayEquals(new String[0], mapping.getContentTypes());
		assertArrayEquals(new String[] {"application/json"}, mapping.getAcceptTypes());
		assertNull(mapping.getVersion());
		assertEquals("greeting(String)", mapping.getMethodSignature());
		assertEquals("abc123", mapping.getContentHash());

		// everything read, all deltas applied - and written again in the current format
		cache.compactNow(INDEX_KEY, CachedIndexElement.class);
		assertEquals(expected("index-snapshot.json"), cacheFileContent(INDEX_KEY));
	}

	@ParameterizedTest
	@ValueSource(strings = {"index-deltas.json", "earlier-index-deltas.json"})
	void testReadsOneInstanceOfTheUriOfEachDocument(String deltas) throws Exception {
		Files.writeString(cacheFile(INDEX_KEY), expected(deltas));
		List<CachedIndexElement> elements = cache.retrieveAll(INDEX_KEY, CachedIndexElement.class);

		DocumentElement serviceDocument = (DocumentElement) elements.get(0).getIndexElement();
		Bean service = (Bean) serviceDocument.getChildren().get(0);
		String serviceUri = service.getLocation().getUri();
		assertEquals(DOC_B, serviceUri);
		assertSame(serviceUri, elements.get(0).getDocURI());
		assertSame(serviceUri, service.getAnnotations()[0].getLocation().getUri());
		assertSame(serviceUri, service.getAnnotations()[0].getAttributes().get("value")[0].getLocation().getUri());
		// read via a JSON tree by the type adapter of lsp4j
		assertSame(serviceUri, workspaceSymbol((SimpleSymbolElement) serviceDocument.getChildren().get(1)).getLocation().getLeft().getUri());

		Bean controller = (Bean) elements.get(1).getIndexElement().getChildren().get(0);
		String controllerUri = controller.getLocation().getUri();
		assertEquals(DOC_A, controllerUri);
		assertSame(controllerUri, elements.get(1).getDocURI());
		assertSame(controllerUri, controller.getAnnotations()[0].getLocation().getUri());
		assertSame(controllerUri, controller.getAnnotations()[0].getAttributes().get("value")[0].getLocation().getUri());
		assertSame(controllerUri, controller.getInjectionPoints()[0].getLocation().getUri());
		assertSame(controllerUri, controller.getInjectionPoints()[0].getAnnotations()[0].getLocation().getUri());

		// the instances of one read only
		Bean serviceReadAgain = (Bean) cache.retrieveAll(INDEX_KEY, CachedIndexElement.class).get(0).getIndexElement().getChildren().get(0);
		assertEquals(serviceUri, serviceReadAgain.getLocation().getUri());
		assertNotSame(serviceUri, serviceReadAgain.getLocation().getUri());
	}

	@ParameterizedTest
	@ValueSource(strings = {"index-deltas.json", "earlier-index-deltas.json"})
	void testReadsTheSharedEmptyListOfChildren(String deltas) throws Exception {
		Files.writeString(cacheFile(INDEX_KEY), expected(deltas));
		List<CachedIndexElement> elements = cache.retrieveAll(INDEX_KEY, CachedIndexElement.class);

		DocumentElement serviceDocument = (DocumentElement) elements.get(0).getIndexElement();
		Bean service = (Bean) serviceDocument.getChildren().get(0);
		assertSame(AbstractSpringIndexElement.NO_CHILDREN, children(service));
		assertSame(AbstractSpringIndexElement.NO_CHILDREN, children(serviceDocument.getChildren().get(1)));

		Bean controller = (Bean) elements.get(1).getIndexElement().getChildren().get(0);
		RequestMappingIndexElement mapping = (RequestMappingIndexElement) controller.getChildren().get(0);
		assertSame(AbstractSpringIndexElement.NO_CHILDREN, children(mapping));
		assertNotSame(AbstractSpringIndexElement.NO_CHILDREN, children(controller));
		assertNotSame(AbstractSpringIndexElement.NO_CHILDREN, children(serviceDocument));

		// nothing to remove
		mapping.removeChild(service);
		assertSame(AbstractSpringIndexElement.NO_CHILDREN, children(mapping));

		// a child of its own
		service.addChild(new DocumentElement(DOC_C));
		assertEquals(1, service.getChildren().size());
		assertTrue(children(service) instanceof java.util.ArrayList, children(service).getClass().getName());
		assertTrue(AbstractSpringIndexElement.NO_CHILDREN.isEmpty());
		assertSame(AbstractSpringIndexElement.NO_CHILDREN, children(mapping));
	}

	@ParameterizedTest
	@ValueSource(strings = {"index-deltas.json", "earlier-index-deltas.json"})
	void testReadsTheSharedEmptyMapOfAttributes(String deltas) throws Exception {
		Files.writeString(cacheFile(INDEX_KEY), expected(deltas));
		List<CachedIndexElement> elements = cache.retrieveAll(INDEX_KEY, CachedIndexElement.class);

		Bean controller = (Bean) elements.get(1).getIndexElement().getChildren().get(0);
		assertSame(AnnotationMetadata.NO_ATTRIBUTES, controller.getInjectionPoints()[0].getAnnotations()[0].getAttributes());
		assertSame(AnnotationMetadata.NO_ATTRIBUTES, controller.getAnnotations()[1].getAttributes());

		Map<String, AnnotationAttributeValue[]> attributes = controller.getAnnotations()[0].getAttributes();
		assertNotSame(AnnotationMetadata.NO_ATTRIBUTES, attributes);
		assertEquals(Set.of("value"), attributes.keySet());
		assertEquals("'greeting' <controller> & more: ä €", attributes.get("value")[0].getName());

		Bean service = (Bean) elements.get(0).getIndexElement().getChildren().get(0);
		assertEquals("greetingService", service.getAnnotations()[0].getAttributes().get("value")[0].getName());
	}

	@Test
	void testWritesAndReadsAnnotationsWithoutAttributeMap() throws Exception {
		AnnotationMetadata noMap = new AnnotationMetadata("Lazy", "org.springframework.context.annotation.Lazy", false, location(DOC_A, 2, 0, 2, 5), null);
		AnnotationMetadata emptyMap = new AnnotationMetadata("Primary", "org.springframework.context.annotation.Primary", false, location(DOC_A, 3, 0, 3, 8), new LinkedHashMap<>());
		DocumentElement document = new DocumentElement(DOC_A);
		document.addChild(new Bean("lazy", "com.example.Lazy", location(DOC_A, 4, 0, 4, 20), null, Set.of(),
				new AnnotationMetadata[] {noMap, emptyMap}, false, "lazy"));
		cache.store(INDEX_KEY, new String[0], List.of(new CachedIndexElement(DOC_A, document)), null, CachedIndexElement.class);

		assertTrue(Files.readString(cacheFile(INDEX_KEY)).contains("\"attributes\":{}"));

		Bean bean = (Bean) cache.retrieveAll(INDEX_KEY, CachedIndexElement.class).get(0).getIndexElement().getChildren().get(0);
		assertNull(bean.getAnnotations()[0].getAttributes());
		assertSame(AnnotationMetadata.NO_ATTRIBUTES, bean.getAnnotations()[1].getAttributes());
	}

	@Test
	void testReadsProjectsThatGetOtherElementsAfterwards() throws Exception {
		cache.store(INDEX_KEY, new String[0], List.of(new CachedIndexElement(DOC_A, new ProjectElement("formatProject"))), null, CachedIndexElement.class);
		ProjectElement project = (ProjectElement) cache.retrieveAll(INDEX_KEY, CachedIndexElement.class).get(0).getIndexElement();

		Bean other = new Bean("other", "com.example.Other", location(DOC_A, 1, 0, 1, 5), null, Set.of(), new AnnotationMetadata[0], false, "other");
		project.removeChild(other);
		project.addChild(other);
		assertEquals(List.of(other), project.getChildren());
		project.removeChild(other);
		assertEquals(List.of(), project.getChildren());
	}

	private static List<?> children(SpringIndexElement element) throws Exception {
		// the field: the getter wraps it
		java.lang.reflect.Field children = AbstractSpringIndexElement.class.getDeclaredField("children");
		children.setAccessible(true);
		return (List<?>) children.get(element);
	}

	private static WorkspaceSymbol workspaceSymbol(SimpleSymbolElement element) throws Exception {
		// no accessor for it
		java.lang.reflect.Field symbol = SimpleSymbolElement.class.getDeclaredField("symbol");
		symbol.setAccessible(true);
		return (WorkspaceSymbol) symbol.get(element);
	}

	@Test
	void testWritesTheUriOfLocationsInOtherDocuments() throws Exception {
		DocumentElement document = new DocumentElement(DOC_A);
		document.addChild(new Bean("greetingController", "com.example.GreetingController", location(DOC_A, 10, 0, 10, 30),
				new InjectionPoint[] {new InjectionPoint("service", "com.example.GreetingService", location(DOC_B, 6, 0, 6, 20), null)},
				Set.of(), new AnnotationMetadata[0], false, "controller"));
		cache.store(INDEX_KEY, new String[0], List.of(new CachedIndexElement(DOC_A, document)), null, CachedIndexElement.class);

		String content = cacheFileContent(INDEX_KEY);
		assertTrue(content.contains("\"location\":{\"range\":"), content);
		assertTrue(content.contains("\"location\":{\"uri\":\"" + DOC_B + "\",\"range\":"), content);

		Bean bean = (Bean) cache.retrieveAll(INDEX_KEY, CachedIndexElement.class).get(0).getIndexElement().getChildren().get(0);
		assertEquals(location(DOC_A, 10, 0, 10, 30), bean.getLocation());
		assertEquals(location(DOC_B, 6, 0, 6, 20), bean.getInjectionPoints()[0].getLocation());
	}

	@Test
	void testWritesTheUriOfLocationsWithoutRange() throws Exception {
		Location withoutRange = new Location();
		withoutRange.setUri(DOC_A);

		DocumentElement document = new DocumentElement(DOC_A);
		document.addChild(new Bean("greetingController", "com.example.GreetingController", withoutRange, null, Set.of(), new AnnotationMetadata[0], false, "controller"));
		document.addChild(new SimpleSymbolElement(new WorkspaceSymbol("symbol", SymbolKind.Class, Either.forLeft(withoutRange))));
		cache.store(INDEX_KEY, new String[0], List.of(new CachedIndexElement(DOC_A, document)), null, CachedIndexElement.class);

		String content = cacheFileContent(INDEX_KEY);
		assertFalse(content.contains("\"location\":{}"), content);

		// the location of the symbol reads as a workspace symbol location, like it did before
		List<SpringIndexElement> children = cache.retrieveAll(INDEX_KEY, CachedIndexElement.class).get(0).getIndexElement().getChildren();
		assertEquals(2, children.size());
		assertEquals(withoutRange, ((Bean) children.get(0)).getLocation());
		assertEquals(DOC_A, workspaceSymbol((SimpleSymbolElement) children.get(1)).getLocation().getRight().getUri());
	}

	@Test
	void testWritesTheUriOfLocationsOfElementsWithoutDocument() throws Exception {
		DocumentElement document = new DocumentElement(DOC_A);
		document.addChild(new Bean("greetingController", "com.example.GreetingController", location(DOC_A, 10, 0, 10, 30), null, Set.of(),
				new AnnotationMetadata[0], false, "controller"));
		cache.store(INDEX_KEY, new String[0], List.of(new CachedIndexElement(null, document)), null, CachedIndexElement.class);

		String content = cacheFileContent(INDEX_KEY);
		assertTrue(content.contains("\"elements\":[{\"indexElement\":{"), content);
		assertTrue(content.contains("\"location\":{\"uri\":\"" + DOC_A + "\",\"range\":"), content);

		CachedIndexElement element = cache.retrieveAll(INDEX_KEY, CachedIndexElement.class).get(0);
		assertNull(element.getDocURI());
		assertEquals(location(DOC_A, 10, 0, 10, 30), ((Bean) element.getIndexElement().getChildren().get(0)).getLocation());
	}

	@Test
	void testWritesTheUriOfLocationsOutsideOfIndexElements() throws Exception {
		CachedDiagnostic diagnostic = diagnostic(DOC_A, "Don't use field injection");
		diagnostic.getDiagnostic().setRelatedInformation(List.of(new DiagnosticRelatedInformation(location(DOC_A, 3, 0, 3, 10), "here")));
		cache.store(DIAGNOSTICS_KEY, new String[0], List.of(diagnostic), null, CachedDiagnostic.class);

		assertTrue(cacheFileContent(DIAGNOSTICS_KEY).contains("\"location\":{\"uri\":\"" + DOC_A + "\",\"range\":"));
		Diagnostic read = cache.retrieveAll(DIAGNOSTICS_KEY, CachedDiagnostic.class).get(0).getDiagnostic();
		assertEquals(location(DOC_A, 3, 0, 3, 10), read.getRelatedInformation().get(0).getLocation());
	}

	@Test
	void testWritesDiagnosticsDeltasInTheFormatOfEarlierVersions() throws Exception {
		writeDiagnosticsDeltas(cache);
		assertEquals(expected("diagnostics-deltas.json"), cacheFileContent(DIAGNOSTICS_KEY));
	}

	@Test
	void testReadsDiagnosticsDeltasWrittenByEarlierVersions() throws Exception {
		Files.writeString(cacheFile(DIAGNOSTICS_KEY), expected("diagnostics-deltas.json"));

		List<CachedDiagnostic> diagnostics = cache.retrieveAll(DIAGNOSTICS_KEY, CachedDiagnostic.class);
		assertEquals(1, diagnostics.size());

		Diagnostic diagnostic = diagnostics.get(0).getDiagnostic();
		assertEquals(DOC_A, diagnostics.get(0).getDocURI());
		assertEquals("Replace <this> & 'that'", diagnostic.getMessage().getLeft());
		assertEquals(DiagnosticSeverity.Warning, diagnostic.getSeverity());
		assertEquals("spring-boot", diagnostic.getSource());
		assertEquals("JAVA_AUTOWIRED_FIELD", diagnostic.getCode().getLeft());
		assertEquals(range(14, 2, 14, 40), diagnostic.getRange());
	}

	//
	// reading cache files that don't look exactly the way they are written
	//

	@Test
	void testReadsFieldsInAnyOrderAndSkipsUnknownFields() throws Exception {
		String element = "{\"indexElement\":{\"_internal_node_type\":\"" + DOCUMENT_ELEMENT + "\",\"docURI\":\"file:///x/A.java\",\"children\":[]},\"docURI\":\"file:///x/A.java\"}";
		Files.writeString(cacheFile(INDEX_KEY), "{\"unknown\":{\"a\":[1,null]},\"data\":{\"store\":{\"elements\":[" + element + "],\"dependencies\":{},\"more\":true,"
				+ "\"elementType\":\"" + CACHED_INDEX_ELEMENT + "\",\"timestampedFiles\":{}}},\"type\":\"" + DELTA_SNAPSHOT + "\"}\n");

		List<CachedIndexElement> elements = cache.retrieveAll(INDEX_KEY, CachedIndexElement.class);
		assertEquals(1, elements.size());
		assertEquals("file:///x/A.java", elements.get(0).getDocURI());
		assertEquals("file:///x/A.java", ((DocumentElement) elements.get(0).getIndexElement()).getDocURI());
	}

	@Test
	void testReadsIndexElementsWhoseTypeFieldDoesNotComeFirst() throws Exception {
		cache.store(INDEX_KEY, new String[0], List.of(controllerElement(), serviceElement()), null, CachedIndexElement.class);
		String snapshot = cacheFileContent(INDEX_KEY);

		// the type field of the first bean - which has a child of its own - last instead of first, followed by the other elements as written
		String beanType = "\"_internal_node_type\":\"" + Bean.class.getName() + "\",";
		int bean = snapshot.indexOf(beanType);
		int children = snapshot.indexOf(",\"children\":[", bean);
		String moved = snapshot.substring(0, bean) + snapshot.substring(bean + beanType.length(), children + 1)
				+ beanType + snapshot.substring(children + 1);
		assertEquals(snapshot.length(), moved.length());
		assertFalse(moved.equals(snapshot));
		Files.writeString(cacheFile(INDEX_KEY), moved);

		List<CachedIndexElement> elements = cache.retrieveAll(INDEX_KEY, CachedIndexElement.class);
		assertEquals(List.of(DOC_A, DOC_B), elements.stream().map(CachedIndexElement::getDocURI).toList());

		Bean controller = (Bean) elements.get(0).getIndexElement().getChildren().get(0);
		assertEquals("greetingController", controller.getName());
		assertEquals("/greeting", ((RequestMappingIndexElement) controller.getChildren().get(0)).getPath());
		// read via a JSON tree, with the URI of its document
		assertEquals(location(DOC_A, 10, 0, 10, 30), controller.getLocation());
		assertEquals("greetingService", ((Bean) elements.get(1).getIndexElement().getChildren().get(0)).getName());

		// written again with the type field first: the same as before
		cache.compactNow(INDEX_KEY, CachedIndexElement.class);
		assertEquals(snapshot, cacheFileContent(INDEX_KEY));
	}

	@ParameterizedTest
	@ValueSource(strings = {"index-deltas.json", "earlier-index-deltas.json"})
	void testReadsDeltasWithTheirFieldsInReverseOrder(String deltas) throws Exception {
		// the data of every delta before its type, the elements of every store before their type,
		// the index elements before the URIs of their documents
		String reversed = expected(deltas).lines()
				.map(IndexCacheOnDiscDeltaBasedFormatTest::reversed)
				.collect(Collectors.joining("\n", "", "\n"));
		assertTrue(reversed.contains("{\"data\":{\"files\":["), reversed);
		Files.writeString(cacheFile(INDEX_KEY), reversed);

		// the locations with the URI of their document, which comes after them now
		List<CachedIndexElement> elements = cache.retrieveAll(INDEX_KEY, CachedIndexElement.class);
		assertEquals(location(DOC_B, 6, 0, 6, 20), ((Bean) elements.get(0).getIndexElement().getChildren().get(0)).getLocation());
		assertEquals(location(DOC_A, 10, 0, 10, 30), ((Bean) elements.get(1).getIndexElement().getChildren().get(0)).getLocation());

		cache.compactNow(INDEX_KEY, CachedIndexElement.class);
		assertEquals(expected("index-snapshot.json"), cacheFileContent(INDEX_KEY));
	}

	@Test
	void testStopsReadingAtIncompleteDelta() throws Exception {
		writeIndexDeltas(cache);
		List<String> lines = Files.readAllLines(cacheFile(INDEX_KEY));

		Map<String, Consumer<JsonObject>> incompleteDeltas = new LinkedHashMap<>();
		incompleteDeltas.put("no type", delta -> delta.remove("type"));
		incompleteDeltas.put("no data", delta -> delta.remove("data"));
		incompleteDeltas.put("null data", delta -> delta.add("data", JsonNull.INSTANCE));
		incompleteDeltas.put("empty data", delta -> delta.add("data", new JsonObject()));
		incompleteDeltas.put("null store", delta -> delta.getAsJsonObject("data").add("deltaStore", JsonNull.INSTANCE));
		for (String field : List.of("elementType", "timestampedFiles", "elements", "dependencies")) {
			incompleteDeltas.put("no " + field, delta -> delta.getAsJsonObject("data").getAsJsonObject("deltaStore").remove(field));
			incompleteDeltas.put("null " + field, delta -> delta.getAsJsonObject("data").getAsJsonObject("deltaStore").add(field, JsonNull.INSTANCE));
		}

		// the update of file B
		for (Map.Entry<String, Consumer<JsonObject>> incompleteDelta : incompleteDeltas.entrySet()) {
			writeWithIncompleteDelta(lines, 1, incompleteDelta.getValue());

			List<CachedIndexElement> elements = cache.retrieveAll(INDEX_KEY, CachedIndexElement.class);
			assertEquals(List.of(DOC_A, DOC_B), elements.stream().map(CachedIndexElement::getDocURI).toList(), incompleteDelta.getKey());
			assertNotNull(cache.retrieve(INDEX_KEY, new String[0], CachedIndexElement.class), incompleteDelta.getKey());
		}

		// the removal of file C
		writeWithIncompleteDelta(lines, 4, delta -> delta.getAsJsonObject("data").remove("files"));
		assertEquals(List.of(DOC_B, DOC_A, DOC_C), cache.retrieveAll(INDEX_KEY, CachedIndexElement.class).stream().map(CachedIndexElement::getDocURI).toList());

		writeWithIncompleteDelta(lines, 4, delta -> delta.getAsJsonObject("data").add("files", JsonNull.INSTANCE));
		assertEquals(List.of(DOC_B, DOC_A, DOC_C), cache.retrieveAll(INDEX_KEY, CachedIndexElement.class).stream().map(CachedIndexElement::getDocURI).toList());

		// the snapshot
		writeWithIncompleteDelta(lines, 0, delta -> delta.getAsJsonObject("data").getAsJsonObject("store").remove("elements"));
		assertEquals(List.of(), cache.retrieveAll(INDEX_KEY, CachedIndexElement.class));
		assertEquals(0, cache.retrieve(INDEX_KEY, new String[0], CachedIndexElement.class).getLeft().length);
	}

	private void writeWithIncompleteDelta(List<String> lines, int index, Consumer<JsonObject> makeIncomplete) throws IOException {
		JsonObject delta = JsonParser.parseString(lines.get(index)).getAsJsonObject();
		makeIncomplete.accept(delta);

		List<String> changedLines = new ArrayList<>(lines);
		changedLines.set(index, delta.toString());
		Files.writeString(cacheFile(INDEX_KEY), String.join("\n", changedLines) + "\n");
	}

	@Test
	void testDoesNotInitializeClassesNamedAsTypesThatAreNotKnown() throws Exception {
		writeIndexDeltas(cache);
		cache.compactNow(INDEX_KEY, CachedIndexElement.class);
		String snapshot = cacheFileContent(INDEX_KEY).strip();

		String neverLoaded = NeverLoaded.class.getName();
		String asDeltaType = snapshot.replace("\"type\":\"" + DELTA_SNAPSHOT + "\"", "\"type\":\"" + neverLoaded + "\"");
		String asElementType = snapshot.replace("\"elementType\":\"" + CACHED_INDEX_ELEMENT + "\"", "\"elementType\":\"" + neverLoaded + "\"");
		assertTrue(asDeltaType.contains(neverLoaded) && asElementType.contains(neverLoaded));

		for (String delta : List.of(asDeltaType, reversed(asDeltaType), asElementType, reversed(asElementType))) {
			Files.writeString(cacheFile(INDEX_KEY), delta + "\n");
			assertEquals(List.of(), cache.retrieveAll(INDEX_KEY, CachedIndexElement.class));
		}
		assertFalse(NEVER_LOADED_INITIALIZED.get());
	}

	static final AtomicBoolean NEVER_LOADED_INITIALIZED = new AtomicBoolean();

	/**
	 * An index cacheable element, but neither a delta nor in the list of the allowed element types
	 */
	static class NeverLoaded implements IndexCacheable {

		static {
			NEVER_LOADED_INITIALIZED.set(true);
		}

		@Override
		public String getDocURI() {
			return null;
		}
	}

	@Test
	void testStopsReadingAtDeltaOfUnknownType() throws Exception {
		writeIndexDeltas(cache);
		List<String> lines = Files.readAllLines(cacheFile(INDEX_KEY));

		// the snapshot, a delta of a type that isn't one of the known delta types, all other deltas
		Files.writeString(cacheFile(INDEX_KEY), lines.get(0) + "\n{\"type\":\"java.util.ArrayList\",\"data\":[]}\n" + String.join("\n", lines.subList(1, lines.size())) + "\n");

		List<CachedIndexElement> elements = cache.retrieveAll(INDEX_KEY, CachedIndexElement.class);
		assertEquals(List.of(DOC_A, DOC_B), elements.stream().map(CachedIndexElement::getDocURI).toList(), "only the elements of the snapshot");
	}

	@Test
	void testDoesNotReadElementsOfUnknownType() throws Exception {
		writeIndexDeltas(cache);
		cache.compactNow(INDEX_KEY, CachedIndexElement.class);
		String snapshot = cacheFileContent(INDEX_KEY);
		assertTrue(snapshot.contains("\"elementType\":\"" + CACHED_INDEX_ELEMENT + "\""));

		Files.writeString(cacheFile(INDEX_KEY), snapshot.replace("\"elementType\":\"" + CACHED_INDEX_ELEMENT + "\"", "\"elementType\":\"java.lang.String\""));
		assertEquals(List.of(), cache.retrieveAll(INDEX_KEY, CachedIndexElement.class));
	}

	//
	// deltas that can't be written
	//

	@Test
	void testDeltaThatCannotBeWrittenLeavesTheCacheFileAsItIs() throws Exception {
		writeIndexDeltas(cache);
		String before = cacheFileContent(INDEX_KEY);

		DocumentElement document = new DocumentElement(DOC_A);
		document.addChild(new UnregisteredElement());
		cache.update(INDEX_KEY, FILE_A, 5000L, List.of(new CachedIndexElement(DOC_A, document)), null, CachedIndexElement.class);

		assertEquals(before, cacheFileContent(INDEX_KEY), "no partial delta appended");
		assertEquals(List.of(DOC_B, DOC_A), cache.retrieveAll(INDEX_KEY, CachedIndexElement.class).stream().map(CachedIndexElement::getDocURI).toList());
	}

	@Test
	void testDeltaThatFailsWithAnErrorLeavesTheCacheFileAsItIs() throws Exception {
		writeIndexDeltas(cache);
		String before = cacheFileContent(INDEX_KEY);

		List<CachedIndexElement> elements = List.of(controllerElement(), new FailingElement(DOC_C));
		assertThrows(SimulatedError.class, () -> cache.update(INDEX_KEY, new String[] {FILE_A, FILE_C}, new long[] {5000L, 5000L}, elements, null, CachedIndexElement.class));
		assertEquals(before, cacheFileContent(INDEX_KEY), "no partial delta appended");

		// the next delta can be read
		cache.update(INDEX_KEY, FILE_C, 6000L, List.of(removedElement()), null, CachedIndexElement.class);
		assertEquals(List.of(DOC_B, DOC_A, DOC_C), cache.retrieveAll(INDEX_KEY, CachedIndexElement.class).stream().map(CachedIndexElement::getDocURI).toList());
	}

	/**
	 * Fails with an error, not an exception, after it has begun to write the element
	 */
	@JsonAdapter(FailingElementAdapter.class)
	static class FailingElement extends CachedIndexElement {

		FailingElement(String docURI) {
			super(docURI, new DocumentElement(docURI));
		}
	}

	static class FailingElementAdapter extends TypeAdapter<FailingElement> {

		@Override
		public void write(JsonWriter out, FailingElement value) throws IOException {
			out.beginObject();
			out.name("docURI").value(value.getDocURI());
			throw new SimulatedError();
		}

		@Override
		public FailingElement read(JsonReader in) {
			throw new UnsupportedOperationException();
		}
	}

	static class SimulatedError extends Error {
		private static final long serialVersionUID = 1L;
	}

	@Test
	void testSnapshotThatCannotBeWrittenInvalidatesTheCacheFile() throws Exception {
		writeIndexDeltas(cache);

		DocumentElement document = new DocumentElement(DOC_A);
		document.addChild(new UnregisteredElement());
		cache.store(INDEX_KEY, new String[0], List.of(new CachedIndexElement(DOC_A, document)), null, CachedIndexElement.class);

		// the cache must not keep the data of an earlier scan instead
		assertFalse(Files.exists(cacheFile(INDEX_KEY)));
		assertEquals(List.of(), cache.retrieveAll(INDEX_KEY, CachedIndexElement.class));
		assertNull(cache.retrieve(INDEX_KEY, new String[0], CachedIndexElement.class));
	}

	@Test
	void testSnapshotThatCannotBeWrittenEmptiesTheCacheFileThatCannotBeDeleted() throws Exception {
		writeIndexDeltas(cache);

		DocumentElement document = new DocumentElement(DOC_A);
		document.addChild(new UnregisteredElement());

		// the files in the directory can't be deleted anymore, but still be written
		File directory = cacheDir.toFile();
		try {
			assumeTrue(directory.setWritable(false, false) && !Files.isWritable(cacheDir), "a directory that is not writable");
			cache.store(INDEX_KEY, new String[0], List.of(new CachedIndexElement(DOC_A, document)), null, CachedIndexElement.class);
		}
		finally {
			directory.setWritable(true, false);
		}

		assertEquals("", cacheFileContent(INDEX_KEY));
		assertEquals(List.of(), cache.retrieveAll(INDEX_KEY, CachedIndexElement.class));
	}

	@Test
	void testFirstDeltaThatCannotBeWrittenLeavesNoCacheFile() throws Exception {
		DocumentElement document = new DocumentElement(DOC_A);
		document.addChild(new UnregisteredElement());
		cache.update(INDEX_KEY, FILE_A, 5000L, List.of(new CachedIndexElement(DOC_A, document)), null, CachedIndexElement.class);

		assertFalse(Files.exists(cacheFile(INDEX_KEY)));
	}

	/**
	 * Not registered with the type adapter factory for index elements, can't be written to the cache
	 */
	static class UnregisteredElement extends AbstractSpringIndexElement {
	}

	//
	// the deltas the expected files were written from
	//

	static void writeIndexDeltas(IndexCacheOnDiscDeltaBased cache) {
		// only file A has dependencies, and every delta has one file only: the dependencies are a hash map with the paths
		// of the files as keys, whose order would differ between platforms (e.g. with the drive letter on Windows)
		cache.store(INDEX_KEY, new String[0], List.of(controllerElement(), serviceElement()),
				ImmutableMultimap.of(SourceJavaFile.of(FILE_A), QualifiedTypeName.of("com.example.GreetingService")), CachedIndexElement.class);

		cache.update(INDEX_KEY, FILE_B, 1766236800000L, List.of(serviceElement()), Set.of(), CachedIndexElement.class);

		cache.update(INDEX_KEY, new String[] {FILE_A}, new long[] {2000L}, List.of(controllerElement()),
				ImmutableMultimap.of(SourceJavaFile.of(FILE_A), QualifiedTypeName.of("com.example.GreetingService"),
						SourceJavaFile.of(FILE_A), QualifiedTypeName.of("com.example.Base")), CachedIndexElement.class);

		cache.update(INDEX_KEY, FILE_C, 3000L, List.of(removedElement()), null, CachedIndexElement.class);

		cache.removeFiles(INDEX_KEY, new String[] {FILE_C}, CachedIndexElement.class);
	}

	static void writeDiagnosticsDeltas(IndexCacheOnDiscDeltaBased cache) {
		cache.store(DIAGNOSTICS_KEY, new String[0], List.of(diagnostic(DOC_A, "Don't use field injection")), null, CachedDiagnostic.class);
		cache.update(DIAGNOSTICS_KEY, new String[] {FILE_A}, new long[] {4000L}, List.of(diagnostic(DOC_A, "Replace <this> & 'that'")), null, CachedDiagnostic.class);
	}

	static CachedIndexElement controllerElement() {
		AnnotationMetadata autowired = new AnnotationMetadata("Autowired", "org.springframework.beans.factory.annotation.Autowired", false,
				location(DOC_A, 13, 2, 13, 12), Map.of());
		InjectionPoint injectionPoint = new InjectionPoint("service", "com.example.GreetingService", location(DOC_A, 14, 2, 14, 40),
				new AnnotationMetadata[] {autowired});

		AnnotationMetadata restController = new AnnotationMetadata("RestController", "org.springframework.web.bind.annotation.RestController", false,
				location(DOC_A, 9, 0, 9, 15),
				Map.of("value", new AnnotationAttributeValue[] {new AnnotationAttributeValue("'greeting' <controller> & more: \u00e4 \u20ac", location(DOC_A, 9, 16, 9, 40))}));
		AnnotationMetadata metaAnnotation = new AnnotationMetadata("Controller", "org.springframework.stereotype.Controller", true, null, Map.of());

		Bean bean = new Bean("greetingController", "com.example.GreetingController", location(DOC_A, 10, 0, 10, 30),
				new InjectionPoint[] {injectionPoint}, Set.of(Object.class.getName(), "com.example.Base"),
				new AnnotationMetadata[] {restController, metaAnnotation}, false, "@+ 'greetingController' (@RestController) GreetingController");

		bean.addChild(new RequestMappingIndexElement("/greeting", new String[] {"GET", "POST"}, new String[0], new String[] {"application/json"}, null,
				range(20, 2, 20, 30), "@/greeting -- GET POST", "greeting(String)", "abc123"));

		DocumentElement document = new DocumentElement(DOC_A);
		document.addChild(bean);
		return new CachedIndexElement(DOC_A, document);
	}

	static CachedIndexElement serviceElement() {
		AnnotationMetadata service = new AnnotationMetadata("Service", "org.springframework.stereotype.Service", false, location(DOC_B, 5, 0, 5, 8),
				Map.of("value", new AnnotationAttributeValue[] {new AnnotationAttributeValue("greetingService", location(DOC_B, 5, 9, 5, 26))}));

		Bean bean = new Bean("greetingService", "com.example.GreetingService", location(DOC_B, 6, 0, 6, 20), null, Set.of("com.example.Api"),
				new AnnotationMetadata[] {service}, false, "@+ 'greetingService' (@Service) GreetingService");

		// workspace symbols: their location and data have type adapters of their own
		WorkspaceSymbol locatedSymbol = new WorkspaceSymbol("@+ 'greetingService' (@Service) GreetingService", SymbolKind.Interface,
				Either.forLeft(location(DOC_B, 6, 0, 6, 20)), "com.example");
		locatedSymbol.setTags(List.of(SymbolTag.Deprecated));

		JsonObject data = new JsonObject();
		data.addProperty("_internal_node_type", "not the type of an index element");
		data.add("none", JsonNull.INSTANCE);
		data.addProperty("html", "<b> & 'b'");
		WorkspaceSymbol unlocatedSymbol = new WorkspaceSymbol("@/greeting", SymbolKind.Method, Either.forRight(new WorkspaceSymbolLocation(DOC_B)));
		unlocatedSymbol.setData(data);

		DocumentElement document = new DocumentElement(DOC_B);
		document.addChild(bean);
		document.addChild(new SimpleSymbolElement(locatedSymbol));
		document.addChild(new SimpleSymbolElement(unlocatedSymbol));
		return new CachedIndexElement(DOC_B, document);
	}

	static CachedIndexElement removedElement() {
		return new CachedIndexElement(DOC_C, new DocumentElement(DOC_C));
	}

	static CachedDiagnostic diagnostic(String docURI, String message) {
		return new CachedDiagnostic(docURI, new Diagnostic(range(14, 2, 14, 40), message, DiagnosticSeverity.Warning, "spring-boot", "JAVA_AUTOWIRED_FIELD"));
	}

	static Location location(String docURI, int startLine, int startCharacter, int endLine, int endCharacter) {
		return new Location(docURI, range(startLine, startCharacter, endLine, endCharacter));
	}

	static Range range(int startLine, int startCharacter, int endLine, int endCharacter) {
		return new Range(new Position(startLine, startCharacter), new Position(endLine, endCharacter));
	}

	/**
	 * The delta with the fields of its envelope, its data, its store and the cached elements in it in reverse order
	 */
	private static String reversed(String deltaLine) {
		JsonObject delta = reversed(JsonParser.parseString(deltaLine).getAsJsonObject());

		JsonObject data = reversed(delta.getAsJsonObject("data"));
		for (String store : List.of("store", "deltaStore")) {
			if (data.get(store) instanceof JsonObject storeObject) {
				JsonObject reversedStore = reversed(storeObject);
				JsonArray elements = new JsonArray();
				reversedStore.getAsJsonArray("elements").forEach(element -> elements.add(reversed(element.getAsJsonObject())));
				reversedStore.add("elements", elements);
				data.add(store, reversedStore);
			}
		}
		delta.add("data", data);
		return delta.toString();
	}

	private static JsonObject reversed(JsonObject object) {
		List<Map.Entry<String, JsonElement>> fields = new ArrayList<>(object.entrySet());
		Collections.reverse(fields);

		JsonObject reversed = new JsonObject();
		fields.forEach(field -> reversed.add(field.getKey(), field.getValue()));
		return reversed;
	}

	//
	// files
	//

	private Path cacheFile(IndexCacheKey key) {
		return cacheDir.resolve(key.toString() + ".json");
	}

	private String cacheFileContent(IndexCacheKey key) throws IOException {
		return Files.readString(cacheFile(key));
	}

	private static String expected(String name) throws IOException {
		try (InputStream in = IndexCacheOnDiscDeltaBasedFormatTest.class.getResourceAsStream("/index-cache-format/" + name)) {
			// line breaks as the cache writes them, whatever git checked out
			String content = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
			for (Map.Entry<String, String> placeholder : PLACEHOLDERS.entrySet()) {
				content = content.replace(placeholder.getKey(), placeholder.getValue());
			}
			return content;
		}
	}

	private static String jsonEscaped(String path) {
		return path.replace("\\", "\\\\");
	}

}
