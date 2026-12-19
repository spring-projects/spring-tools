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

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.ide.vscode.boot.kotlin.KotlinTestReader;
import org.springframework.ide.vscode.boot.kotlin.syntax.KotlinSyntax;

/**
 * @author Martin Lippert
 */
public class KotlinDeclarationIndexTest {

	private static KotlinSyntax.File read(String source) {
		return KotlinTestReader.reader().read("Test.kt", source);
	}

	private static final String MAIN = """
			package a

			const val PATH = "/main"

			class Config {
				class Nested
			}

			class OnlyInMain
			""";

	private static final String TEST = """
			package a

			const val PATH = "/test"

			class Config {
				class Nested
			}
			""";

	@Test
	void aClassThatTwoFilesDeclareIsStillFoundWhenTheLaterFileIsRemoved() {
		KotlinSyntax.File main = read(MAIN);
		KotlinDeclarationIndex index = new KotlinDeclarationIndex();
		index.put("main.kt", main);
		index.put("test.kt", read(TEST));

		assertThat(index.remove("test.kt")).isTrue();

		assertThat(index.find("a.Config").file()).isSameAs(main);
		assertThat(index.find("a.Config$Nested").file()).isSameAs(main);
		assertThat(index.find("a.OnlyInMain")).isNotNull();
		assertThat(index.findTopLevelConstant("a", "PATH").file()).isSameAs(main);
		assertThat(index.files()).containsExactly("main.kt");

		assertThat(index.remove("main.kt")).isTrue();
		assertThat(index.find("a.Config")).isNull();
		assertThat(index.find("a.Config$Nested")).isNull();
		assertThat(index.findTopLevelConstant("a", "PATH")).isNull();
		assertThat(index.all()).isEmpty();
	}

	@Test
	void aClassThatTwoFilesDeclareIsStillFoundWhenTheEarlierFileIsRemoved() {
		KotlinSyntax.File test = read(TEST);
		KotlinDeclarationIndex index = new KotlinDeclarationIndex();
		index.put("main.kt", read(MAIN));
		index.put("test.kt", test);

		index.remove("main.kt");

		assertThat(index.find("a.Config").file()).isSameAs(test);
		assertThat(index.find("a.OnlyInMain")).isNull();
		assertThat(index.findTopLevelConstant("a", "PATH").file()).isSameAs(test);

		index.remove("test.kt");
		assertThat(index.find("a.Config")).isNull();
		assertThat(index.all()).isEmpty();
	}

	@Test
	void aFileThatIsPutAgainReplacesWhatItDeclaredBefore() {
		KotlinDeclarationIndex index = new KotlinDeclarationIndex();
		index.put("main.kt", read(MAIN));
		index.put("test.kt", read(TEST));

		// saved again, the class is gone from the test file
		index.put("test.kt", read("package a\n\nclass Other\n"));

		assertThat(index.find("a.Config")).isNotNull();
		assertThat(index.find("a.Other")).isNotNull();
		assertThat(index.findTopLevelConstant("a", "PATH").constant().value()).isEqualTo(new KotlinSyntax.StringValue("/main"));

		index.remove("main.kt");
		assertThat(index.find("a.Config")).isNull();
		assertThat(index.find("a.Other")).isNotNull();
	}

	@Test
	void aFileThatDeclaresNothingIsStillAFileOfTheIndex() {
		KotlinDeclarationIndex index = new KotlinDeclarationIndex();
		index.put("empty.kt", read("package a\n"));

		assertThat(index.files()).containsExactly("empty.kt");
		assertThat(index.remove("empty.kt")).isTrue();
		assertThat(index.remove("empty.kt")).isFalse();
		assertThat(index.files()).isEmpty();
	}

}
