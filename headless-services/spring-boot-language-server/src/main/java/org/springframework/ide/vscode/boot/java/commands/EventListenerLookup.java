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
 * live index and for a JAR alike, and what the code lenses above an event type show.
 *
 * <p>A listener on {@code PayloadApplicationEvent<T>} receives the objects published as events that
 * are no {@code ApplicationEvent}, which Spring wraps into a {@code PayloadApplicationEvent} - so it
 * counts as a listener of {@code T}: of exactly {@code T}, since Spring matches type arguments
 * exactly, or for {@code ? extends T} of {@code T} and its subtypes.
 *
 * <p>Type names are compared without type arguments and with nested types separated by a dot: the
 * tree's types have binary names ({@code Order$Completed}), their supertypes and the listeners'
 * event types JDT-style qualified ones ({@code Order.Completed}, {@code Foo<Bar>}).
 *
 * @author Martin Lippert
 */
public final class EventListenerLookup {

	/**
	 * Every event is an {@code Object}, so a listener on it receives them all - shown below each of
	 * the tree's types, it would say nothing about any of them.
	 */
	private static final String OBJECT = Object.class.getName();

	private static final String PAYLOAD_APPLICATION_EVENT = "org.springframework.context.PayloadApplicationEvent";

	/**
	 * The listeners receiving the events of a type and of its subtypes, by the type's name.
	 */
	private final Map<String, List<StructureEventListener>> listenersByEventType;

	/**
	 * The listeners receiving the events of exactly a type, but not of its subtypes, by the type's
	 * name - those on the payload events of the type.
	 */
	private final Map<String, List<StructureEventListener>> listenersByExactEventType;

	/**
	 * @param listeners the index elements of the listeners to look up
	 * @param toListener what to show for a listener's index element - its location or binding key
	 *        is up to where the element came from
	 */
	public EventListenerLookup(Collection<EventListenerIndexElement> listeners, Function<EventListenerIndexElement, StructureEventListener> toListener) {
		this.listenersByEventType = new HashMap<>();
		this.listenersByExactEventType = new HashMap<>();

		for (EventListenerIndexElement element : listeners) {
			StructureEventListener listener = toListener.apply(element);

			for (String eventType : element.getListenedEventTypes()) {
				if (eventType != null) {
					add(listenersByEventType, eventType, listener);

					PayloadType payload = PayloadType.of(eventType);
					if (payload != null) {
						add(payload.exact() ? listenersByExactEventType : listenersByEventType, payload.typeName(), listener);
					}
				}
			}
		}
	}

	private static void add(Map<String, List<StructureEventListener>> listenersByType, String typeName, StructureEventListener listener) {
		String name = normalized(typeName);
		if (!name.isEmpty() && !OBJECT.equals(name)) {
			listenersByType.computeIfAbsent(name, n -> new ArrayList<>()).add(listener);
		}
	}

	/**
	 * The listeners receiving the events of the given type - each of them once, even if it listens
	 * on the type and on a supertype of it.
	 */
	List<StructureEventListener> listenersOf(StereotypeClassElement type) {
		return listenersOf(type.getType(), type.getSupertypes());
	}

	/**
	 * The listeners receiving the events of the given type - each of them once, even if it listens
	 * on the type and on a supertype of it.
	 *
	 * @param type the name of the type, binary or JDT-style qualified
	 * @param supertypes the names of all of the type's supertypes, as {@link StereotypeClassElement#getSupertypes()}
	 *        has them - may be {@code null}
	 */
	public List<StructureEventListener> listenersOf(String type, Set<String> supertypes) {
		if (listenersByEventType.isEmpty() && listenersByExactEventType.isEmpty()) {
			return List.of();
		}

		Set<StructureEventListener> result = new LinkedHashSet<>();
		addListenersOf(listenersByEventType, type, result);
		addListenersOf(listenersByExactEventType, type, result);

		if (supertypes != null) {
			supertypes.forEach(supertype -> addListenersOf(listenersByEventType, supertype, result));
		}

		return List.copyOf(result);
	}

	private static void addListenersOf(Map<String, List<StructureEventListener>> listenersByType, String typeName, Set<StructureEventListener> result) {
		if (typeName == null) {
			return;
		}
		List<StructureEventListener> listeners = listenersByType.get(normalized(typeName));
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

	/**
	 * The type of the objects a listener on {@code PayloadApplicationEvent<T>} receives as payload
	 * events: {@code T} - exactly, or with its subtypes for {@code ? extends T}.
	 */
	private record PayloadType(String typeName, boolean exact) {

		private static final String EXTENDS = "? extends ";

		/**
		 * The payload type of a listener on the given event type, or {@code null} for an event type
		 * that is no {@code PayloadApplicationEvent<T>} - and for a listener on all payload events
		 * ({@code PayloadApplicationEvent} raw or with {@code ?}), which says as much about a type as
		 * one on {@code Object}, or on those of a type's supertypes ({@code ? super T}).
		 */
		static PayloadType of(String eventType) {
			int open = eventType.indexOf('<');
			if (open < 0 || !eventType.endsWith(">") || !PAYLOAD_APPLICATION_EVENT.equals(eventType.substring(0, open).trim())) {
				return null;
			}

			String argument = eventType.substring(open + 1, eventType.length() - 1).trim();
			if (argument.startsWith(EXTENDS)) {
				return new PayloadType(argument.substring(EXTENDS.length()).trim(), false);
			}
			if (argument.isEmpty() || argument.startsWith("?")) {
				return null;
			}
			return new PayloadType(argument, true);
		}

	}

}
