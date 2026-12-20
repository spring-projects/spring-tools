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
import java.io.Reader;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

/**
 * A {@link JsonReader} with which {@link RegisteredSubtypesTypeAdapterFactory} reads the registered subtypes straight
 * from the stream. With any other reader, the factory first reads every object of a subtype into a
 * {@link com.google.gson.JsonElement} tree, to find out which subtype it is.
 *
 * <p>The factory expects the type field to be the first field of the object, the way it writes it. It reads the
 * beginning of the object and the type field, and then {@link #resumeObject() resumes} the object for the adapter of the
 * subtype: this reader reports the beginning of an object to that adapter once more - the next {@link #peek()} returns
 * {@link JsonToken#BEGIN_OBJECT} and the next {@link #beginObject()} consumes nothing - and the adapter reads the
 * remaining fields. Objects whose type field doesn't come first are read via a tree, as with other readers.
 *
 * <p>Different from wrapping a reader, this is the reader that parses the input, so that Gson-internal access to its
 * state (e.g. when reading a map) keeps working.
 *
 * @author Martin Lippert
 */
public class RegisteredSubtypesJsonReader extends JsonReader {

	private boolean objectResumed;

	public RegisteredSubtypesJsonReader(Reader in) {
		super(in);
	}

	/**
	 * Reports the beginning of an object once more: the one whose beginning and type field have just been read.
	 */
	void resumeObject() {
		this.objectResumed = true;
	}

	/**
	 * Whether the resumed object hasn't been begun again yet. Resets that state.
	 */
	boolean endResumedObject() {
		boolean result = objectResumed;
		this.objectResumed = false;
		return result;
	}

	@Override
	public JsonToken peek() throws IOException {
		return objectResumed ? JsonToken.BEGIN_OBJECT : super.peek();
	}

	@Override
	public void beginObject() throws IOException {
		if (objectResumed) {
			objectResumed = false;
		}
		else {
			super.beginObject();
		}
	}

	@Override
	public void skipValue() throws IOException {
		if (objectResumed) {
			objectResumed = false;
			while (hasNext()) {
				nextName();
				skipValue();
			}
			endObject();
		}
		else {
			super.skipValue();
		}
	}

	//
	// everything else would read past the beginning of the resumed object
	//

	@Override
	public void beginArray() throws IOException {
		checkNotResumed();
		super.beginArray();
	}

	@Override
	public void endArray() throws IOException {
		checkNotResumed();
		super.endArray();
	}

	@Override
	public void endObject() throws IOException {
		checkNotResumed();
		super.endObject();
	}

	@Override
	public boolean hasNext() throws IOException {
		checkNotResumed();
		return super.hasNext();
	}

	@Override
	public String nextName() throws IOException {
		checkNotResumed();
		return super.nextName();
	}

	@Override
	public String nextString() throws IOException {
		checkNotResumed();
		return super.nextString();
	}

	@Override
	public boolean nextBoolean() throws IOException {
		checkNotResumed();
		return super.nextBoolean();
	}

	@Override
	public void nextNull() throws IOException {
		checkNotResumed();
		super.nextNull();
	}

	@Override
	public double nextDouble() throws IOException {
		checkNotResumed();
		return super.nextDouble();
	}

	@Override
	public long nextLong() throws IOException {
		checkNotResumed();
		return super.nextLong();
	}

	@Override
	public int nextInt() throws IOException {
		checkNotResumed();
		return super.nextInt();
	}

	private void checkNotResumed() {
		if (objectResumed) {
			throw new IllegalStateException("Expected the resumed object to be begun first at path " + getPath());
		}
	}

}
