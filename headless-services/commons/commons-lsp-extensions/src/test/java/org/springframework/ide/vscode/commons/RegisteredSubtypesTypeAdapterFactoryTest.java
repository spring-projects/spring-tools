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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.Test;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

/**
 * The factory reads and writes the same JSON with all readers and writers - via a tree with plain ones, straight from
 * and to the stream with {@link RegisteredSubtypesJsonReader} and {@link RegisteredSubtypesJsonWriter}.
 *
 * @author Martin Lippert
 */
class RegisteredSubtypesTypeAdapterFactoryTest {

	interface Shape {
	}

	record Circle(double radius, String label) implements Shape {
	}

	static class Group implements Shape {
		String name;
		List<Shape> shapes;
		Map<String, Shape> named;
		Map<Integer, String> numbered; // non-string keys: Gson promotes the field names to values for these
		Shape single;
		Shape none;
		long[] numbers;

		@Override
		public boolean equals(Object o) {
			return o instanceof Group g && Objects.equals(name, g.name) && Objects.equals(shapes, g.shapes) && Objects.equals(named, g.named)
					&& Objects.equals(numbered, g.numbered) && Objects.equals(single, g.single) && Objects.equals(none, g.none)
					&& Arrays.equals(numbers, g.numbers);
		}

		@Override
		public int hashCode() {
			return Objects.hash(name, shapes);
		}
	}

	/** has its own (tree-based) serializer and deserializer, used by the factory as the adapter of the subtype */
	record Custom(String value) implements Shape {
	}

	/** has a field whose adapter records the readers and writers it gets */
	record Probed(Probe probe) implements Shape {
	}

	static final class Probe {
		static final List<Class<?>> readers = new ArrayList<>();
		static final List<Class<?>> writers = new ArrayList<>();
	}

	/** defines a field named like the type field */
	record Clashing(String type) implements Shape {
	}

	/** isn't written as a JSON object */
	record Primitive(String value) implements Shape {
	}

	/** is written as an array of objects */
	record Listed(String value) implements Shape {
	}

	/**
	 * The base type of another factory, too. Like for Custom, this applies only to values read and written as a Shape
	 * directly: for fields and elements, Gson uses the adapter registered for the runtime type instead.
	 */
	record Square(double side) implements Shape {
	}

	/** the base type of another factory with the same type field */
	record Hexagon(double side) implements Shape {
	}

	/** has no fields */
	record Empty() implements Shape {
	}

	/** its adapter skips the object */
	record Skipped() implements Shape {
	}

	// registered first: Gson asks the factories registered last first, and the factory for Shape asks the ones after it for its subtypes
	private static final Gson GSON = new GsonBuilder()
			.registerTypeAdapter(Custom.class, new CustomAdapter())
			.registerTypeAdapter(Primitive.class, new PrimitiveAdapter().nullSafe())
			.registerTypeAdapter(Listed.class, new ListedAdapter().nullSafe())
			.registerTypeAdapter(Probe.class, new ProbeAdapter())
			.registerTypeAdapter(Skipped.class, new SkippingAdapter())
			.registerTypeAdapterFactory(RegisteredSubtypesTypeAdapterFactory.of(Square.class, "kind")
					.registerSubtype(Square.class, "square"))
			.registerTypeAdapterFactory(RegisteredSubtypesTypeAdapterFactory.of(Hexagon.class, "type")
					.registerSubtype(Hexagon.class, "hexagon"))
			.registerTypeAdapterFactory(RegisteredSubtypesTypeAdapterFactory.of(Shape.class, "type")
					.registerSubtype(Circle.class, "circle")
					.registerSubtype(Group.class, "group")
					.registerSubtype(Custom.class, "custom")
					.registerSubtype(Clashing.class, "clashing")
					.registerSubtype(Primitive.class, "primitive")
					.registerSubtype(Listed.class, "listed")
					.registerSubtype(Probed.class, "probed")
					.registerSubtype(Square.class, "polygon")
					.registerSubtype(Hexagon.class, "six-sided")
					.registerSubtype(Empty.class, "empty")
					.registerSubtype(Skipped.class, "skipped"))
			.create();

	@Test
	void writesTheSameJsonAsViaTree() throws Exception {
		Group group = group();

		String viaTree = GSON.toJson(group, Shape.class);
		assertTrue(viaTree.startsWith("{\"type\":\"group\",\"name\":\"outer\",\"shapes\":[{\"type\":\"circle\",\"radius\":1.0,"), viaTree);

		assertEquals(viaTree, writeStreaming(group));
	}

	@Test
	void readsTheSameObjectsAsViaTree() throws Exception {
		Group group = group();
		String json = GSON.toJson(group, Shape.class);

		assertEquals(group, GSON.fromJson(json, Shape.class));
		assertEquals(group, readStreaming(json));
	}

	@Test
	void streamsNestedSubtypesWithoutTree() throws Exception {
		Group inner = new Group();
		inner.shapes = List.of(new Probed(new Probe()));
		Group outer = new Group();
		outer.shapes = List.of(inner);

		Probe.writers.clear();
		String json = writeStreaming(outer);
		assertEquals(List.of(RegisteredSubtypesJsonWriter.class), Probe.writers);

		Probe.readers.clear();
		readStreaming(json);
		assertEquals(List.of(RegisteredSubtypesJsonReader.class), Probe.readers);

		// plain readers and writers: via trees
		Probe.writers.clear();
		assertEquals(json, GSON.toJson(outer, Shape.class));
		assertTrue(Probe.writers.get(0) != RegisteredSubtypesJsonWriter.class && Probe.writers.get(0) != JsonWriter.class, Probe.writers.toString());

		Probe.readers.clear();
		GSON.fromJson(json, Shape.class);
		assertTrue(Probe.readers.get(0) != RegisteredSubtypesJsonReader.class && Probe.readers.get(0) != JsonReader.class, Probe.readers.toString());
	}

	@Test
	void writesAndReadsTheSameJsonAsViaTreeWithOtherSettings() throws Exception {
		Group group = group();

		Gson serializeNulls = GSON.newBuilder().serializeNulls().create();
		Gson notHtmlSafe = GSON.newBuilder().disableHtmlEscaping().create();
		Gson both = GSON.newBuilder().serializeNulls().disableHtmlEscaping().create();

		assertTrue(serializeNulls.toJson(group, Shape.class).contains("\"none\":null"));
		assertTrue(notHtmlSafe.toJson(group, Shape.class).contains("<small> & 'round'"));

		for (Gson gson : List.of(serializeNulls, notHtmlSafe, both)) {
			String viaTree = gson.toJson(group, Shape.class);
			assertEquals(viaTree, writeStreaming(gson, group));
			assertEquals(group, readStreaming(gson, viaTree));
		}
	}

	@Test
	void readsObjectsWhoseTypeFieldDoesNotComeFirst() throws Exception {
		String json = "{\"name\":\"g\",\"shapes\":[{\"radius\":2.0,\"type\":\"circle\"},{\"type\":\"circle\",\"radius\":3.0}],\"type\":\"group\","
				+ "\"single\":{\"label\":\"x\",\"radius\":4.0,\"type\":\"circle\"}}";

		Group expected = new Group();
		expected.name = "g";
		expected.shapes = List.of(new Circle(2.0, null), new Circle(3.0, null));
		expected.single = new Circle(4.0, "x");

		assertEquals(expected, GSON.fromJson(json, Shape.class));
		assertEquals(expected, readStreaming(json));
	}

	@Test
	void writesAndReadsSubtypesWithTheirOwnTreeBasedAdapter() throws Exception {
		Custom custom = new Custom("x");

		String viaTree = GSON.toJson(custom, Shape.class);
		assertEquals("{\"type\":\"custom\",\"custom-value\":\"x\"}", viaTree);
		assertEquals(viaTree, writeStreaming(custom));

		assertEquals(custom, GSON.fromJson(viaTree, Shape.class));
		assertEquals(custom, readStreaming(viaTree));
	}

	@Test
	void writesAndReadsTypeFieldsOfNestedFactories() throws Exception {
		Square square = new Square(2.0);

		String viaTree = GSON.toJson(square, Shape.class);
		assertEquals("{\"type\":\"polygon\",\"kind\":\"square\",\"side\":2.0}", viaTree);
		assertEquals(viaTree, writeStreaming(square));

		assertEquals(square, GSON.fromJson(viaTree, Shape.class));
		assertEquals(square, readStreaming(viaTree));
	}

	@Test
	void readsTypeFieldsOfNestedFactoriesInAnyOrder() throws Exception {
		for (String json : List.of("{\"kind\":\"square\",\"type\":\"polygon\",\"side\":2.0}", "{\"type\":\"polygon\",\"side\":2.0,\"kind\":\"square\"}",
				"{\"side\":2.0,\"kind\":\"square\",\"type\":\"polygon\"}")) {
			assertEquals(new Square(2.0), GSON.fromJson(json, Shape.class), json);
			assertEquals(new Square(2.0), readStreaming(json), json);
		}
	}

	@Test
	void writesAndReadsSubtypesWithoutFields() throws Exception {
		String viaTree = GSON.toJson(new Empty(), Shape.class);
		assertEquals("{\"type\":\"empty\"}", viaTree);
		assertEquals(viaTree, writeStreaming(new Empty()));

		assertEquals(new Empty(), GSON.fromJson(viaTree, Shape.class));
		assertEquals(new Empty(), readStreaming(viaTree));
	}

	@Test
	void readsSubtypesWhoseAdapterSkipsTheObject() throws Exception {
		String json = "{\"type\":\"group\",\"shapes\":[{\"type\":\"skipped\",\"a\":{\"b\":[1,{\"type\":\"circle\"}]}},{\"type\":\"circle\",\"radius\":1.0}]}";

		Group expected = new Group();
		expected.shapes = List.of(new Skipped(), new Circle(1.0, null));

		assertEquals(expected, GSON.fromJson(json, Shape.class));
		assertEquals(expected, readStreaming(json));
	}

	@Test
	void skipsUnknownFields() throws Exception {
		String json = "{\"type\":\"circle\",\"unknown\":{\"type\":\"group\",\"a\":[1,2]},\"radius\":5.0}";
		assertEquals(new Circle(5.0, null), GSON.fromJson(json, Shape.class));
		assertEquals(new Circle(5.0, null), readStreaming(json));
	}

	@Test
	void readsAndWritesNull() throws Exception {
		assertEquals("null", writeStreaming(null));
		assertEquals(null, readStreaming("null"));
	}

	@Test
	void rejectsUnknownTypes() throws Exception {
		String json = "{\"type\":\"triangle\",\"radius\":1.0}";
		assertThrows(JsonParseException.class, () -> GSON.fromJson(json, Shape.class));
		assertThrows(JsonParseException.class, () -> readStreaming(json));
	}

	@Test
	void rejectsObjectsWithoutTypeField() throws Exception {
		for (String json : List.of("{}", "{\"radius\":1.0}")) {
			assertThrows(JsonParseException.class, () -> GSON.fromJson(json, Shape.class), json);
			assertThrows(JsonParseException.class, () -> readStreaming(json), json);
		}
	}

	@Test
	void rejectsSubtypesWithFieldNamedLikeTheTypeField() throws Exception {
		Clashing clashing = new Clashing("x");
		assertThrows(JsonParseException.class, () -> GSON.toJson(clashing, Shape.class));
		assertThrows(JsonParseException.class, () -> writeStreaming(clashing));
	}

	@Test
	void rejectsSubtypesOfNestedFactoriesWithTheSameTypeField() throws Exception {
		Hexagon hexagon = new Hexagon(1.0);
		assertThrows(JsonParseException.class, () -> GSON.toJson(hexagon, Shape.class));
		assertThrows(JsonParseException.class, () -> writeStreaming(hexagon));
	}

	@Test
	void rejectsSubtypesNotWrittenAsObjects() throws Exception {
		Primitive primitive = new Primitive("x");
		assertThrows(IllegalStateException.class, () -> GSON.toJson(primitive, Shape.class));
		assertThrows(JsonParseException.class, () -> writeStreaming(primitive));

		String json = "{\"type\":\"primitive\",\"value\":\"x\"}";
		assertThrows(JsonParseException.class, () -> GSON.fromJson(json, Shape.class));
		assertThrows(JsonParseException.class, () -> readStreaming(json));
	}

	@Test
	void rejectsSubtypesWrittenAsArrays() throws Exception {
		// not with the type field in the first object in the array
		Listed listed = new Listed("x");
		assertThrows(IllegalStateException.class, () -> GSON.toJson(listed, Shape.class));
		assertThrows(JsonParseException.class, () -> writeStreaming(listed));

		String json = "{\"type\":\"listed\",\"value\":\"x\"}";
		assertThrows(JsonParseException.class, () -> GSON.fromJson(json, Shape.class));
		assertThrows(JsonParseException.class, () -> readStreaming(json));
	}

	@Test
	void writesNextObjectWithoutTypeFieldOfSubtypeThatFailed() throws Exception {
		StringWriter result = new StringWriter();
		JsonWriter writer = new RegisteredSubtypesJsonWriter(result);
		writer.beginArray();
		assertThrows(JsonParseException.class, () -> GSON.toJson(new Listed("x"), Shape.class, writer));

		writer.beginObject().name("next").value(true).endObject();
		writer.endArray();
		assertEquals("[{\"next\":true}]", result.toString());
	}

	@Test
	void skipsResumedObject() throws Exception {
		RegisteredSubtypesJsonReader reader = new RegisteredSubtypesJsonReader(new StringReader("[{\"type\":\"circle\",\"radius\":1.0,\"label\":{\"a\":1}},2]"));
		reader.beginArray();
		reader.beginObject();
		reader.nextName();
		reader.nextString();
		reader.resumeObject();
		assertEquals(JsonToken.BEGIN_OBJECT, reader.peek());
		assertThrows(IllegalStateException.class, reader::nextName, "the resumed object has to be begun first");

		reader.skipValue();
		assertEquals(2, reader.nextInt());
		reader.endArray();
		assertEquals(JsonToken.END_DOCUMENT, reader.peek());
	}

	private static Group group() {
		Group inner = new Group();
		inner.name = "inner";
		inner.shapes = new ArrayList<>(Arrays.asList(new Circle(0.5, "<small> & 'round'"), null));

		Group group = new Group();
		group.name = "outer";
		group.shapes = List.of(new Circle(1.0, "one"), inner);
		group.named = new LinkedHashMap<>(Map.of("c", new Circle(3.0, null)));
		group.numbered = new LinkedHashMap<>(Map.of(7, "seven"));
		group.single = new Circle(4.0, "four");
		group.numbers = new long[] {1, 2, 3};
		return group;
	}

	private static String writeStreaming(Shape shape) throws IOException {
		return writeStreaming(GSON, shape);
	}

	private static String writeStreaming(Gson gson, Shape shape) throws IOException {
		StringWriter result = new StringWriter();
		JsonWriter writer = new RegisteredSubtypesJsonWriter(result);
		gson.toJson(shape, Shape.class, writer);
		writer.flush();
		return result.toString();
	}

	private static Shape readStreaming(String json) throws IOException {
		return readStreaming(GSON, json);
	}

	private static Shape readStreaming(Gson gson, String json) throws IOException {
		JsonReader reader = new RegisteredSubtypesJsonReader(new StringReader(json));
		Shape result = gson.fromJson(reader, Shape.class);
		assertEquals(JsonToken.END_DOCUMENT, reader.peek(), "read completely");
		return result;
	}

	static class CustomAdapter implements JsonSerializer<Custom>, JsonDeserializer<Custom> {

		@Override
		public JsonElement serialize(Custom src, Type typeOfSrc, JsonSerializationContext context) {
			JsonObject result = new JsonObject();
			result.addProperty("custom-value", src.value());
			return result;
		}

		@Override
		public Custom deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
			return new Custom(json.getAsJsonObject().get("custom-value").getAsString());
		}
	}

	static class ProbeAdapter extends TypeAdapter<Probe> {

		@Override
		public void write(JsonWriter out, Probe value) throws IOException {
			Probe.writers.add(out.getClass());
			out.value("probe");
		}

		@Override
		public Probe read(JsonReader in) throws IOException {
			Probe.readers.add(in.getClass());
			in.nextString();
			return new Probe();
		}
	}

	static class SkippingAdapter extends TypeAdapter<Skipped> {

		@Override
		public void write(JsonWriter out, Skipped value) throws IOException {
			out.beginObject().endObject();
		}

		@Override
		public Skipped read(JsonReader in) throws IOException {
			in.skipValue();
			return new Skipped();
		}
	}

	static class ListedAdapter extends TypeAdapter<Listed> {

		@Override
		public void write(JsonWriter out, Listed value) throws IOException {
			out.beginArray();
			out.beginObject();
			out.name("value").value(value.value());
			out.endObject();
			out.endArray();
		}

		@Override
		public Listed read(JsonReader in) throws IOException {
			in.beginArray();
			in.beginObject();
			in.nextName();
			Listed listed = new Listed(in.nextString());
			in.endObject();
			in.endArray();
			return listed;
		}
	}

	static class PrimitiveAdapter extends TypeAdapter<Primitive> {

		@Override
		public void write(JsonWriter out, Primitive value) throws IOException {
			out.value(value.value());
		}

		@Override
		public Primitive read(JsonReader in) throws IOException {
			return new Primitive(in.nextString());
		}
	}

}
