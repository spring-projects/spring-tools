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

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.java.events.EventListenerIndexElement;
import org.springframework.ide.vscode.boot.java.stereotypes.StereotypeClassElement;
import org.springframework.ide.vscode.commons.protocol.spring.DefaultValues;

/**
 * Which listeners {@link EventListenerLookup} finds for a type, and how
 * {@link StructureEventListener} labels them - in the structure view (GH-2110) and in the code
 * lenses above an event type (GH-2109).
 *
 * @author Martin Lippert
 */
public class EventListenerLookupTest {

	private static final String ORDER_COMPLETED = "com.example.order.OrderCompleted";
	private static final String DOMAIN_EVENT = "com.example.DomainEvent";
	private static final String APPLICATION_EVENT = "org.springframework.context.ApplicationEvent";
	private static final String PAYLOAD_EVENT = "org.springframework.context.PayloadApplicationEvent";

	@Test
	void listenersOnTheTypeItself() {
		EventListenerIndexElement listener = listener("com.example.inventory.Inventory", "on", ORDER_COMPLETED);
		EventListenerIndexElement otherListener = listener("com.example.inventory.Inventory", "on", "com.example.order.OrderCancelled");

		assertEquals(expected(listener), found(lookup(listener, otherListener).listenersOf(type(ORDER_COMPLETED))));
	}

	@Test
	void listenersOnASupertypeReceiveTheEventsOfTheType() {
		EventListenerIndexElement onEvent = listener("com.example.inventory.Inventory", "on", ORDER_COMPLETED);
		EventListenerIndexElement onSupertype = listener("com.example.audit.AuditLog", "record", DOMAIN_EVENT);

		assertEquals(expected(onEvent, onSupertype), found(lookup(onEvent, onSupertype).listenersOf(type(ORDER_COMPLETED, DOMAIN_EVENT))));
	}

	/**
	 * The tree's types have binary names, the listeners' event types JDT-style qualified ones.
	 */
	@Test
	void nestedTypesMatchWhicheverSeparatorTheirNameHas() {
		EventListenerIndexElement listener = listener("com.example.inventory.Inventory", "on", "com.example.order.Order.Completed");

		assertEquals(expected(listener), found(lookup(listener).listenersOf(type("com.example.order.Order$Completed"))));
	}

	@Test
	void typeArgumentsAreIgnored() {
		EventListenerIndexElement listener = listener("com.example.inventory.Inventory", "on", "com.example.EntityCreated<com.example.order.Order>");

		assertEquals(expected(listener), found(lookup(listener).listenersOf(type("com.example.EntityCreated"))));
	}

	/**
	 * {@code Envelope<String>.Opened}: the type arguments of the enclosing type are dropped, not the
	 * inner class along with them.
	 */
	@Test
	void anInnerClassOfAGenericTypeIsTheInnerClass() {
		EventListenerIndexElement listener = listener("com.example.inventory.Inventory", "on", "com.example.Envelope<java.lang.String>.Opened");

		EventListenerLookup lookup = lookup(listener);

		assertEquals(expected(listener), found(lookup.listenersOf(type("com.example.Envelope$Opened"))));
		assertEquals(List.of(), lookup.listenersOf(type("com.example.Envelope")));
		assertEquals("Opened", StructureEventListener.simpleName("com.example.Envelope<java.util.Map<java.lang.String,java.lang.Integer>>.Opened"));
	}

	@Test
	void theEventClassesOfTheListenerAnnotationReplaceTheParameterType() {
		EventListenerIndexElement listener = listener("com.example.inventory.Inventory", "on", APPLICATION_EVENT, ORDER_COMPLETED);

		EventListenerLookup lookup = lookup(listener);

		assertEquals(expected(listener), found(lookup.listenersOf(type(ORDER_COMPLETED))));
		assertEquals(List.of(), lookup.listenersOf(type("com.example.CustomApplicationEvent", APPLICATION_EVENT)));
	}

	/**
	 * An event class that did not resolve has no name - left out, rather than breaking every tree.
	 */
	@Test
	void eventClassesWithoutNameAreLeftOut() {
		Set<String> unresolved = new HashSet<>();
		unresolved.add(null);
		unresolved.add("");

		EventListenerIndexElement listener = new EventListenerIndexElement(ORDER_COMPLETED, unresolved, location(), "com.example.inventory.Inventory",
				"on", DefaultValues.EMPTY_ANNOTATIONS, null);

		assertEquals(Set.of(ORDER_COMPLETED), listener.getListenedEventTypes());
		assertEquals(expected(listener), found(lookup(listener).listenersOf(type(ORDER_COMPLETED))));
	}

	/**
	 * A listener on {@code Object} receives every event - below every type of the tree, it would say
	 * nothing about any of them. A JAR's types do list {@code Object} as a supertype.
	 */
	@Test
	void listenersOnObjectAreLeftOut() {
		EventListenerIndexElement listener = listener("com.example.audit.AuditLog", "record", Object.class.getName());

		assertEquals(List.of(), lookup(listener).listenersOf(type(ORDER_COMPLETED, Object.class.getName())));
	}

	/**
	 * Spring wraps a published object that is no {@code ApplicationEvent} into a
	 * {@code PayloadApplicationEvent} - and matches its type argument exactly: a listener on the
	 * payload events of a type doesn't receive those of its subtypes.
	 */
	@Test
	void listenersOnThePayloadEventsOfExactlyTheType() {
		EventListenerIndexElement listener = listener("com.example.inventory.Inventory", "on", PAYLOAD_EVENT + "<" + ORDER_COMPLETED + ">");

		EventListenerLookup lookup = lookup(listener);

		assertEquals(expected(listener), found(lookup.listenersOf(type(ORDER_COMPLETED))));
		assertEquals(List.of(), lookup.listenersOf(type("com.example.order.SpecialOrderCompleted", ORDER_COMPLETED)));
	}

	@Test
	void listenersOnThePayloadEventsOfATypeAndItsSubtypes() {
		EventListenerIndexElement listener = listener("com.example.audit.AuditLog", "record", PAYLOAD_EVENT + "<? extends " + DOMAIN_EVENT + ">");

		EventListenerLookup lookup = lookup(listener);

		assertEquals(expected(listener), found(lookup.listenersOf(type(DOMAIN_EVENT))));
		assertEquals(expected(listener), found(lookup.listenersOf(type(ORDER_COMPLETED, DOMAIN_EVENT))));
	}

	/**
	 * The payload type's own type arguments don't matter, and neither does how its nested types are
	 * separated.
	 */
	@Test
	void payloadTypesAreComparedLikeOtherTypes() {
		EventListenerIndexElement listener = listener("com.example.inventory.Inventory", "on",
				PAYLOAD_EVENT + "<com.example.Envelope<java.util.Map<java.lang.String,java.lang.Integer>>.Opened>");

		assertEquals(expected(listener), found(lookup(listener).listenersOf(type("com.example.Envelope$Opened"))));
	}

	/**
	 * A listener on all payload events says as much about a type as one on {@code Object} - and one
	 * with a lower bound would be shown above the supertypes of the bound, which is left for later.
	 */
	@Test
	void listenersOnAllPayloadEventsAreLeftOut() {
		EventListenerIndexElement raw = listener("com.example.audit.AuditLog", "raw", PAYLOAD_EVENT);
		EventListenerIndexElement wildcard = listener("com.example.audit.AuditLog", "wildcard", PAYLOAD_EVENT + "<?>");
		EventListenerIndexElement object = listener("com.example.audit.AuditLog", "object", PAYLOAD_EVENT + "<java.lang.Object>");
		EventListenerIndexElement lowerBound = listener("com.example.audit.AuditLog", "lowerBound", PAYLOAD_EVENT + "<? super " + ORDER_COMPLETED + ">");

		EventListenerLookup lookup = lookup(raw, wildcard, object, lowerBound);

		assertEquals(List.of(), lookup.listenersOf(type(ORDER_COMPLETED, DOMAIN_EVENT, Object.class.getName())));
	}

	@Test
	void aListenerMatchingTheTypeInSeveralWaysIsThereOnce() {
		EventListenerIndexElement listener = listener("com.example.audit.AuditLog", "record", "", ORDER_COMPLETED, DOMAIN_EVENT);

		assertEquals(expected(listener), found(lookup(listener).listenersOf(type(ORDER_COMPLETED, DOMAIN_EVENT))));
	}

	/**
	 * What the code lenses above an event type look the listeners up by: the type's name and its
	 * supertypes as the editor has them - those of a type without any just {@code null}.
	 */
	@Test
	void listenersByTypeNameAndSupertypes() {
		EventListenerIndexElement onEvent = listener("com.example.inventory.Inventory", "on", "com.example.order.Order.Completed");
		EventListenerIndexElement onSupertype = listener("com.example.audit.AuditLog", "record", DOMAIN_EVENT);

		EventListenerLookup lookup = lookup(onEvent, onSupertype);

		assertEquals(expected(onEvent, onSupertype), found(lookup.listenersOf("com.example.order.Order$Completed", Set.of(DOMAIN_EVENT))));
		assertEquals(expected(onEvent), found(lookup.listenersOf("com.example.order.Order$Completed", null)));
		assertEquals(List.of(), lookup.listenersOf(null, null));
	}

	@Test
	void labelNamesTheListenerMethodWithTheSimpleNameOfItsParameterType() {
		StructureEventListener listener = new StructureEventListener("com.example.inventory.Inventory", "on", ORDER_COMPLETED, null, null);

		assertEquals("listener: c.e.i.Inventory.on(OrderCompleted)", listener.label(name -> "c.e.i.Inventory"));
		assertEquals("listener: Inventory.on(EntityCreated)",
				new StructureEventListener("Inventory", "on", "com.example.EntityCreated<com.example.order.Order>", null, null).label(Function.identity()));
	}

	/**
	 * The code lenses above an event type label the declaring type by its simple name.
	 */
	@Test
	void labelWithSimpleTypeNames() {
		StructureEventListener listener = new StructureEventListener("com.example.inventory.Inventory.Listeners", "on", ORDER_COMPLETED, null, null);

		assertEquals("listener: Listeners.on(OrderCompleted)", listener.label(StructureEventListener::simpleName));
	}

	@Test
	void labelOfAListenerWithoutParameter() {
		assertEquals("listener: Inventory.on()", new StructureEventListener("Inventory", "on", "", null, null).label(Function.identity()));
	}

	@Test
	void labelOfAListenerWithoutResolvedDeclaringType() {
		assertEquals("listener: on(OrderCompleted)", new StructureEventListener(null, "on", ORDER_COMPLETED, null, null).label(Function.identity()));
	}

	private static EventListenerLookup lookup(EventListenerIndexElement... listeners) {
		return new EventListenerLookup(List.of(listeners), element -> new StructureEventListener(element.getContainerBeanType(),
				element.getMethodName(), element.getEventType(), element.getLocation(), null));
	}

	// every listener has a location of its own - see listener(...)
	private static List<Location> expected(EventListenerIndexElement... listeners) {
		return Arrays.stream(listeners).map(EventListenerIndexElement::getLocation).toList();
	}

	private static List<Location> found(List<StructureEventListener> listeners) {
		return listeners.stream().map(StructureEventListener::location).toList();
	}

	private static StereotypeClassElement type(String name, String... supertypes) {
		return new StereotypeClassElement(name, null, Set.of(supertypes), Set.of(), null);
	}

	private int nextLine = 0;

	/**
	 * @param eventClasses the event classes the listener annotation lists - none for the parameter type
	 */
	private EventListenerIndexElement listener(String declaringType, String methodName, String eventType, String... eventClasses) {
		return new EventListenerIndexElement(eventType, Set.of(eventClasses), location(), declaringType, methodName, DefaultValues.EMPTY_ANNOTATIONS, null);
	}

	/**
	 * A location of its own for every listener, so that two of them never look the same.
	 */
	private Location location() {
		int line = nextLine++;
		return new Location("file:///Listeners.java", new Range(new Position(line, 0), new Position(line, 2)));
	}

}
