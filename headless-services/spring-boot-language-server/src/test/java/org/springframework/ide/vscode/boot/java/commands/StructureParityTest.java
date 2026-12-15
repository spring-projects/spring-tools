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
package org.springframework.ide.vscode.boot.java.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;

import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.jmolecules.stereotype.catalog.support.AbstractStereotypeCatalog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.ide.vscode.boot.app.SpringSymbolIndex;
import org.springframework.ide.vscode.boot.bootiful.BootLanguageServerTest;
import org.springframework.ide.vscode.boot.bootiful.IndexerTestConf;
import org.springframework.ide.vscode.boot.index.SpringMetamodelIndex;
import org.springframework.ide.vscode.boot.java.stereotypes.JarFixtureBuilder;
import org.springframework.ide.vscode.boot.java.stereotypes.StereotypeCatalogRegistry;
import org.springframework.ide.vscode.boot.java.stereotypes.StereotypeClassElement;
import org.springframework.ide.vscode.boot.java.stereotypes.StereotypeMethodElement;
import org.springframework.ide.vscode.commons.java.IClasspathUtil;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.protocol.java.Classpath;
import org.springframework.ide.vscode.project.harness.BootLanguageServerHarness;
import org.springframework.ide.vscode.project.harness.ProjectsHarness;
import org.springframework.test.context.junit.jupiter.SpringExtension;

/**
 * The parity harness of {@code docs/structure-view-dependencies.md} (5.4): the same fixture
 * project, once indexed from source (the live index) and once compiled and scanned as a JAR, has to
 * produce the same method labels and the same members for every type - the two pipelines are
 * separate implementations of the same rules, and this is what keeps them from drifting apart.
 *
 * <p>Known, accepted divergences are listed per fixture, each with its reason. An entry that no
 * longer diverges fails the test as well, so the list cannot go stale.
 *
 * @author Martin Lippert
 */
@ExtendWith(SpringExtension.class)
@BootLanguageServerTest
@Import(IndexerTestConf.class)
public class StructureParityTest {

	@Autowired private BootLanguageServerHarness harness;
	@Autowired private JavaProjectFinder projectFinder;
	@Autowired private SpringSymbolIndex indexer;
	@Autowired private SpringMetamodelIndex springIndex;
	@Autowired private StereotypeCatalogRegistry catalogRegistry;
	@Autowired private JarDependencySource jarDependencySource;

	@TempDir
	Path tempDir;

	@BeforeEach
	public void setup() throws Exception {
		harness.intialize(null);
	}

	@Test
	void stereotypesSupport() throws Exception {
		assertParity("test-stereotypes-support", Map.of());
	}

	@Test
	void configurationProperties() throws Exception {
		assertParity("test-configuration-properties-indexing", Map.of());
	}

	@Test
	void dataRepositories() throws Exception {
		assertParity("test-spring-data-symbols", Map.of());
	}

	@Test
	void requestMappings() throws Exception {
		Map<String, TypeView> fromJar = assertParity("test-request-mapping-symbols", Map.of());

		// not vacuous: the JAR side did read the mappings, with a class-level and a supertype's path
		assertTrue(routes(fromJar) > 20, "request mappings read from the JAR: " + routes(fromJar));
	}

	@Test
	void feignClients() throws Exception {
		Map<String, TypeView> fromJar = assertParity("test-feign-indexing", Map.of());

		assertTrue(routes(fromJar) > 0, "request mappings read from the JAR: " + routes(fromJar));
	}

	@Test
	void eventListeners() throws Exception {
		Map<String, TypeView> fromJar = assertParity("test-events-indexing", Map.of(
				"com.example.events.demo.CustomApplicationEvent: listeners"
						+ " source=[listener: com.example.events.demo.EventListenerPerAnnotation.handleEvent(ApplicationEvent),"
						+ " listener: com.example.events.demo.EventListenerPerInterface.onApplicationEvent(ApplicationEvent),"
						+ " listener: com.example.events.demo.EventListenerPerInterfaceAndBeanMethod.onApplicationEvent(CustomApplicationEvent)]"
						+ " jar=[listener: com.example.events.demo.EventListenerPerAnnotation.handleEvent(ApplicationEvent),"
						+ " listener: com.example.events.demo.EventListenerPerInterface.onApplicationEvent(ApplicationEvent)]",
				"an ApplicationListener that is no component - one a @Bean method registers - is indexed from source,"
						+ " but not read from a JAR, which reads the children of components only"));

		assertTrue(membersStartingWith(fromJar, "listens on: ") > 0);
		assertTrue(membersStartingWith(fromJar, "publishes: ") > 0);

		// not vacuous: the JAR side's listeners are found below the events they receive, here by a
		// supertype - and, as the divergence above shows, the event classes of the annotation of
		// EventListenerPerAnnotationWithAttributes replace its parameter type on both sides
		assertEquals(List.of("listener: com.example.events.demo.CustomEventListener.handleEvent(CustomEvent)"),
				fromJar.get("com.example.events.demo.SpecializedCustomEvent").listeners());
	}

	/**
	 * A composed listener annotation with event classes, and a listener on a type variable - both
	 * sides have to read the annotation's classes, and resolve the variable to its bound.
	 */
	@Test
	void eventListenerVariants() throws Exception {
		Map<String, TypeView> fromJar = assertParity("test-events-listener-variants", Map.of());

		assertEquals(List.of("listener: com.example.events.variants.OrderListeners.onAnyOrderEvent(OrderEvent)",
				"listener: com.example.events.variants.OrderListeners.onPlaced()"),
				fromJar.get("com.example.events.variants.OrderPlaced").listeners());
	}

	@Test
	void beanMethods() throws Exception {
		Map<String, TypeView> fromJar = assertParity("test-annotation-indexing-beans", Map.of());

		assertTrue(membersStartingWith(fromJar, "@+ '") > 0);
	}

	@Test
	void springAiMethods() throws Exception {
		Map<String, TypeView> fromJar = assertParity("test-spring-ai-indexing", Map.of());

		assertTrue(membersStartingWith(fromJar, "@Tool ") + membersStartingWith(fromJar, "@Mcp") > 0);
	}

	/**
	 * The fixture's registrars are no components, so neither side has members for them - that
	 * registrar components get theirs is JarBytecodeScannersTest's.
	 */
	@Test
	void beanRegistrars() throws Exception {
		assertParity("test-framework-7-indexing", Map.of());
	}

	/**
	 * Compiled with Lombok, so the JAR side sees the constructors Lombok generates - the source
	 * side has to derive the same injection points, and the same annotated constructors, from the
	 * Lombok annotations.
	 */
	@Test
	void lombokConstructors() throws Exception {
		harness.changeConfiguration("{\"boot-java\": {\"lombok\": {\"on\": true}}}");
		Map<String, TypeView> fromJar = assertParity("test-lombok-indexing", Map.of(), true);

		// not vacuous: Lombok-generated constructors do inject the publishers, and the one with
		// @Autowired on it is a method of its own
		assertEquals(6, membersStartingWith(fromJar, "publishes: "));
		assertEquals(List.of("AutowiredConstructorPublisher.AutowiredConstructorPublisher(ApplicationEventPublisher) : void"),
				fromJar.get("com.example.lombok.AutowiredConstructorPublisher").methods());
	}

	private static long membersStartingWith(Map<String, TypeView> views, String prefix) {
		return views.values().stream().flatMap(view -> view.members().stream()).filter(member -> member.startsWith(prefix)).count();
	}

	private static long routes(Map<String, TypeView> views) {
		return views.values().stream().flatMap(view -> view.members().stream()).filter(member -> member.startsWith("@/")).count();
	}

	/**
	 * @param knownDivergences the differences that are accepted, keyed as the failure message
	 *        reports them, with the reason as value
	 * @return the JAR side's views, for a test to check they are not trivially empty
	 */
	private Map<String, TypeView> assertParity(String fixture, Map<String, String> knownDivergences) throws Exception {
		return assertParity(fixture, knownDivergences, false);
	}

	/**
	 * @param annotationProcessing whether to run the annotation processors on the fixture's classpath
	 *        when compiling it for the JAR side
	 */
	private Map<String, TypeView> assertParity(String fixture, Map<String, String> knownDivergences, boolean annotationProcessing) throws Exception {
		File directory = new File(ProjectsHarness.class.getResource("/test-projects/" + fixture + "/").toURI());
		IJavaProject project = projectFinder.find(new TextDocumentIdentifier(directory.toURI().toString())).get();
		indexer.waitOperation().get(30, TimeUnit.SECONDS);

		AbstractStereotypeCatalog catalog = catalogRegistry.getCatalogOf(project);

		IndexStructureElements source = IndexStructureElements.of(project, new CachedSpringMetamodelIndex(springIndex), catalog);
		Map<String, TypeView> fromSource = views(source, source.types());

		JarDependencySource.ScanResult scan = jarDependencySource.scan(project, compileToJar(fixture, directory, project, annotationProcessing));
		JarStructureElements jar = new JarStructureElements(scan.types(), scan.beans(), scan.bindingKeys(), catalog);
		Map<String, TypeView> fromJar = views(jar, scan.types());

		Set<String> divergences = divergences(fromSource, fromJar);

		Set<String> unexpected = new TreeSet<>(divergences);
		unexpected.removeAll(knownDivergences.keySet());

		Set<String> stale = new TreeSet<>(knownDivergences.keySet());
		stale.removeAll(divergences);

		assertEquals(Set.of(), unexpected, fixture + ": source and JAR differ");
		assertEquals(Set.of(), stale, fixture + ": listed as known divergences, but no longer differ");

		return fromJar;
	}

	/**
	 * @param listeners the labels of the event listeners below the type, unabbreviated and ordered -
	 *        as the tree orders them, since they come from all over the index
	 */
	private record TypeView(List<String> methods, List<String> members, List<String> listeners) {
	}

	private static Map<String, TypeView> views(StructureElements elements, List<StereotypeClassElement> types) {
		Map<String, TypeView> result = new LinkedHashMap<>();
		for (StereotypeClassElement type : types) {
			List<String> methods = type.getMethods().stream().map(method -> elements.methodLabel(method, type)).toList();
			List<String> members = elements.membersOf(type).stream().map(StructureMember::label).toList();
			List<String> listeners = elements.listenersOf(type).stream().map(listener -> listener.label(Function.identity())).sorted().toList();
			result.put(type.getType(), new TypeView(methods, members, listeners));
		}
		return result;
	}

	private static Set<String> divergences(Map<String, TypeView> fromSource, Map<String, TypeView> fromJar) {
		Set<String> result = new LinkedHashSet<>();

		Set<String> types = new TreeSet<>(fromSource.keySet());
		types.addAll(fromJar.keySet());

		for (String type : types) {
			TypeView source = fromSource.get(type);
			TypeView jar = fromJar.get(type);

			if (source == null || jar == null) {
				result.add(type + ": only in " + (source == null ? "JAR" : "source"));
				continue;
			}
			if (!source.methods().equals(jar.methods())) {
				result.add(type + ": methods source=" + source.methods() + " jar=" + jar.methods());
			}
			if (!source.members().equals(jar.members())) {
				result.add(type + ": members source=" + source.members() + " jar=" + jar.members());
			}
			if (!source.listeners().equals(jar.listeners())) {
				result.add(type + ": listeners source=" + source.listeners() + " jar=" + jar.listeners());
			}
		}

		return result;
	}

	/**
	 * The fixture's main sources, compiled against the project's own resolved classpath and
	 * packaged as the JAR a dependency on it would be.
	 */
	private File compileToJar(String fixture, File directory, IJavaProject project, boolean annotationProcessing) throws Exception {
		Path sourceRoot = directory.toPath().resolve("src/main/java");
		Map<String, String> sources = new LinkedHashMap<>();
		try (Stream<Path> files = Files.walk(sourceRoot)) {
			for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
				String relative = sourceRoot.relativize(file).toString().replace(File.separatorChar, '/');
				sources.put(relative.substring(0, relative.length() - ".java".length()).replace('/', '.'), Files.readString(file, StandardCharsets.UTF_8));
			}
		}

		List<File> classpath = new ArrayList<>();
		for (Classpath.CPE cpe : project.getClasspath().getClasspathEntries()) {
			if (Classpath.isBinary(cpe) && !cpe.isSystem()) {
				classpath.add(IClasspathUtil.binaryLocation(cpe));
			}
		}

		Path fixtureDir = Files.createDirectories(tempDir.resolve(fixture));
		Path classes = JarFixtureBuilder.compileAll(fixtureDir, sources, classpath, annotationProcessing);
		return JarFixtureBuilder.packageJar(classes, fixtureDir, fixture, sources.keySet(), Map.of());
	}

}
