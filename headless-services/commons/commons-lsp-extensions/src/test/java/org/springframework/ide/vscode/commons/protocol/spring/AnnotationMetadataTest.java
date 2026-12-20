/*******************************************************************************
 * Copyright (c) 2026 Broadcom, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Broadcom - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.commons.protocol.spring;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * @author Martin Lippert
 */
public class AnnotationMetadataTest {

	@Test
	void testSharesOneEmptyMapOfAttributes() {
		AnnotationMetadata first = new AnnotationMetadata("Service", false, null, new LinkedHashMap<>());
		AnnotationMetadata second = new AnnotationMetadata("Component", "org.springframework.stereotype.Component", true, null, Map.of());

		assertSame(AnnotationMetadata.NO_ATTRIBUTES, first.getAttributes());
		assertSame(AnnotationMetadata.NO_ATTRIBUTES, second.getAttributes());
		assertTrue(AnnotationMetadata.NO_ATTRIBUTES.isEmpty());
		// shared, so nobody can add attributes to it
		assertThrows(UnsupportedOperationException.class, () -> AnnotationMetadata.NO_ATTRIBUTES.put("value", new AnnotationAttributeValue[0]));
	}

	@Test
	void testKeepsAttributesAndMissingAttributes() {
		Map<String, AnnotationAttributeValue[]> attributes = new LinkedHashMap<>();
		attributes.put("value", new AnnotationAttributeValue[] {new AnnotationAttributeValue("greetingService", null)});

		assertSame(attributes, new AnnotationMetadata("Service", false, null, attributes).getAttributes());
		assertNull(new AnnotationMetadata("Service", false, null, null).getAttributes());
	}

}
