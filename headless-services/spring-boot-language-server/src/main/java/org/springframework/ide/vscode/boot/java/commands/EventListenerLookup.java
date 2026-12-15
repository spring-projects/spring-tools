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

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.springframework.ide.vscode.boot.java.events.EventListenerIndexElement;
import org.springframework.ide.vscode.boot.java.stereotypes.StereotypeClassElement;

/**
 * Finds the event listeners among a given set that receive the events of a type: those listening
 * on the type itself or on one of its supertypes - Spring hands an event to every listener whose
 * event type it is assignable to. What {@link StructureElements#listenersOf} answers with, for the
 * live index and for a JAR alike.
 *
 * <p>Type names are compared without type arguments and with nested types separated by a dot: the
 * tree's types have binary names ({@code Order$Completed}), their supertypes and the listeners'
 * event types JDT-style qualified ones ({@code Order.Completed}, {@code Foo<Bar>}).
 *
 * @author Martin Lippert
 */
final class EventListenerLookup {

	/**
	 * Every event is an {@code Object}, so a listener on it receives them all - shown below each of
	 * the tree's types, it would say nothing about any of them.
	 */
	private static final String OBJECT = Object.class.getName();

	private final Map<String, List<StructureEventListener>> listenersByEventType;

	/**
	 * @param listeners the index elements of the listeners to look up
	 * @param toListener what to show for a listener's index element - its location or binding key
	 *        is up to where the element came from
	 */
	EventListenerLookup(Collection<EventListenerIndexElement> listeners, Function<EventListenerIndexElement, StructureEventListener> toListener) {
		this.listenersByEventType = new HashMap<>();

		for (EventListenerIndexElement element : listeners) {
			StructureEventListener listener = null;

			for (String eventType : element.getListenedEventTypes()) {
				String name = eventType == null ? "" : normalized(eventType);
				if (!name.isEmpty() && !OBJECT.equals(name)) {
					if (listener == null) {
						listener = toListener.apply(element);
					}
					listenersByEventType.computeIfAbsent(name, n -> new ArrayList<>()).add(listener);
				}
			}
		}
	}

	/**
	 * The listeners receiving the events of the given type - each of them once, even if it listens
	 * on the type and on a supertype of it.
	 */
	List<StructureEventListener> listenersOf(StereotypeClassElement type) {
		if (listenersByEventType.isEmpty()) {
			return List.of();
		}

		Set<StructureEventListener> result = new LinkedHashSet<>();
		addListenersOf(type.getType(), result);

		Set<String> supertypes = type.getSupertypes();
		if (supertypes != null) {
			supertypes.forEach(supertype -> addListenersOf(supertype, result));
		}

		return List.copyOf(result);
	}

	private void addListenersOf(String typeName, Set<StructureEventListener> result) {
		if (typeName == null) {
			return;
		}
		List<StructureEventListener> listeners = listenersByEventType.get(normalized(typeName));
		if (listeners != null) {
			result.addAll(listeners);
		}
	}

	private static String normalized(String typeName) {
		return erasure(typeName).replace('$', '.');
	}

	/**
	 * The type name without any of its type arguments - also those of an enclosing type:
	 * {@code com.example.Envelope.Opened} for {@code com.example.Envelope<java.lang.String>.Opened}.
	 */
	static String erasure(String typeName) {
		if (typeName.indexOf('<') < 0) {
			return typeName;
		}

		StringBuilder result = new StringBuilder(typeName.length());
		int depth = 0;
		for (int i = 0; i < typeName.length(); i++) {
			char c = typeName.charAt(i);
			if (c == '<') {
				depth++;
			}
			else if (c == '>') {
				depth = Math.max(0, depth - 1);
			}
			else if (depth == 0) {
				result.append(c);
			}
		}
		return result.toString();
	}

}
