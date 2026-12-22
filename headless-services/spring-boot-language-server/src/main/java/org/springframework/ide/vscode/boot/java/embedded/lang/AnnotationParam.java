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
package org.springframework.ide.vscode.boot.java.embedded.lang;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.ArrayInitializer;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.MemberValuePair;
import org.eclipse.jdt.core.dom.NormalAnnotation;
import org.eclipse.jdt.core.dom.SingleMemberAnnotation;
import org.springframework.ide.vscode.boot.java.annotations.AnnotationHierarchies;
import org.springframework.ide.vscode.commons.java.JavaUtils;

/**
 * An attribute of an annotation type, and how to read its string values from the annotations in
 * the Java AST that are of that type or meta-annotated with it.
 *
 * @param paramName the name of the attribute, null for the 'value' attribute given without its name
 *
 * @author Martin Lippert
 */
public record AnnotationParam(String annotationBindingKey, String paramName) {

	public static AnnotationParam of(String annotationType, String paramName) {
		return new AnnotationParam(JavaUtils.typeFqNameToBindingKey(annotationType), paramName);
	}

	/**
	 * Whether the annotation, or one it is meta-annotated with, is one of the given ones. One walk
	 * of the annotation hierarchy, to rule out an annotation before looking at its attributes.
	 */
	public static boolean isAnyOf(Annotation a, Set<String> annotationBindingKeys) {
		AnnotationHierarchies hierarchies = AnnotationHierarchies.get(a);
		return hierarchies != null
				&& hierarchies.isAnnotatedWithAnnotationByBindingKey(a.resolveAnnotationBinding(), annotationBindingKeys::contains);
	}

	/**
	 * The string values of the attribute, one for each element if the value is an array.
	 */
	public List<EmbeddedLanguageSnippet> getValueSnippets(Annotation a) {
		// find the attribute first, resolving the annotation type and walking its hierarchy costs more
		Expression paramValue = findParamValue(a);
		if (paramValue == null || !isApplicable(a)) {
			return List.of();
		}

		return toSnippets(paramValue).toList();
	}

	/**
	 * The string values of all the attributes the annotation is given, whatever its type is.
	 */
	public static Stream<EmbeddedLanguageSnippet> getAllValueSnippets(Annotation a) {
		if (a instanceof SingleMemberAnnotation singleMember) {
			return toSnippets(singleMember.getValue());
		}
		if (a instanceof NormalAnnotation normal) {
			List<?> pairs = normal.values();
			return pairs.stream().flatMap(pair -> toSnippets(((MemberValuePair) pair).getValue()));
		}
		return Stream.empty();
	}

	private static Stream<EmbeddedLanguageSnippet> toSnippets(Expression paramValue) {
		List<?> values = paramValue instanceof ArrayInitializer array ? array.expressions() : List.of(paramValue);
		return values.stream()
				.map(value -> EmbeddedLangAstUtils.extractEmbeddedExpression((Expression) value))
				.filter(Objects::nonNull);
	}

	private Expression findParamValue(Annotation a) {
		if (a instanceof SingleMemberAnnotation singleMember) {
			return paramName == null ? singleMember.getValue() : null;
		}
		if (paramName != null && a instanceof NormalAnnotation normal) {
			for (Object value : normal.values()) {
				if (value instanceof MemberValuePair pair && paramName.equals(pair.getName().getIdentifier())) {
					return pair.getValue();
				}
			}
		}
		return null;
	}

	private boolean isApplicable(Annotation a) {
		AnnotationHierarchies hierarchies = AnnotationHierarchies.get(a);
		return hierarchies != null
				&& hierarchies.isAnnotatedWithAnnotationByBindingKey(a.resolveAnnotationBinding(), annotationBindingKey);
	}

}
