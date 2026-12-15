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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;
import java.util.function.Function;

import org.jmolecules.stereotype.tooling.LabelProvider;
import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.java.commands.JsonNodeHandler.Node;
import org.springframework.ide.vscode.boot.java.stereotypes.StereotypeClassElement;
import org.springframework.ide.vscode.boot.java.stereotypes.StereotypeMethodElement;
import org.springframework.ide.vscode.boot.java.stereotypes.StereotypePackageElement;
import org.springframework.ide.vscode.commons.java.IJavaProject;

/**
 * The event listener nodes {@link JsonNodeHandler} puts below a type (GH-2110).
 *
 * @author Martin Lippert
 */
public class JsonNodeHandlerListenerNodesTest {

	private final StereotypeClassElement type = new StereotypeClassElement("com.example.Created", null, Set.of(), Set.of(), null);

	/**
	 * Overloads read from a JAR - {@code on(a.Created)} and {@code on(b.Created)}, both listening on a
	 * supertype of the tree's type - share a label, and have neither a location nor a binding key to
	 * tell them apart by.
	 */
	@Test
	void listenersWithNothingToTellThemApartByStillGetIdsOfTheirOwn() {
		List<Node> listeners = listenerNodesOf(
				new StructureEventListener("com.example.Bean", "on", "a.Created", null, null),
				new StructureEventListener("com.example.Bean", "on", "b.Created", null, null));

		assertEquals(List.of("listener: com.example.Bean.on(Created)", "listener: com.example.Bean.on(Created)"),
				listeners.stream().map(node -> node.getAttribute(JsonNodeHandler.TEXT)).toList());
		assertEquals(2, listeners.stream().map(node -> node.getAttribute(JsonNodeHandler.NODE_ID)).distinct().count());
	}

	@Test
	void listenersAreOrderedByLabel() {
		List<Node> listeners = listenerNodesOf(
				new StructureEventListener("com.example.Zoo", "on", "com.example.Created", null, null),
				new StructureEventListener("com.example.Audit", "record", "com.example.Created", null, null));

		assertEquals(List.of("listener: com.example.Audit.record(Created)", "listener: com.example.Zoo.on(Created)"),
				listeners.stream().map(node -> node.getAttribute(JsonNodeHandler.TEXT)).toList());
	}

	@SuppressWarnings("unchecked")
	private List<Node> listenerNodesOf(StructureEventListener... listeners) {
		StructureElements elements = mock(StructureElements.class);
		when(elements.membersOf(type)).thenReturn(List.of());
		when(elements.listenersOf(type)).thenReturn(List.of(listeners));

		LabelProvider<Object, StereotypePackageElement, StereotypeClassElement, StereotypeMethodElement, Object> labels = mock(LabelProvider.class);
		when(labels.getTypeLabel(type)).thenReturn("Created");

		// no location URI: no binding key reference can be built for an element read from a JAR
		IJavaProject project = mock(IJavaProject.class);
		when(project.getElementName()).thenReturn("project");

		JsonNodeHandler<Object, Object> handler = new JsonNodeHandler<>(labels, (node, custom) -> {}, elements, null, null, null, project,
				Function.identity());
		handler.handleType(type, null);

		Node typeNode = handler.getRoot().getChildren().get(0);
		return typeNode.getChildren().stream()
				.filter(child -> JsonNodeHandler.KIND_LISTENER.equals(child.getAttribute(JsonNodeHandler.KIND)))
				.toList();
	}

}
