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
package org.springframework.ide.vscode.commons.java;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.commons.protocol.java.Classpath.CPE;
import org.springframework.ide.vscode.commons.protocol.java.Jre;

/**
 * @author Martin Lippert
 */
class DelegatingCachedClasspathTest {

	@Test
	void failedUpdateKeepsPreviousData() throws Exception {
		CPE library = CPE.binary("/libs/library.jar");
		AtomicBoolean broken = new AtomicBoolean();
		DelegatingCachedClasspath classpath = new DelegatingCachedClasspath(() -> {
			if (broken.get()) {
				throw new Exception("cannot parse build file");
			}
			return new ClasspathData("demo", List.of(library), new Jre("25", "/jdk"));
		}, null);

		assertTrue(classpath.update());

		broken.set(true);
		assertThrows(Exception.class, classpath::update);

		assertEquals("demo", classpath.getName());
		assertEquals(List.of(library), classpath.getClasspathEntries());
		assertEquals("25", classpath.getJre().version());
	}

}
