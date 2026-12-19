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
package org.springframework.ide.vscode.boot.kotlin.syntax;

import java.util.ArrayList;
import java.util.List;

/**
 * What the Kotlin indexing needs to know about the syntax of a Kotlin source file: packages,
 * imports, classes with their annotations and supertypes, functions, and where all of that is in
 * the source text. It is the contract between the parser ({@link KotlinSyntaxApiReader}) and the
 * rest of the Kotlin support, which keeps the parser replaceable.
 * <p>
 * Names are kept the way they are written in the source: nothing in here is resolved. All
 * ranges are offsets into the original source text.
 *
 * @author Martin Lippert
 */
public final class KotlinSyntax {

	private KotlinSyntax() {
	}

	/** a part of the source text */
	public record Range(int start, int length) {
		public int end() {
			return start + length;
		}
	}

	/**
	 * A type reference as written, like {@code List<String>?}.
	 *
	 * @param name the name as written, qualified or not, without type arguments and nullability marker
	 */
	public record TypeRef(String name, boolean nullable, List<TypeRef> arguments, Range range) {
	}

	/** the value of an annotation argument */
	public sealed interface Value permits StringValue, NumberValue, BooleanValue, CharValue, ClassValue, ArrayValue, ReferenceValue, ConcatValue, UnsupportedValue {
	}

	/** a string literal without templates */
	public record StringValue(String value) implements Value {
	}

	/** a number literal, with the token as written, and a minus in front of it if it is negative: {@code -1} */
	public record NumberValue(String token) implements Value {
	}

	/** a character literal, like {@code 'a'} */
	public record CharValue(char value) implements Value {
	}

	public record BooleanValue(boolean value) implements Value {
	}

	/** a class literal, like {@code Foo::class}, with the type as written */
	public record ClassValue(String typeName) implements Value {
	}

	/**
	 * An array, written as {@code [a, b]} or {@code arrayOf(a, b)}.
	 *
	 * @param ranges where the values are in the source, in the same order. Empty if that is not known.
	 */
	public record ArrayValue(List<Value> values, List<Range> ranges) implements Value {

		public ArrayValue(List<Value> values) {
			this(values, List.of());
		}

		/** @return null if the position of the value is not known */
		public Range rangeOf(int index) {
			return index < ranges.size() ? ranges.get(index) : null;
		}

		// arrays are the same if their values are, wherever they are written
		@Override
		public boolean equals(Object obj) {
			return obj instanceof ArrayValue other && values.equals(other.values);
		}

		@Override
		public int hashCode() {
			return values.hashCode();
		}
	}

	/** a reference to a constant or an enum entry, with the dotted name as written */
	public record ReferenceValue(String name) implements Value {
	}

	/**
	 * Values that are put together: {@code "a" + B}, or a string with templates, {@code "a${B}c"}.
	 * Every part is a value of its own.
	 */
	public record ConcatValue(List<Value> parts) implements Value {
	}

	/** an expression that is not understood (yet), with its source text */
	public record UnsupportedValue(String text) implements Value {
	}

	/**
	 * @param name the name of the argument, null if it is passed by position
	 * @param range the whole argument, including the name
	 * @param valueRange just the value
	 */
	public record Argument(String name, Value value, Range range, Range valueRange) {
	}

	/**
	 * An annotation use.
	 *
	 * @param typeName the annotation type as written
	 * @param useSiteTarget the use-site target ({@code field}, {@code get}, ...), null if there is none
	 * @param arguments the arguments as they are written, see {@link #attributes()} for what they set
	 * @param range the whole annotation, including the '@'
	 */
	public record AnnotationUse(String typeName, String useSiteTarget, List<Argument> arguments, Range range, Range typeNameRange) {

		/**
		 * The arguments as the attributes of the annotation they set. Several values that are passed
		 * by position are the values of the {@code vararg} parameter of the annotation, which is its
		 * {@code value}: {@code @GetMapping("/a", "/b")} is {@code @GetMapping(value = ["/a", "/b"])}.
		 * They become one argument, with an array that has all of them (and the values of an array
		 * that is spread among them).
		 *
		 * @return the arguments that have a name as they are, and one argument without a name at most
		 */
		public List<Argument> attributes() {
			List<Argument> positional = arguments.stream().filter(argument -> argument.name() == null).toList();
			if (positional.size() < 2) {
				return arguments;
			}

			List<Value> values = new ArrayList<>();
			List<Range> ranges = new ArrayList<>();
			for (Argument argument : positional) {
				if (argument.value() instanceof ArrayValue array) {
					for (int i = 0; i < array.values().size(); i++) {
						values.add(array.values().get(i));
						ranges.add(array.rangeOf(i) != null ? array.rangeOf(i) : argument.valueRange());
					}
				}
				else {
					values.add(argument.value());
					ranges.add(argument.valueRange());
				}
			}

			int start = positional.get(0).range().start();
			Range range = new Range(start, positional.get(positional.size() - 1).range().end() - start);

			List<Argument> merged = new ArrayList<>();
			for (Argument argument : arguments) {
				if (argument == positional.get(0)) {
					merged.add(new Argument(null, new ArrayValue(values, ranges), range, range));
				}
				else if (argument.name() != null) {
					merged.add(argument);
				}
			}
			return merged;
		}
	}

	/**
	 * A parameter of a function or a constructor.
	 *
	 * @param property whether the parameter is declared with {@code val} or {@code var}, which makes a
	 *        parameter of a primary constructor a property of the class as well
	 * @param range the whole parameter, including its annotations and its default value
	 */
	public record Parameter(String name, TypeRef type, List<AnnotationUse> annotations, boolean property, Range range, Range nameRange) {
	}

	/**
	 * A property that is declared in the body of a class with a type, no {@code const val} (those
	 * are {@link Constant}s).
	 *
	 * @param range the whole declaration, including its annotations and its initializer
	 */
	public record Property(String name, TypeRef type, List<AnnotationUse> annotations, Range range, Range nameRange) {
	}

	/**
	 * A constructor: the primary constructor in the header of the class, or one in its body.
	 *
	 * @param primary whether this is the primary constructor, which is only there if the class has
	 *        parentheses behind its name (or a {@code constructor} keyword there)
	 * @param range the constructor, for the primary constructor the part of the header with the
	 *        parameters (and the {@code constructor} keyword and its annotations, if they are written)
	 * @param keywordRange the {@code constructor} keyword, null if it is not written (which it can only
	 *        be left out for the primary constructor)
	 */
	public record Constructor(boolean primary, List<AnnotationUse> annotations, List<Parameter> parameters, Range range, Range keywordRange) {
	}

	/**
	 * A {@code const val}.
	 *
	 * @param value the value it is set to, an {@link UnsupportedValue} if it is no value that is understood
	 */
	public record Constant(String name, Value value) {
	}

	/**
	 * @param returnType null if the function has no explicit return type
	 * @param expressionBody whether the function is set to an expression ({@code fun f() = ...}), so
	 *        that it returns what the expression is if it has no explicit return type
	 * @param createdType the class the expression of the function creates, if that is all the expression
	 *        does ({@code fun f() = Foo(...)}): the name of what is called, as a type, which can be a
	 *        function as well. Null if the function is not set to such an expression.
	 */
	public record Function(String name, Range range, Range nameRange, List<AnnotationUse> annotations, List<Parameter> parameters,
			TypeRef returnType, boolean expressionBody, TypeRef createdType) {

		/** a function with a body in braces */
		public Function(String name, Range range, Range nameRange, List<AnnotationUse> annotations, List<Parameter> parameters, TypeRef returnType) {
			this(name, range, nameRange, annotations, parameters, returnType, false, null);
		}
	}

	public enum ClassKind {
		CLASS, INTERFACE, ANNOTATION, ENUM, OBJECT, COMPANION
	}

	/**
	 * A class, interface, object, ... with its members.
	 *
	 * @param name the name, for a companion object without a name that is {@code Companion}
	 * @param range the whole declaration, including annotations and the body
	 * @param nameRange where the name is - the whole declaration for a companion object without a name
	 * @param supertypes the supertypes in the order they are declared, classes and interfaces mixed
	 * @param constants the {@code const val}s declared in the body of the class
	 * @param nestedClasses the classes declared in the body of the class
	 * @param constructors the primary constructor first (if there is one), then the ones in the body
	 * @param properties the properties declared in the body of the class, the ones of the primary
	 *        constructor are parameters of it
	 * @param typeParameters the names of the type parameters of a generic class, in their order
	 */
	public record ClassDeclaration(ClassKind kind, String name, Range range, Range nameRange, List<AnnotationUse> annotations,
			List<TypeRef> supertypes, List<Function> functions, List<Constant> constants, List<ClassDeclaration> nestedClasses,
			List<Constructor> constructors, List<Property> properties, List<String> typeParameters) {
	}

	/**
	 * @param name the imported name, for a star import the package or class the star is applied to
	 * @param alias the alias of the import, null if there is none
	 */
	public record Import(String name, String alias, boolean allUnder, Range range) {
	}

	/**
	 * A parsed Kotlin source file.
	 *
	 * @param packageName the package, empty for the default package
	 * @param packageRange the package directive, null if there is none
	 * @param packageNameRange the name in the package directive, null if there is none
	 * @param constants the {@code const val}s on the top level of the file
	 * @param length the length of the source text
	 */
	public record File(String packageName, Range packageRange, Range packageNameRange, List<Import> imports, List<ClassDeclaration> classes,
			List<Constant> constants, int length) {
	}

}
