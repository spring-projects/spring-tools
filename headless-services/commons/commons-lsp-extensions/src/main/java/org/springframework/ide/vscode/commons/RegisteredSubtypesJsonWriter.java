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
package org.springframework.ide.vscode.commons;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import com.google.gson.JsonParseException;
import com.google.gson.stream.JsonWriter;

/**
 * A {@link JsonWriter} with which {@link RegisteredSubtypesTypeAdapterFactory} writes the registered subtypes straight
 * to the stream. With any other writer, the factory first writes every object of a subtype into a
 * {@link com.google.gson.JsonElement} tree, to add the type field to it.
 *
 * <p>The factory announces the {@link #beginTypedObject(String, String) type field} of the next object, and the adapter
 * of the subtype writes the object: this writer adds the type field as the first field of the object when the adapter
 * begins it, and rejects a field of the same name that the adapter writes to the object - the same JSON as with
 * the tree.
 *
 * @author Martin Lippert
 */
public class RegisteredSubtypesJsonWriter extends JsonWriter {

	// the type fields to add to the next object that gets begun - more than one if a subtype is the base type of another factory
	private final List<TypedObject> pendingTypedObjects = new ArrayList<>(2);

	// the type fields written to the objects currently open, to reject fields of the same name in them
	private final Deque<TypedObject> typedObjects = new ArrayDeque<>();
	private int depth;

	private record TypedObject(String typeField, String label, int depth) {}

	public RegisteredSubtypesJsonWriter(Writer out) {
		super(out);
	}

	/**
	 * Adds the given type field as the first field to the next object that gets begun.
	 */
	void beginTypedObject(String typeField, String label) {
		pendingTypedObjects.add(new TypedObject(typeField, label, -1));
	}

	/**
	 * Whether a type field announced hasn't been written, because no object has been begun since. Resets that state.
	 */
	boolean endTypedObject() {
		boolean result = !pendingTypedObjects.isEmpty();
		pendingTypedObjects.clear();
		return result;
	}

	@Override
	public JsonWriter beginObject() throws IOException {
		// a subtype that is the base type of another factory with the same type field
		for (int i = 1; i < pendingTypedObjects.size(); i++) {
			for (int j = 0; j < i; j++) {
				TypedObject typedObject = pendingTypedObjects.get(j);
				if (typedObject.typeField().equals(pendingTypedObjects.get(i).typeField())) {
					throw new JsonParseException("cannot serialize " + typedObject.label() + ": it already defines a field named '" + typedObject.typeField() + "'");
				}
			}
		}

		super.beginObject();
		depth++;

		if (!pendingTypedObjects.isEmpty()) {
			for (TypedObject pending : pendingTypedObjects) {
				typedObjects.push(new TypedObject(pending.typeField(), pending.label(), depth));
				super.name(pending.typeField());
				super.value(pending.label());
			}
			pendingTypedObjects.clear();
		}
		return this;
	}

	@Override
	public JsonWriter endObject() throws IOException {
		while (!typedObjects.isEmpty() && typedObjects.peek().depth() == depth) {
			typedObjects.pop();
		}
		depth--;
		return super.endObject();
	}

	@Override
	public JsonWriter beginArray() throws IOException {
		if (!pendingTypedObjects.isEmpty()) {
			// the type field would end up in the first object in the array instead
			throw new JsonParseException("cannot serialize " + pendingTypedObjects.get(0).label() + ": it is not written as a JSON object");
		}
		super.beginArray();
		depth++;
		return this;
	}

	@Override
	public JsonWriter endArray() throws IOException {
		depth--;
		return super.endArray();
	}

	@Override
	public JsonWriter name(String name) throws IOException {
		for (TypedObject typedObject : typedObjects) {
			if (typedObject.depth() != depth) {
				break;
			}
			if (typedObject.typeField().equals(name)) {
				throw new JsonParseException("cannot serialize " + typedObject.label() + ": it already defines a field named '" + name + "'");
			}
		}
		return super.name(name);
	}

}
