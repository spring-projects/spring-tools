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
package org.springframework.ide.vscode.boot.java.utils.test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Arrays;

import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.java.utils.TypeBindingNames;

class TypeBindingNamesTest {

	private static final String SRC = """
			package p;
			import java.util.*;
			public class Outer<T> {
				public static class Inner { public static class Deep {} }
				public static class Dollar$Name { public static class In$ner {} }
				public enum Status { A }
				public class Inner2 {}
				public void params(int a, int[] b, String[][] c, Status d, Inner.Deep e, Inner.Deep[] f,
						List<Status> g, Map<String, List<Inner>> h, T i, T[] j, List<? extends Status> k,
						Map.Entry<String, Status> l, Dollar$Name m, Dollar$Name.In$ner n, String... o) {}
				public Map<String, Status> generic() { return null; }
				public Outer<Status>.Inner2 innerOfParameterized() { return null; }
				public void nothing() {}
				public void wildcards(Map<?, ? super Status> a, List<? extends Status> b) {}
			}
			""";

	private static IMethodBinding method(String name) {
		ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
		parser.setKind(ASTParser.K_COMPILATION_UNIT);
		parser.setResolveBindings(true);
		parser.setUnitName("Outer.java");
		parser.setEnvironment(new String[0], new String[0], null, true);
		parser.setSource(SRC.toCharArray());
		CompilationUnit cu = (CompilationUnit) parser.createAST(null);
		TypeDeclaration outer = (TypeDeclaration) cu.types().get(0);
		return Arrays.stream(outer.getMethods()).filter(m -> m.getName().getIdentifier().equals(name))
				.findFirst().get().resolveBinding();
	}

	@Test
	void parametersErased() {
		String[] actual = Arrays.stream(method("params").getParameterTypes())
				.map(TypeBindingNames::getErasedRuntimeName).toArray(String[]::new);
		assertArrayEquals(new String[] {
				"int", "int[]", "java.lang.String[][]", "p.Outer$Status", "p.Outer$Inner$Deep", "p.Outer$Inner$Deep[]",
				"java.util.List", "java.util.Map", "T", "T[]", "java.util.List",
				"java.util.Map$Entry", "p.Outer$Dollar$Name", "p.Outer$Dollar$Name$In$ner", "java.lang.String[]"
		}, actual);
	}

	@Test
	void parametersWithTypeArguments() {
		String[] actual = Arrays.stream(method("params").getParameterTypes())
				.map(TypeBindingNames::getRuntimeName).toArray(String[]::new);
		assertArrayEquals(new String[] {
				"int", "int[]", "java.lang.String[][]", "p.Outer$Status", "p.Outer$Inner$Deep", "p.Outer$Inner$Deep[]",
				"java.util.List<p.Outer$Status>",
				"java.util.Map<java.lang.String,java.util.List<p.Outer$Inner>>",
				"T", "T[]",
				"java.util.List<? extends p.Outer$Status>",
				"java.util.Map$Entry<java.lang.String,p.Outer$Status>",
				"p.Outer$Dollar$Name", "p.Outer$Dollar$Name$In$ner", "java.lang.String[]"
		}, actual);
	}

	@Test
	void returnTypes() {
		assertEquals("java.util.Map<java.lang.String,p.Outer$Status>", TypeBindingNames.getRuntimeName(method("generic").getReturnType()));
		assertEquals("java.util.Map", TypeBindingNames.getErasedRuntimeName(method("generic").getReturnType()));
		assertEquals("p.Outer<p.Outer$Status>$Inner2", TypeBindingNames.getRuntimeName(method("innerOfParameterized").getReturnType()));
		assertEquals("p.Outer$Inner2", TypeBindingNames.getErasedRuntimeName(method("innerOfParameterized").getReturnType()));
		assertEquals("void", TypeBindingNames.getRuntimeName(method("nothing").getReturnType()));
	}

	@Test
	void wildcards() {
		var m = method("wildcards").getParameterTypes();
		var args = new org.eclipse.jdt.core.dom.ITypeBinding[] { m[0].getTypeArguments()[0], m[0].getTypeArguments()[1], m[1].getTypeArguments()[0] };
		assertEquals("?", TypeBindingNames.getRuntimeName(args[0]));
		assertEquals("? super p.Outer$Status", TypeBindingNames.getRuntimeName(args[1]));
		assertEquals("? extends p.Outer$Status", TypeBindingNames.getRuntimeName(args[2]));
		assertEquals("java.lang.Object", TypeBindingNames.getErasedRuntimeName(args[0]));
		assertEquals("java.lang.Object", TypeBindingNames.getErasedRuntimeName(args[1]));
		assertEquals("p.Outer$Status", TypeBindingNames.getErasedRuntimeName(args[2]));
	}

	@Test
	void nullBinding() {
		assertNull(TypeBindingNames.getRuntimeName(null));
		assertNull(TypeBindingNames.getErasedRuntimeName(null));
	}

}
