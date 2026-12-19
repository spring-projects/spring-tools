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
package org.springframework.ide.vscode.boot.kotlin.bindings;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.ide.vscode.boot.kotlin.syntax.KotlinSyntax;

/**
 * The classes declared in the Kotlin source files of a project, by their JVM names. The files of
 * a project refer to each other's classes, so this is what a class written in Kotlin is looked up
 * in, before the classpath is asked.
 * <p>
 * An index can fall back to another one for what is not declared in its own files: the index of
 * the Kotlin sources of a project falls back to the one of the Kotlin sources of the modules the
 * project depends on, so its own classes come first.
 *
 * @author Martin Lippert
 */
public class KotlinDeclarationIndex {

	/** what is looked up when the files of this index do not declare it, null if there is nothing to fall back to */
	private final KotlinDeclarationIndex fallback;

	private final Set<String> files = ConcurrentHashMap.newKeySet();

	private final Declarations<KotlinSourceClass> classes = new Declarations<>();
	private final Declarations<TopLevelConstant> topLevelConstants = new Declarations<>();

	/**
	 * What the files declare, by name. Two files can declare the same name (a class of the same name
	 * in the main and in the test sources, a file that was copied): the one that was recorded last is
	 * the one that is found, and the other one is found again when that file is removed.
	 */
	private static final class Declarations<T> {

		private record Declared<T>(String fileKey, T declaration) {
		}

		/** what is found for a name */
		private final Map<String, Declared<T>> byName = new ConcurrentHashMap<>();
		/** what else is declared with a name that another file declares as well, which is the exception */
		private final Map<String, List<Declared<T>>> shadowed = new HashMap<>();
		private final Map<String, Set<String>> namesByFile = new HashMap<>();

		synchronized void put(String fileKey, String name, T declaration) {
			Declared<T> previous = byName.put(name, new Declared<>(fileKey, declaration));
			if (previous != null && !previous.fileKey().equals(fileKey)) {
				shadowed.computeIfAbsent(name, n -> new ArrayList<>()).add(previous);
			}
			namesByFile.computeIfAbsent(fileKey, key -> new HashSet<>()).add(name);
		}

		/** @return whether anything was recorded for the file */
		synchronized boolean remove(String fileKey) {
			Set<String> names = namesByFile.remove(fileKey);
			if (names == null) {
				return false;
			}

			for (String name : names) {
				List<Declared<T>> others = shadowed.get(name);
				Declared<T> found = byName.get(name);

				if (found != null && found.fileKey().equals(fileKey)) {
					if (others != null) {
						byName.put(name, others.remove(others.size() - 1));
					}
					else {
						byName.remove(name);
					}
				}
				else if (others != null) {
					others.removeIf(other -> other.fileKey().equals(fileKey));
				}

				if (others != null && others.isEmpty()) {
					shadowed.remove(name);
				}
			}
			return true;
		}

		T find(String name) {
			Declared<T> found = byName.get(name);
			return found != null ? found.declaration() : null;
		}

		List<T> all() {
			return byName.values().stream().map(Declared::declaration).toList();
		}
	}

	/** a {@code const val} on the top level of a file, which is where it needs to be evaluated */
	public record TopLevelConstant(KotlinSyntax.File file, KotlinSyntax.Constant constant) {
	}

	public KotlinDeclarationIndex() {
		this(null);
	}

	/**
	 * @param fallback what classes and constants are looked up in when the files of this index do
	 *        not declare them, null if there is nothing to fall back to
	 */
	public KotlinDeclarationIndex(KotlinDeclarationIndex fallback) {
		this.fallback = fallback;
	}

	/** records the classes of the file, replacing what was recorded for the file before */
	public void put(String fileKey, KotlinSyntax.File file) {
		remove(fileKey);

		// also a file that declares nothing is a file of this index
		files.add(fileKey);

		for (KotlinSyntax.ClassDeclaration declaration : file.classes()) {
			add(fileKey, KotlinSourceClass.topLevel(file, declaration));
		}
		for (KotlinSyntax.Constant constant : file.constants()) {
			topLevelConstants.put(fileKey, constantKey(file.packageName(), constant.name()), new TopLevelConstant(file, constant));
		}
	}

	private static String constantKey(String packageName, String name) {
		return packageName.isEmpty() ? name : packageName + "." + name;
	}

	/** @return null if there is no such constant on the top level of a file in the package */
	public TopLevelConstant findTopLevelConstant(String packageName, String name) {
		TopLevelConstant constant = topLevelConstants.find(constantKey(packageName, name));
		return constant == null && fallback != null ? fallback.findTopLevelConstant(packageName, name) : constant;
	}

	private void add(String fileKey, KotlinSourceClass source) {
		classes.put(fileKey, source.binaryName(), source);
		for (KotlinSyntax.ClassDeclaration nested : source.declaration().nestedClasses()) {
			add(fileKey, source.nested(nested));
		}
	}

	/**
	 * forgets what was recorded for the file, in this index only (not in the one it falls back to).
	 * What another file declares with the same name is kept, and is what is found from now on.
	 *
	 * @return whether the file was recorded
	 */
	public boolean remove(String fileKey) {
		boolean known = files.remove(fileKey);
		known |= classes.remove(fileKey);
		known |= topLevelConstants.remove(fileKey);
		return known;
	}

	/** the files that are recorded in this index, not the ones of the index it falls back to */
	public Set<String> files() {
		return new HashSet<>(files);
	}

	/** @return the class, from the files of this index or else from the index it falls back to, null if there is no such class */
	public KotlinSourceClass find(String binaryName) {
		KotlinSourceClass found = classes.find(binaryName);
		return found == null && fallback != null ? fallback.find(binaryName) : found;
	}

	/** the classes declared in the files of this index, not the ones of the index it falls back to */
	public List<KotlinSourceClass> all() {
		return new ArrayList<>(classes.all());
	}

}
