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

import org.eclipse.lsp4j.Location;
import org.springframework.ide.vscode.commons.protocol.spring.AbstractSpringIndexElement;

/**
 * An annotation in the source code refers to a property key.
 *
 * @author Martin Lippert
 */
public class PropertyReferenceIndexElement extends AbstractSpringIndexElement {

	private final String propertyKey;
	private final Location location;

	public PropertyReferenceIndexElement(String propertyKey, Location location) {
		this.propertyKey = propertyKey;
		this.location = location;
	}

	public String getPropertyKey() {
		return propertyKey;
	}

	public Location getLocation() {
		return location;
	}

}
