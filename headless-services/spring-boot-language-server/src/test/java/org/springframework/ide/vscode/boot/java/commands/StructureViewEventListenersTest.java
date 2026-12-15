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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.ide.vscode.boot.java.commands.StructureTreeTestFixture.findNode;
import static org.springframework.ide.vscode.boot.java.commands.StructureTreeTestFixture.findNodeEndingWith;

import java.io.File;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.eclipse.lsp4j.ExecuteCommandParams;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.ide.vscode.boot.app.SpringSymbolIndex;
import org.springframework.ide.vscode.boot.bootiful.BootLanguageServerTest;
import org.springframework.ide.vscode.boot.bootiful.IndexerTestConf;
import org.springframework.ide.vscode.boot.java.commands.JsonNodeHandler.Node;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.project.harness.BootLanguageServerHarness;
import org.springframework.ide.vscode.project.harness.ProjectsHarness;
import org.springframework.test.context.junit.jupiter.SpringExtension;

/**
 * GH-2110: the event listeners receiving the events of a type are shown below the type, each as a
 * node that navigates to the listener method - for any type some listener listens to, directly or
 * on one of its supertypes.
 *
 * @author Martin Lippert
 */
@ExtendWith(SpringExtension.class)
@BootLanguageServerTest
@Import(IndexerTestConf.class)
public class StructureViewEventListenersTest {

	@Autowired private BootLanguageServerHarness harness;
	@Autowired private JavaProjectFinder projectFinder;
	@Autowired private SpringSymbolIndex indexer;

	private IJavaProject project;
	private StructureTreeTestFixture tree;

	@BeforeEach
	public void setup() throws Exception {
		harness.intialize(null);

		File directory = new File(ProjectsHarness.class.getResource("/test-projects/test-events-indexing/").toURI());
		project = projectFinder.find(new TextDocumentIdentifier(directory.toURI().toString())).get();
		tree = new StructureTreeTestFixture(harness, indexer, directory);

		indexer.waitOperation().get(15, TimeUnit.SECONDS);
	}

	@Test
	void listenerOfAPlainEventClassIsShownBelowItAndNavigatesToTheListenerMethod() throws Exception {
		Node event = findNodeEndingWith(tree.structureTrees(), JsonNodeHandler.KIND_TYPE, ".CustomEvent");

		Node listener = findNode(event, JsonNodeHandler.KIND_LISTENER, "CustomEventListener");

		// the declaring type labelled as the tree labels types: abbreviated against the root package
		assertEquals("listener: c.e.e.d.CustomEventListener.handleEvent(CustomEvent)", listener.getAttribute(JsonNodeHandler.TEXT));
		assertEquals("callhierarchy-incoming", listener.getAttribute(JsonNodeHandler.ICON));

		Location location = (Location) listener.getAttribute(JsonNodeHandler.LOCATION);
		assertTrue(location.getUri().endsWith("/CustomEventListener.java"), location.getUri());
		assertEquals(9, location.getRange().getStart().getLine());
	}

	@Test
	void listenerOnASupertypeIsShownBelowTheSubtypeToo() throws Exception {
		Node event = findNodeEndingWith(tree.structureTrees(), JsonNodeHandler.KIND_TYPE, ".SpecializedCustomEvent");

		assertEquals(List.of("listener: c.e.e.d.CustomEventListener.handleEvent(CustomEvent)"), listenerLabels(event));
	}

	/**
	 * Listeners by annotation and by interface - one of them no component, but registered by a
	 * {@code @Bean} method - on the event itself and on its supertype {@code ApplicationEvent},
	 * ordered by label. Not {@code EventListenerPerAnnotationWithAttributes}: the event classes of
	 * its annotation narrow its {@code ApplicationEvent} parameter down to {@code ApplicationReadyEvent}.
	 */
	@Test
	void listenersOfAnApplicationEventSubclass() throws Exception {
		Node event = findNodeEndingWith(tree.structureTrees(), JsonNodeHandler.KIND_TYPE, ".CustomApplicationEvent");

		assertEquals(List.of(
				"listener: c.e.e.d.EventListenerPerAnnotation.handleEvent(ApplicationEvent)",
				"listener: c.e.e.d.EventListenerPerInterface.onApplicationEvent(ApplicationEvent)",
				"listener: c.e.e.d.EventListenerPerInterfaceAndBeanMethod.onApplicationEvent(CustomApplicationEvent)"),
				listenerLabels(event));
	}

	@Test
	void typesNoListenerListensToHaveNoListenerNodes() throws Exception {
		Node publisher = findNodeEndingWith(tree.structureTrees(), JsonNodeHandler.KIND_TYPE, ".CustomEventPublisher");

		assertEquals(List.of(), listenerLabels(publisher));
	}

	/**
	 * A listener is diffed as a member of its own type - below the event, it would only show the
	 * same change again, and a baseline captured before listeners were shown there would make every
	 * one of them look added.
	 */
	@Test
	void listenerNodesAreNotHighlightedAsChanges() throws Exception {
		captureBaseline();

		tree.edit("src/main/java/com/example/events/demo/CustomEventListener.java",
				"System.out.println(event);",
				"System.out.println(\"changed: \" + event);");

		List<Node> trees = tree.structureTrees();

		Node listenerClass = findNodeEndingWith(trees, JsonNodeHandler.KIND_TYPE, ".CustomEventListener");
		assertEquals("modified", findNode(listenerClass, JsonNodeHandler.KIND_MEMBER, "listens on").getAttribute(JsonNodeHandler.CHANGE));

		Node event = findNodeEndingWith(trees, JsonNodeHandler.KIND_TYPE, ".CustomEvent");
		assertNull(event.getAttribute(JsonNodeHandler.CHANGE));
		assertNull(findNode(event, JsonNodeHandler.KIND_LISTENER, "CustomEventListener").getAttribute(JsonNodeHandler.CHANGE));
	}

	/**
	 * A listener annotation meta-annotated with {@code @EventListener} lists its event classes just
	 * the same - and the value of {@code @Order} beside it is none; a type variable parameter
	 * receives the events of its bound.
	 */
	@Test
	void listenersOfAComposedAnnotationAndOnATypeVariable() throws Exception {
		File variants = new File(ProjectsHarness.class.getResource("/test-projects/test-events-listener-variants/").toURI());
		projectFinder.find(new TextDocumentIdentifier(variants.toURI().toString())).get();
		indexer.waitOperation().get(15, TimeUnit.SECONDS);

		List<Node> trees = tree.structureTrees();

		assertEquals(List.of(
				"listener: c.e.e.v.OrderListeners.onAnyOrderEvent(OrderEvent)",
				"listener: c.e.e.v.OrderListeners.onPlaced()"),
				listenerLabels(findNodeEndingWith(trees, JsonNodeHandler.KIND_TYPE, ".OrderPlaced")));

		// onPlaced lists OrderPlaced only, not its supertype
		assertEquals(List.of("listener: c.e.e.v.OrderListeners.onAnyOrderEvent(OrderEvent)"),
				listenerLabels(findNodeEndingWith(trees, JsonNodeHandler.KIND_TYPE, ".OrderEvent")));
	}

	private static List<String> listenerLabels(Node type) {
		return type.getChildren().stream()
				.filter(child -> JsonNodeHandler.KIND_LISTENER.equals(child.getAttribute(JsonNodeHandler.KIND)))
				.map(child -> (String) child.getAttribute(JsonNodeHandler.TEXT))
				.toList();
	}

	private void captureBaseline() throws Exception {
		harness.getServer().getWorkspaceService().executeCommand(
				new ExecuteCommandParams("sts/spring-boot/structure/captureBaseline", List.of(project.getElementName()))).get();
	}

}
