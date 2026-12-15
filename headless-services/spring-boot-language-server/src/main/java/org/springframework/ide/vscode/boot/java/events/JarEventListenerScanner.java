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
package org.springframework.ide.vscode.boot.java.events;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.AnnotationValue;
import org.jboss.jandex.MethodInfo;
import org.jboss.jandex.Type;
import org.springframework.ide.vscode.boot.java.Annotations;
import org.springframework.ide.vscode.boot.java.stereotypes.JarBindingKeys;
import org.springframework.ide.vscode.boot.java.stereotypes.JarStereotypeScanner;
import org.springframework.ide.vscode.boot.java.stereotypes.JarType;
import org.springframework.ide.vscode.boot.java.stereotypes.JdtStyleTypeNames;
import org.springframework.ide.vscode.commons.protocol.spring.Bean;
import org.springframework.ide.vscode.commons.protocol.spring.DefaultValues;

/**
 * The JAR/bytecode counterpart of {@link EventListenerIndexer} and of
 * {@code ComponentIndexer.indexEventListenerInterfaceImplementation}: an
 * {@link EventListenerIndexElement} per {@code @EventListener} method, and one for the
 * {@code onApplicationEvent} method of an {@code ApplicationListener} - the same elements, so the
 * same {@code listens on: EventType} label. See {@code docs/structure-view-dependencies.md}.
 *
 * <p>Of the listener method's annotations, only the event classes the listener annotation lists are
 * read ({@link EventListenerIndexElement#getEventClasses()}); the element carries none of the
 * annotations themselves, which the tree does not render. Several {@code @EventListener}-annotated
 * annotations on one method are read in the order Jandex keeps them (sorted by name), not as
 * written.
 *
 * @author Martin Lippert
 */
public class JarEventListenerScanner {

	/**
	 * {@code ComponentIndexer.indexEventListeners}: one element per annotation of a method that is
	 * (meta-)annotated with {@code @EventListener}; the event type is the single parameter's, or
	 * none.
	 */
	public static void addEventListeners(Bean bean, JarType type) {
		for (MethodInfo method : JarStereotypeScanner.sourceLevelMethodsOf(type.classInfo())) {
			for (AnnotationInstance annotation : method.declaredAnnotations()) {
				if (JarStereotypeScanner.metaAnnotationTypesOf(annotation.name(), type.index()).contains(Annotations.EVENT_LISTENER)) {
					String eventType = method.parametersCount() == 1 ? eventTypeOf(method.parameterType(0)) : "";
					add(bean, type, method, eventType, eventClassesOf(annotation));
				}
			}
		}
	}

	/**
	 * {@code ComponentIndexer.indexEventListenerInterfaceImplementation}: an
	 * {@code ApplicationListener} anywhere in the hierarchy, and the class's own first
	 * {@code onApplicationEvent} - not the bridge method the compiler adds for the generic one.
	 */
	public static void addApplicationListener(Bean bean, JarType type) {
		if (!JarStereotypeScanner.supertypesOf(type.classInfo(), type.index()).contains(Annotations.APPLICATION_LISTENER)) {
			return;
		}

		for (MethodInfo method : JarStereotypeScanner.sourceLevelMethodsOf(type.classInfo())) {
			if (method.name().equals("onApplicationEvent")) {
				if (method.parametersCount() == 1) {
					add(bean, type, method, eventTypeOf(method.parameterType(0)), Set.of());
				}
				return;
			}
		}
	}

	/**
	 * {@code EventListenerIndexer.eventTypeOf}: the parameter's type - or for a type variable its
	 * leftmost bound, {@code Object} for one without.
	 */
	private static String eventTypeOf(Type parameterType) {
		return switch (parameterType.kind()) {
			case TYPE_VARIABLE -> parameterType.asTypeVariable().bounds().isEmpty()
					? Object.class.getName()
					: eventTypeOf(parameterType.asTypeVariable().bounds().get(0));
			case UNRESOLVED_TYPE_VARIABLE, TYPE_VARIABLE_REFERENCE -> Object.class.getName();
			default -> JdtStyleTypeNames.qualifiedName(parameterType);
		};
	}

	/**
	 * {@code EventListenerIndexer.getEventClasses}: the classes listed in the {@code classes}
	 * attribute of the listener annotation, or else in its {@code value} attribute - class values
	 * only.
	 */
	private static Set<String> eventClassesOf(AnnotationInstance annotation) {
		for (String attribute : List.of("classes", "value")) {
			AnnotationValue value = annotation.value(attribute);
			if (value != null) {
				// javac always writes an array attribute as an array, even of a single class - but a
				// single class value is cheap to accept as well
				List<AnnotationValue> elements = value.kind() == AnnotationValue.Kind.ARRAY ? value.asArrayList() : List.of(value);

				Set<String> classes = new LinkedHashSet<>();
				for (AnnotationValue element : elements) {
					if (element.kind() == AnnotationValue.Kind.CLASS) {
						classes.add(JdtStyleTypeNames.qualifiedName(element.asClass()));
					}
				}

				if (!classes.isEmpty()) {
					return classes;
				}
			}
		}

		return Set.of();
	}

	private static void add(Bean bean, JarType type, MethodInfo method, String eventType, Set<String> eventClasses) {
		EventListenerIndexElement element = new EventListenerIndexElement(eventType, eventClasses, type.placeholderLocation(),
				JdtStyleTypeNames.qualifiedName(type.classInfo().name()), method.name(), DefaultValues.EMPTY_ANNOTATIONS, null);
		type.bindingKeys().put(element, JarBindingKeys.of(method));
		bean.addChild(element);
	}

}
