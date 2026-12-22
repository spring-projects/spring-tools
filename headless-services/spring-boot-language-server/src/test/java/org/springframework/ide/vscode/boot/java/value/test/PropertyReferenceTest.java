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
package org.springframework.ide.vscode.boot.java.value.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.NormalAnnotation;
import org.eclipse.jdt.core.dom.SingleMemberAnnotation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.java.annotations.AnnotationHierarchies;
import org.springframework.ide.vscode.boot.java.utils.CompilationUnitCache;
import org.springframework.ide.vscode.boot.java.value.PropertyReference;
import org.springframework.ide.vscode.boot.kotlin.KotlinTestReader;
import org.springframework.ide.vscode.boot.kotlin.ast.KotlinDomBuilder;
import org.springframework.ide.vscode.boot.kotlin.bindings.KotlinDeclarationIndex;
import org.springframework.ide.vscode.boot.kotlin.bindings.KotlinTypeResolver;
import org.springframework.ide.vscode.boot.kotlin.syntax.KotlinSyntax;
import org.springframework.ide.vscode.commons.maven.java.MavenJavaProject;
import org.springframework.ide.vscode.project.harness.ProjectsHarness;

/**
 * @author Martin Lippert
 */
public class PropertyReferenceTest {

	private MavenJavaProject project;

	@BeforeEach
	void setup() throws Exception {
		project = ProjectsHarness.INSTANCE.mavenProjectAlreadyBuilt("test-spel-annotations");
	}

	/** the references as "key @ source text they are located at" */
	private static List<String> references(CompilationUnit cu, String source) {
		List<String> result = new ArrayList<>();
		cu.accept(new ASTVisitor() {
			@Override
			public boolean visit(SingleMemberAnnotation node) {
				return collect(node);
			}

			@Override
			public boolean visit(NormalAnnotation node) {
				return collect(node);
			}

			private boolean collect(Annotation node) {
				for (PropertyReference reference : PropertyReference.findAll(node)) {
					assertThat(PropertyReference.isSupported(node)).isTrue();
					result.add(reference.key() + " @ " + source.substring(reference.region().getStart(), reference.region().getEnd()));
				}
				return true;
			}
		});
		return result;
	}

	private List<String> references(String annotatedMember) throws Exception {
		String source = """
				package org.test;

				import org.springframework.beans.factory.annotation.Value;
				import org.springframework.boot.autoconfigure.condition.*;
				import org.springframework.cache.annotation.Cacheable;
				import org.springframework.context.event.EventListener;
				import org.springframework.kafka.annotation.KafkaListener;
				import org.springframework.scheduling.annotation.*;
				import org.springframework.security.access.prepost.PreAuthorize;

				class A {
					static final String KEY = "const.key";
					static final String PLACEHOLDER = "${const.key}";

					%s
				}
				""".formatted(annotatedMember);

		String uri = Paths.get(project.getLocationUri()).resolve("src/main/java/org/test/A.java").toUri().toASCIIString();
		return references(CompilationUnitCache.parse2(source.toCharArray(), uri, "A.java", project), source);
	}

	@Test
	void placeholders() throws Exception {
		assertThat(references("@Value(\"${a.b}\") String s;")).containsExactly("a.b @ a.b");
		assertThat(references("@Value(value = \"${a.b:default:x}\") String s;")).containsExactly("a.b @ a.b");
		assertThat(references("@Value(\"https://${a.host}:${ a.port }/\") String s;")).containsExactly("a.host @ a.host", "a.port @ a.port");
	}

	@Test
	void nestedPlaceholders() throws Exception {
		assertThat(references("@Value(\"${a:${b:${c}}}\") String s;")).containsExactly("a @ a", "b @ b", "c @ c");
		// the key around the nested one is not known
		assertThat(references("@Value(\"${a.${b:x}.c}\") String s;")).containsExactly("b @ b");
	}

	@Test
	void noPlaceholders() throws Exception {
		assertThat(references("@Value(\"a.b\") String s;")).isEmpty();
		assertThat(references("@Value(\"${}\") String s;")).isEmpty();
		assertThat(references("@Value(\"${a.b\") String s;")).isEmpty();
		assertThat(references("@Value(\"\\\\${a.b}\") String s;")).isEmpty();
		assertThat(references("@SuppressWarnings(\"${a.b}\") String s;")).isEmpty();
	}

	@Test
	void placeholdersInSpel() throws Exception {
		assertThat(references("@Value(\"#{'${a.b}' matches 'x' ? '${c.d}' : 'none'}\") String s;")).containsExactly("a.b @ a.b", "c.d @ c.d");
		assertThat(references("@Value(\"#{${a.b} + 1}\") int i;")).containsExactly("a.b @ a.b");
		assertThat(references("@Value(\"#{${a:${b}} + 1}\") int i;")).containsExactly("a @ a", "b @ b");
		assertThat(references("@ConditionalOnExpression(\"${a.b} and '${c.d}' == 'x'\") void m() {}")).containsExactly("a.b @ a.b", "c.d @ c.d");
	}

	@Test
	void environmentLookupsInSpel() throws Exception {
		assertThat(references("@Value(\"#{environment['a.b']}\") String s;")).containsExactly("a.b @ a.b");
		assertThat(references("@Value(\"#{environment.getProperty('a.b') ?: 'x'}\") String s;")).containsExactly("a.b @ a.b");
		assertThat(references("@Value(\"#{@bean.call(@environment.getRequiredProperty('a.b'), environment['c.d'].length())}\") String s;"))
				.containsExactly("a.b @ a.b", "c.d @ c.d");
		assertThat(references("@PreAuthorize(\"@environment.getProperty('a.b', 'x') == 'y'\") void m() {}")).containsExactly("a.b @ a.b");
	}

	@Test
	void environmentLookupsNextToPlaceholders() throws Exception {
		assertThat(references("@ConditionalOnExpression(\"${a.b:true} && @environment.getProperty('c.d') == 'x'\") void m() {}"))
				.containsExactly("a.b @ a.b", "c.d @ c.d");
		assertThat(references("@Value(\"#{environment['${a.b}.c']}\") String s;")).containsExactly("a.b @ a.b");
	}

	@Test
	void noEnvironmentLookups() throws Exception {
		assertThat(references("@Value(\"#{environment.activeProfiles[0]}\") String s;")).isEmpty();
		assertThat(references("@Value(\"#{environment[@bean.key]}\") String s;")).isEmpty();
		assertThat(references("@Value(\"#{@bean.environment['a.b']}\") String s;")).isEmpty();
		assertThat(references("@Value(\"#{environment['a.b'}\") String s;")).isEmpty(); // broken
		assertThat(references("@Value(\"environment['a.b']\") String s;")).isEmpty();
	}

	/** Spring doesn't resolve placeholders in attributes that are a SpEL expression as a whole */
	@Test
	void placeholdersInPlainSpelAttributesAreText() throws Exception {
		assertThat(references("@EventListener(condition = \"'${a.b}' == 'x'\") void m(Object event) {}")).isEmpty();
		assertThat(references("@Cacheable(cacheNames = \"c\", key = \"'${a.b}'\") public String m() { return null; }")).isEmpty();
		assertThat(references("@EventListener(condition = \"@environment.getProperty('a.b') == 'x'\") void m(Object event) {}")).containsExactly("a.b @ a.b");
	}

	@Test
	void otherAnnotations() throws Exception {
		assertThat(references("@Scheduled(cron = \"${a.cron}\", zone = \"${a.zone}\") void m() {}")).containsExactly("a.cron @ a.cron", "a.zone @ a.zone");
		assertThat(references("@Async(\"${a.executor}\") void m() {}")).containsExactly("a.executor @ a.executor");
		// listed for placeholders as well as for SpEL, but there is one reference only
		assertThat(references("@KafkaListener(topics = {\"${a.topic}\", \"plain\", \"#{'${b.topic}'}\"}) void m() {}"))
				.containsExactly("a.topic @ a.topic", "b.topic @ b.topic");
	}

	@Test
	void composedAnnotation() throws Exception {
		assertThat(references("@Value(\"#{'${a.b}'}\") @interface MyValue {}")).containsExactly("a.b @ a.b");
	}

	@Test
	void conditionalOnProperty() throws Exception {
		assertThat(references("@ConditionalOnProperty(\"a.b\") void m() {}")).containsExactly("a.b @ a.b");
		assertThat(references("@ConditionalOnProperty(value = {\"a\", \"b\"}, havingValue = \"x\") void m() {}")).containsExactly("a @ a", "b @ b");
		assertThat(references("@ConditionalOnProperty(prefix = \"p\", name = \"a\") void m() {}")).containsExactly("p.a @ a");
		assertThat(references("@ConditionalOnProperty(prefix = \"p.\", name = \"a\") void m() {}")).containsExactly("p.a @ a");
		// the attributes of a composed annotation are its own
		assertThat(references("@ConditionalOnProperty(\"a.b\") @interface MyCondition { String value(); } @MyCondition(\"c\") void m() {}"))
				.containsExactly("a.b @ a.b");
	}

	@Test
	void locations() throws Exception {
		assertThat(references("@Value(\"\\t\\\"${a.b}\") String s;")).containsExactly("a.b @ a.b");
		assertThat(references("@Value(\"x\" + \"${a.b}\") String s;")).containsExactly("a.b @ a.b");
		assertThat(references("@Value(\"${a.\" + \"b}\") String s;")).containsExactly("a.b @ a.\" + \"b");
		assertThat(references("@Value(PLACEHOLDER) String s;")).containsExactly("const.key @ PLACEHOLDER");
		assertThat(references("@Value(A.PLACEHOLDER) String s;")).containsExactly("const.key @ PLACEHOLDER");
		assertThat(references("@Value(\"${\" + KEY + \"}\") String s;")).containsExactly("const.key @ ${\" + KEY + \"}");
		assertThat(references("@Value(\"\"\"\n\t\t\t#{\n\t\t\t  '${a.b}'\n\t\t\t}\"\"\") String s;")).containsExactly("a.b @ a.b");
	}

	@Test
	void kotlin() throws Exception {
		String source = """
				package org.test

				import org.springframework.beans.factory.annotation.Value

				const val KEY = "const.key"

				class A {
					@Value("#{environment['a.b']}")
					lateinit var a: String

					@Value("\\${c.d}")
					lateinit var b: String

					@Value("\\${" + KEY + "}")
					lateinit var c: String
				}
				""";
		KotlinSyntax.File file = KotlinTestReader.reader().read("A.kt", source);
		KotlinDeclarationIndex declarations = new KotlinDeclarationIndex();
		declarations.put("file:///A.kt", file);
		CompilationUnit cu = new KotlinDomBuilder().build(file, new KotlinTypeResolver(project.getIndex(), declarations)).compilationUnit();
		AnnotationHierarchies.set(cu, new AnnotationHierarchies());

		assertThat(references(cu, source)).containsExactly(
				"a.b @ a.b",
				// not the text the Kotlin source contains, so located at the expression
				"c.d @ \"\\${c.d}\"",
				"const.key @ \"\\${\" + KEY + \"}\"");
	}

}
