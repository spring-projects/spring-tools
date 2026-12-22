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
package org.springframework.ide.vscode.boot.java.value;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.Expression;
import org.springframework.expression.ParseException;
import org.springframework.expression.spel.SpelNode;
import org.springframework.expression.spel.ast.CompoundExpression;
import org.springframework.expression.spel.ast.Indexer;
import org.springframework.expression.spel.ast.MethodReference;
import org.springframework.expression.spel.ast.StringLiteral;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.ide.vscode.boot.java.Annotations;
import org.springframework.ide.vscode.boot.java.embedded.lang.AnnotationParam;
import org.springframework.ide.vscode.boot.java.embedded.lang.EmbeddedLanguageSnippet;
import org.springframework.ide.vscode.boot.java.placeholder.AnnotationParamPlaceholderExtractor;
import org.springframework.ide.vscode.boot.java.spel.AnnotationParamSpelExtractor;
import org.springframework.ide.vscode.boot.java.utils.ASTUtils;
import org.springframework.ide.vscode.boot.properties.reconcile.PropertyPlaceholderChecker;
import org.springframework.ide.vscode.commons.util.text.IRegion;
import org.springframework.ide.vscode.commons.util.text.Region;

/**
 * A property key that an annotation refers to, and where in the Java source it does. These are:
 * <ul>
 * <li>the keys of <code>${...}</code> placeholders, inside and outside of SpEL expressions</li>
 * <li>the keys SpEL expressions look up in the environment, as in
 * <code>#{environment['key']}</code> or <code>@environment.getProperty('key')</code></li>
 * <li>the names in {@code @ConditionalOnProperty}, with the prefix</li>
 * </ul>
 * Which attributes contain placeholders and SpEL expressions is up to the tables in
 * {@link AnnotationParamPlaceholderExtractor} and {@link AnnotationParamSpelExtractor}.
 *
 * @author Martin Lippert
 */
public record PropertyReference(String key, IRegion region) {

	private static final String PLACEHOLDER_PREFIX = "${";

	private static final String ENVIRONMENT = "environment";
	private static final Set<String> ENVIRONMENT_LOOKUP_METHODS = Set.of("getProperty", "getRequiredProperty", "containsProperty");

	private static final PropertyExtractor PROPERTY_EXTRACTOR = new PropertyExtractor();

	private static final List<AnnotationParam> CONDITIONAL_ON_PROPERTY_NAMES = List.of(
			AnnotationParam.of(Annotations.CONDITIONAL_ON_PROPERTY, "name"),
			AnnotationParam.of(Annotations.CONDITIONAL_ON_PROPERTY, "value"),
			AnnotationParam.of(Annotations.CONDITIONAL_ON_PROPERTY, null));

	/**
	 * Whether the annotation is one that can refer to properties, a cheap check to do before
	 * looking for the references.
	 */
	public static boolean isSupported(Annotation annotation) {
		return AnnotationParamPlaceholderExtractor.isListed(annotation)
				|| AnnotationParamSpelExtractor.isListed(annotation)
				|| isConditionalOnProperty(annotation);
	}

	/**
	 * The reference at the given cursor position. Next to the key, but still in a value that is
	 * nothing but the reference (or in the prefix that belongs to it), that is the entire value.
	 */
	public static Optional<PropertyReference> findAt(ASTNode node, int offset) {
		if (!(ASTUtils.getNearestAnnotationParent(node) instanceof Annotation annotation)) {
			return Optional.empty();
		}
		return findAll(annotation).stream()
				.filter(reference -> reference.region().getStart() <= offset && offset <= reference.region().getEnd())
				.findFirst()
				.or(() -> Optional.ofNullable(PROPERTY_EXTRACTOR.extractPropertyKey(node)).map(key -> {
					Expression value = ASTUtils.getAttributeValueExpressionAt(node);
					return new PropertyReference(key, new Region(value.getStartPosition(), value.getLength()));
				}));
	}

	public static Collection<PropertyReference> findAll(Annotation annotation) {
		// a set, the same attribute can be listed for both placeholders and SpEL expressions
		Set<PropertyReference> references = new LinkedHashSet<>();

		if (mayContainKeys(annotation)) {
			for (AnnotationParamPlaceholderExtractor extractor : AnnotationParamPlaceholderExtractor.PLACEHOLDER_EXTRACTORS) {
				extractor.getValueSnippets(annotation).forEach(value -> collectPlaceholders(value, references));
			}
			for (AnnotationParamSpelExtractor extractor : AnnotationParamSpelExtractor.SPEL_EXTRACTORS) {
				extractor.getPlaceholderValueSnippets(annotation).forEach(value -> collectPlaceholders(value, references));
				extractor.getSpelRegions(annotation).forEach(spel -> collectEnvironmentLookups(spel, references));
			}
		}
		if (isConditionalOnProperty(annotation)) {
			collectConditionalOnPropertyNames(annotation, references);
		}

		return references;
	}

	/** most annotations don't, and going through the tables costs a lot more than looking at the text */
	private static boolean mayContainKeys(Annotation annotation) {
		return AnnotationParam.getAllValueSnippets(annotation)
				.anyMatch(value -> value.getText().contains(PLACEHOLDER_PREFIX) || value.getText().contains(ENVIRONMENT));
	}

	private static boolean isConditionalOnProperty(Annotation annotation) {
		return Annotations.CONDITIONAL_ON_PROPERTY.equals(ASTUtils.getAnnotationType(annotation));
	}

	private static void collectConditionalOnPropertyNames(Annotation annotation, Set<PropertyReference> references) {
		String prefix = Objects.requireNonNullElse(ASTUtils.getAnnotationAttributeAsString(annotation, "prefix"), "").trim();
		if (!prefix.isEmpty() && !prefix.endsWith(".")) {
			prefix += ".";
		}

		for (AnnotationParam param : CONDITIONAL_ON_PROPERTY_NAMES) {
			for (EmbeddedLanguageSnippet name : param.getValueSnippets(annotation)) {
				references.add(of(prefix + name.getText(), name, 0, name.getText().length()));
			}
		}
	}

	private static void collectPlaceholders(EmbeddedLanguageSnippet value, Set<PropertyReference> references) {
		String text = value.getText();
		for (IRegion body : findPlaceholderBodies(text)) {
			int separator = text.indexOf(':', body.getStart());
			int end = separator >= 0 && separator < body.getEnd() ? separator : body.getEnd();
			addKey(text, body.getStart(), end, value, references);
		}
	}

	/**
	 * What is in between the <code>${</code> and <code>}</code> of every placeholder, including the
	 * ones nested in other placeholders.
	 */
	private static List<IRegion> findPlaceholderBodies(String text) {
		List<IRegion> bodies = new ArrayList<>();
		for (int start = text.indexOf(PLACEHOLDER_PREFIX); start >= 0; start = text.indexOf(PLACEHOLDER_PREFIX, start + 1)) {
			boolean escaped = start > 0 && text.charAt(start - 1) == '\\';
			int bodyStart = start + PLACEHOLDER_PREFIX.length();
			int bodyEnd = PropertyPlaceholderChecker.findClosingBrace(text, bodyStart);
			if (!escaped && bodyEnd >= 0) {
				bodies.add(new Region(bodyStart, bodyEnd - bodyStart));
			}
		}
		return bodies;
	}

	private static void collectEnvironmentLookups(EmbeddedLanguageSnippet spel, Set<PropertyReference> references) {
		if (spel.getText().contains(ENVIRONMENT)) {
			try {
				SpelNode root = new SpelExpressionParser().parseRaw(maskPlaceholders(spel.getText())).getAST();
				collectEnvironmentLookups(root, spel, references);
			}
			catch (ParseException e) {
				// invalid expressions are normal while editing, the reconciler reports them
			}
		}
	}

	private static void collectEnvironmentLookups(SpelNode node, EmbeddedLanguageSnippet spel, Set<PropertyReference> references) {
		if (node instanceof CompoundExpression && isEnvironment(node.getChild(0)) && isPropertyLookup(node.getChild(1))
				&& node.getChild(1).getChild(0) instanceof StringLiteral key) {
			// without the quotes
			addKey(spel.getText(), key.getStartPosition() + 1, key.getEndPosition() - 1, spel, references);
		}
		for (int i = 0; i < node.getChildCount(); i++) {
			collectEnvironmentLookups(node.getChild(i), spel, references);
		}
	}

	private static boolean isEnvironment(SpelNode node) {
		String expression = node.toStringAST();
		return ENVIRONMENT.equals(expression) || ("@" + ENVIRONMENT).equals(expression);
	}

	private static boolean isPropertyLookup(SpelNode node) {
		return node instanceof Indexer || node instanceof MethodReference method
				&& method.getChildCount() > 0 && ENVIRONMENT_LOOKUP_METHODS.contains(method.getName());
	}

	/**
	 * Spring replaces the placeholders before it parses the expression, and an expression with
	 * placeholders doesn't parse. So put an identifier of the same length in their place.
	 */
	private static String maskPlaceholders(String text) {
		StringBuilder masked = new StringBuilder(text);
		for (IRegion body : findPlaceholderBodies(text)) {
			for (int i = body.getStart() - PLACEHOLDER_PREFIX.length(); i <= body.getEnd(); i++) {
				masked.setCharAt(i, '_');
			}
		}
		return masked.toString();
	}

	private static void addKey(String text, int start, int end, EmbeddedLanguageSnippet snippet, Set<PropertyReference> references) {
		String key = text.substring(start, end);
		// a key that is put together from other placeholders is not known
		if (!key.isBlank() && !key.contains(PLACEHOLDER_PREFIX)) {
			String trimmed = key.trim();
			references.add(of(trimmed, snippet, start + key.indexOf(trimmed), trimmed.length()));
		}
	}

	private static PropertyReference of(String key, EmbeddedLanguageSnippet snippet, int offset, int length) {
		IRegion region = snippet.toSingleJavaRange(new Region(offset, length));
		// the key comes from a constant within a concatenation, the closest to it is the whole expression
		return new PropertyReference(key, region.getLength() > 0 ? region : snippet.getTotalRange());
	}

}
