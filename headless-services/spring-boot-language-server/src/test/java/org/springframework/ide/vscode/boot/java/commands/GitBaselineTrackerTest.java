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
package org.springframework.ide.vscode.boot.java.commands;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Repository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.ide.vscode.boot.app.BootJavaConfig;
import org.springframework.ide.vscode.boot.app.SpringSymbolIndex;
import org.springframework.ide.vscode.boot.java.commands.StructureSnapshotStore.StructureSnapshot;
import org.springframework.ide.vscode.boot.java.handlers.SpringComponentIndexer;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexer;
import org.springframework.ide.vscode.boot.java.utils.SpringIndexerJava;
import org.springframework.ide.vscode.boot.java.utils.SymbolHandler;
import org.springframework.ide.vscode.boot.kotlin.SpringIndexerKotlin;
import org.springframework.ide.vscode.commons.java.IClasspath;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.languageserver.util.SimpleLanguageServer;
import org.springframework.ide.vscode.commons.protocol.java.Classpath.CPE;

/**
 * @author Martin Lippert
 */
public class GitBaselineTrackerTest {

	private static final String DISABLE_PROPERTY = "disable-structure-git-baseline";

	private String originalDisableProperty;

	@BeforeEach
	void resetSystemProperty() {
		// other test classes (e.g. IndexerTestConf) may already have this set for the whole JVM
		// fork via a static initializer, which doesn't re-run - so it may already be "true" here,
		// which would defeat every test in this class except the one that wants it disabled.
		// Force a known, enabled starting point for every test, and restore whatever was actually
		// there afterward, rather than clear()ing it permanently for the rest of the fork.
		originalDisableProperty = System.getProperty(DISABLE_PROPERTY);
		System.clearProperty(DISABLE_PROPERTY);
	}

	@AfterEach
	void restoreSystemProperty() {
		if (originalDisableProperty == null) {
			System.clearProperty(DISABLE_PROPERTY);
		} else {
			System.setProperty(DISABLE_PROPERTY, originalDisableProperty);
		}
	}

	@Test
	void capturesNothingForAProjectOpenedWithPendingSourceChanges(@TempDir Path dir) throws Exception {
		commit(dir, "Sample.java", "class Sample {}");
		writeWithoutCommitting(dir, "Sample.java", "class Sample { void added() {} }");

		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);

		// a baseline captured now would contain the pending change and hide it from every later
		// diff, so there must be no baseline at all until the next commit
		assertThat(baselines.captureCount(project)).isZero();
		assertThat(baselines.capturedCommitShaOf(project)).isEmpty();
	}

	@Test
	void capturesOnceThePendingSourceChangesAreCommitted(@TempDir Path dir) throws Exception {
		commit(dir, "Sample.java", "class Sample {}");
		writeWithoutCommitting(dir, "Sample.java", "class Sample { void added() {} }");

		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);
		assertThat(baselines.captureCount(project)).isZero();

		commit(dir, "Sample.java", "class Sample { void added() {} }");
		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isEqualTo(1);
		assertThat(baselines.capturedCommitShaOf(project)).isPresent();
	}

	@Test
	void capturesWhenOnlyStructurallyIrrelevantFilesArePending(@TempDir Path dir) throws Exception {
		commit(dir, "initial content");
		// an edited text file and an untracked note cannot move a node in the logical structure,
		// so they must not keep the project from ever getting a baseline
		writeWithoutCommitting(dir, "content.txt", "edited outside of any source file");
		writeWithoutCommitting(dir, "NOTES.md", "scratch notes");

		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isEqualTo(1);
	}

	@Test
	void capturesWhenOnlyFilesOutsideTheProjectArePending(@TempDir Path dir) throws Exception {
		// one repository, several projects (a monorepo, a multi-module build): pending Java changes
		// in a sibling say nothing about whether *this* project matches its commit, and must not
		// keep it from ever getting a baseline
		Files.createDirectories(dir.resolve("my-project/src"));
		Files.createDirectories(dir.resolve("sibling-project/src"));
		Files.writeString(dir.resolve("my-project/src/App.java"), "class App {}");
		Files.writeString(dir.resolve("sibling-project/src/Other.java"), "class Other {}");
		commitEverything(dir, "initial");

		writeWithoutCommitting(dir, "sibling-project/src/Other.java", "class Other { void added() {} }");

		IJavaProject project = projectAt(dir.resolve("my-project"));
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isEqualTo(1);
	}

	@Test
	void capturesNothingWhenTheProjectsOwnSourcesArePendingInAMultiProjectRepository(@TempDir Path dir) throws Exception {
		// the flip side of the test above: scoping to the project must not lose track of the
		// project's *own* pending changes when it lives in a subdirectory
		Files.createDirectories(dir.resolve("my-project/src"));
		Files.writeString(dir.resolve("my-project/src/App.java"), "class App {}");
		commitEverything(dir, "initial");

		writeWithoutCommitting(dir, "my-project/src/App.java", "class App { void added() {} }");

		IJavaProject project = projectAt(dir.resolve("my-project"));
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isZero();
	}

	@Test
	void capturesNothingForAnUntrackedSourceFile(@TempDir Path dir) throws Exception {
		commit(dir, "initial content");
		writeWithoutCommitting(dir, "BrandNew.java", "class BrandNew {}");

		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isZero();
	}

	@Test
	void capturesNothingForPendingKotlinChangesWhileTheKotlinSupportIsOn(@TempDir Path dir) throws Exception {
		commit(dir, "Sample.kt", "class Sample");
		writeWithoutCommitting(dir, "Sample.kt", "class Sample { fun added() {} }");
		writeWithoutCommitting(dir, "BrandNew.kt", "class BrandNew");

		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = trackerWithKotlinIndexer(project, baselines, true);

		tracker.syncBaselineWithGit(project);

		// the Kotlin sources are indexed like the Java ones, so a baseline captured now would hide
		// the pending changes from every later diff
		assertThat(baselines.captureCount(project)).isZero();
	}

	@Test
	void capturesWithPendingKotlinChangesWhileTheKotlinSupportIsOff(@TempDir Path dir) throws Exception {
		commit(dir, "Sample.kt", "class Sample");
		writeWithoutCommitting(dir, "Sample.kt", "class Sample { fun added() {} }");

		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = trackerWithKotlinIndexer(project, baselines, false);

		tracker.syncBaselineWithGit(project);

		// Kotlin sources are not indexed then, they cannot move a node in the logical structure
		assertThat(baselines.captureCount(project)).isEqualTo(1);
	}

	@Test
	void leavesAManualSnapshotAloneWhileChangesArePending(@TempDir Path dir) throws Exception {
		commit(dir, "Sample.java", "class Sample {}");

		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		writeWithoutCommitting(dir, "Sample.java", "class Sample { void added() {} }");

		// what a manual capture leaves behind: a snapshot with no commit information, because it
		// was taken over uncommitted work and so represents no commit
		baselines.captureBaseline(project, null, null);

		tracker.syncBaselineWithGit(project);
		assertThat(baselines.captureCount(project)).isEqualTo(1);

		// ... and the git-driven model takes over again at the next commit
		commit(dir, "Sample.java", "class Sample { void added() {} }");
		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isEqualTo(2);
		assertThat(baselines.capturedCommitShaOf(project)).isPresent();
	}

	@Test
	void doesNotRecaptureACommitItAlreadyHasAfterAManualSnapshot(@TempDir Path dir) throws Exception {
		commit(dir, "Sample.java", "class Sample {}");

		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);
		assertThat(baselines.captureCount(project)).isEqualTo(1);

		// a manual snapshot on a clean tree must not look like "this commit has no baseline yet",
		// or the very next tick would capture a duplicate and displace the manual one
		baselines.captureBaseline(project, null, null);
		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isEqualTo(2);
	}

	@SuppressWarnings("unchecked")
	@Test
	void pollCapturesForEveryOpenProjectOnceItsInitialIndexingHasCompleted(@TempDir Path dir) throws Exception {
		commit(dir, "initial content");
		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();

		JavaProjectFinder projectFinder = mock(JavaProjectFinder.class);
		doReturn(List.of(project)).when(projectFinder).all();

		SpringSymbolIndex symbolIndex = settledIndex();
		ArgumentCaptor<Consumer<Set<String>>> listenerCaptor = ArgumentCaptor.forClass(Consumer.class);

		BootJavaConfig config = mock(BootJavaConfig.class);
		when(config.isStructureGitBaselineEnabled()).thenReturn(true);

		GitBaselineTracker tracker = new GitBaselineTracker(projectFinder, symbolIndex, config, baselines,
				new WorkingTreeStatus.IndexRelevant(indexWithRealJavaIndexerPredicate()));
		verify(symbolIndex).onUpdate(listenerCaptor.capture());

		// simulates the project's initial indexing having completed, which is what makes the poll
		// trustworthy for it in the first place - see GitBaselineTracker's class doc
		listenerCaptor.getValue().accept(Set.of(project.getElementName()));
		assertThat(baselines.captureCount(project)).isEqualTo(1);

		// a further commit changes no file and so triggers no index update - the poll is what
		// notices it
		commit(dir, "changed content");
		tracker.pollForCommits();

		assertThat(baselines.captureCount(project)).isEqualTo(2);
	}

	@Test
	void pollDoesNotCaptureBeforeTheProjectsInitialIndexingHasCompleted(@TempDir Path dir) throws Exception {
		commit(dir, "initial content");
		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		// the working tree is clean, but no index update for this project has been observed yet -
		// e.g. it was just opened and its initial scan is still running. A poll tick right now must
		// not capture whatever incomplete tree can be built for it, since that would become the
		// permanent baseline for this commit (see the bug this guards against in GitBaselineTracker's
		// class doc)
		tracker.pollForCommits();

		assertThat(baselines.captureCount(project)).isZero();
	}

	@SuppressWarnings("unchecked")
	@Test
	void pollCapturesOnlyOnceTheIndexHasWorkedOffWhatItHadQueued(@TempDir Path dir) throws Exception {
		commit(dir, "initial content");
		IJavaProject project = projectAt(dir);

		AtomicBoolean indexSettled = new AtomicBoolean();
		AtomicReference<Boolean> indexSettledAtCapture = new AtomicReference<>();
		FakeBaselineAccess baselines = new FakeBaselineAccess() {
			@Override
			public StructureSnapshot captureBaseline(IJavaProject project, String commitSha, String commitMessage) {
				indexSettledAtCapture.set(indexSettled.get());
				return super.captureBaseline(project, commitSha, commitMessage);
			}
		};

		JavaProjectFinder projectFinder = mock(JavaProjectFinder.class);
		doReturn(List.of(project)).when(projectFinder).all();

		SpringSymbolIndex symbolIndex = mock(SpringSymbolIndex.class);
		// stands in for indexing that is queued but not done yet: the index only reflects what is on
		// disk once this has run, which is exactly what the tick has to wait for
		when(symbolIndex.waitOperation()).thenReturn(CompletableFuture.runAsync(() -> {
			try {
				Thread.sleep(100);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			indexSettled.set(true);
		}));

		ArgumentCaptor<Consumer<Set<String>>> listenerCaptor = ArgumentCaptor.forClass(Consumer.class);

		BootJavaConfig config = mock(BootJavaConfig.class);
		when(config.isStructureGitBaselineEnabled()).thenReturn(true);

		GitBaselineTracker tracker = new GitBaselineTracker(projectFinder, symbolIndex, config, baselines,
				new WorkingTreeStatus.IndexRelevant(indexWithRealJavaIndexerPredicate()));
		verify(symbolIndex).onUpdate(listenerCaptor.capture());

		listenerCaptor.getValue().accept(Set.of(project.getElementName()));

		commit(dir, "changed content");
		indexSettledAtCapture.set(null);

		tracker.pollForCommits();

		assertThat(indexSettledAtCapture.get())
				.as("the tick captured while the index was still behind disk - the snapshot would describe neither state")
				.isTrue();
	}

	@SuppressWarnings("unchecked")
	@Test
	void pollSkipsTheTickWhenTheIndexDoesNotSettleInTime(@TempDir Path dir) throws Exception {
		commit(dir, "initial content");
		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();

		JavaProjectFinder projectFinder = mock(JavaProjectFinder.class);
		doReturn(List.of(project)).when(projectFinder).all();

		SpringSymbolIndex symbolIndex = mock(SpringSymbolIndex.class);
		when(symbolIndex.waitOperation()).thenReturn(CompletableFuture.failedFuture(new TimeoutException("still indexing")));

		ArgumentCaptor<Consumer<Set<String>>> listenerCaptor = ArgumentCaptor.forClass(Consumer.class);

		BootJavaConfig config = mock(BootJavaConfig.class);
		when(config.isStructureGitBaselineEnabled()).thenReturn(true);

		GitBaselineTracker tracker = new GitBaselineTracker(projectFinder, symbolIndex, config, baselines,
				new WorkingTreeStatus.IndexRelevant(indexWithRealJavaIndexerPredicate()));
		verify(symbolIndex).onUpdate(listenerCaptor.capture());

		listenerCaptor.getValue().accept(Set.of(project.getElementName()));
		commit(dir, "changed content");

		tracker.pollForCommits();

		// skipped rather than captured from an index known to be behind - the next tick tries again
		assertThat(baselines.captureCount(project)).isEqualTo(1);
	}

	@Test
	void concurrentCallsForTheSameProjectDoNotDoubleCaptureTheSameCommit(@TempDir Path dir) throws Exception {
		commit(dir, "initial content");
		IJavaProject project = projectAt(dir);
		SlowBaselineAccess baselines = new SlowBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		// simulates the poll and the index-update listener racing to sync the very same project -
		// e.g. right as its initial indexing completes, see GitBaselineTracker's class doc. Without
		// serializing per project, both could read "not captured yet" before either capture lands.
		Runnable sync = () -> tracker.syncBaselineWithGit(project);
		Thread first = new Thread(sync);
		Thread second = new Thread(sync);
		first.start();
		second.start();
		first.join();
		second.join();

		assertThat(baselines.captureCount()).isEqualTo(1);
	}

	@Test
	void closeStopsTheBackgroundPollThread(@TempDir Path dir) throws Exception {
		commit(dir, "initial content");
		IJavaProject project = projectAt(dir);

		JavaProjectFinder projectFinder = mock(JavaProjectFinder.class);
		doReturn(List.of(project)).when(projectFinder).all();

		BootJavaConfig config = mock(BootJavaConfig.class);
		when(config.isStructureGitBaselineEnabled()).thenReturn(true);

		// a non-null server is what makes the constructor start the background poll in the first
		// place - see GitBaselineTracker's javadoc for why cleanup relies on close() rather than
		// this mock ever receiving a real onShutdown callback
		GitBaselineTracker tracker = new GitBaselineTracker(projectFinder, settledIndex(), config,
				new FakeBaselineAccess(), new WorkingTreeStatus.IndexRelevant(indexWithRealJavaIndexerPredicate()),
				mock(SimpleLanguageServer.class));

		assertThat(pollThreadExists()).isTrue();

		tracker.close();

		// shutdownNow() interrupts rather than instantly destroying the thread, so give it a brief,
		// bounded window to actually terminate rather than asserting immediately
		long deadline = System.currentTimeMillis() + 2000;
		while (pollThreadExists() && System.currentTimeMillis() < deadline) {
			Thread.sleep(20);
		}

		assertThat(pollThreadExists()).isFalse();
	}

	private static boolean pollThreadExists() {
		return Thread.getAllStackTraces().keySet().stream()
				.anyMatch(t -> t.getName().equals("GitBaselineTracker-poll"));
	}

	@Test
	void pollDoesNothingWhenDisabled(@TempDir Path dir) throws Exception {
		commit(dir, "initial content");
		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, false);

		tracker.pollForCommits();

		assertThat(baselines.captureCount(project)).isZero();
	}

	@Test
	void capturesOnTheFirstLookWhenTheWorkingTreeIsClean(@TempDir Path dir) throws Exception {
		commit(dir, "initial content");
		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isEqualTo(1);
		assertThat(baselines.capturedCommitShaOf(project)).isPresent();
	}

	@Test
	void capturedBaselineCarriesTheCommitsShortMessage(@TempDir Path dir) throws Exception {
		commit(dir, "Sample.java", "class Sample {}", "add the Sample class");
		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);

		assertThat(baselines.capturedCommitMessageOf(project)).contains("add the Sample class");
	}

	@Test
	void doesNotRecaptureWhenHeadIsUnchanged(@TempDir Path dir) throws Exception {
		commit(dir, "initial content");
		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);
		tracker.syncBaselineWithGit(project);
		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isEqualTo(1);
	}

	@Test
	void recapturesAfterACommitMovesHead(@TempDir Path dir) throws Exception {
		commit(dir, "initial content");
		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);
		String firstSha = baselines.capturedCommitShaOf(project).orElseThrow();

		commit(dir, "changed content");
		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isEqualTo(2);
		assertThat(baselines.capturedCommitShaOf(project)).isPresent().get().isNotEqualTo(firstSha);
	}

	@Test
	void doesNothingForANonGitProject(@TempDir Path dir) throws Exception {
		// no git repository initialized in dir at all
		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isZero();
	}

	@Test
	void doesNothingForANonSpringProject(@TempDir Path dir) throws Exception {
		commit(dir, "content.txt", "one");

		IJavaProject project = projectAt(dir, "plain-java-project", false);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isZero();
	}

	@Test
	void doesNothingForAnUnbornBranch(@TempDir Path dir) throws Exception {
		Git.init().setDirectory(dir.toFile()).call().close();
		// repository exists, but has no commits yet
		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isZero();
	}

	@Test
	void doesNothingWhenDisabledViaWorkspaceSetting(@TempDir Path dir) throws Exception {
		commit(dir, "initial content");
		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, false);

		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isZero();
	}

	@Test
	void doesNothingWhenDisabledViaSystemProperty(@TempDir Path dir) throws Exception {
		System.setProperty(DISABLE_PROPERTY, "true");

		commit(dir, "initial content");
		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = tracker(project, baselines, true);

		tracker.syncBaselineWithGit(project);

		assertThat(baselines.captureCount(project)).isZero();
	}

	@SuppressWarnings("unchecked")
	@Test
	void indexUpdatesForAffectedProjectsTriggerSync(@TempDir Path dir) throws Exception {
		commit(dir, "initial content");
		IJavaProject project = projectAt(dir);
		FakeBaselineAccess baselines = new FakeBaselineAccess();

		JavaProjectFinder projectFinder = mock(JavaProjectFinder.class);
		doReturn(List.of(project)).when(projectFinder).all();

		SpringSymbolIndex symbolIndex = settledIndex();
		ArgumentCaptor<Consumer<Set<String>>> listenerCaptor = ArgumentCaptor.forClass(Consumer.class);

		BootJavaConfig config = mock(BootJavaConfig.class);
		when(config.isStructureGitBaselineEnabled()).thenReturn(true);

		new GitBaselineTracker(projectFinder, symbolIndex, config, baselines,
				new WorkingTreeStatus.IndexRelevant(indexWithRealJavaIndexerPredicate()));
		verify(symbolIndex).onUpdate(listenerCaptor.capture());

		// an update for an unrelated project must not trigger anything
		listenerCaptor.getValue().accept(Set.of("some-other-project"));
		assertThat(baselines.captureCount(project)).isZero();

		listenerCaptor.getValue().accept(Set.of(project.getElementName()));
		assertThat(baselines.captureCount(project)).isEqualTo(1);
	}

	/**
	 * GH-2012: many projects in one repository share one open repository and one working tree
	 * status per check, rather than one of each per project - which ran a language server with a
	 * hundred projects in one repository out of memory.
	 */
	@SuppressWarnings("unchecked")
	@Test
	void projectsOfOneRepositoryShareTheRepositoryAndOneStatus(@TempDir Path dir) throws Exception {
		for (String name : List.of("app", "app-two", "lib")) {
			Files.createDirectories(dir.resolve(name + "/src"));
			Files.writeString(dir.resolve(name + "/src/" + name.replace("-", "") + "Type.java"), "class X {}");
		}
		commitEverything(dir, "initial");

		// pending in app-two only - which must not count for app, although its path starts the same
		writeWithoutCommitting(dir, "app-two/src/apptwoType.java", "class X { void added() {} }");

		IJavaProject app = projectAt(dir.resolve("app"), "app");
		IJavaProject appTwo = projectAt(dir.resolve("app-two"), "app-two");
		IJavaProject lib = projectAt(dir.resolve("lib"), "lib");

		JavaProjectFinder projectFinder = mock(JavaProjectFinder.class);
		doReturn(List.of(app, appTwo, lib)).when(projectFinder).all();
		BootJavaConfig config = mock(BootJavaConfig.class);
		when(config.isStructureGitBaselineEnabled()).thenReturn(true);
		SpringSymbolIndex symbolIndex = settledIndex();
		ArgumentCaptor<Consumer<Set<String>>> listenerCaptor = ArgumentCaptor.forClass(Consumer.class);

		AtomicInteger statusCalls = new AtomicInteger();
		WorkingTreeStatus real = new WorkingTreeStatus.IndexRelevant(indexWithRealJavaIndexerPredicate());
		WorkingTreeStatus counting = new WorkingTreeStatus() {
			@Override
			public boolean isStructureClean(Repository repository, File projectDirectory) {
				statusCalls.incrementAndGet();
				return real.isStructureClean(repository, projectDirectory);
			}

			@Override
			public Set<File> structureCleanProjects(Repository repository, Collection<File> projectDirectories) {
				statusCalls.incrementAndGet();
				return real.structureCleanProjects(repository, projectDirectories);
			}
		};

		FakeBaselineAccess baselines = new FakeBaselineAccess();
		GitBaselineTracker tracker = new GitBaselineTracker(projectFinder, symbolIndex, config, baselines, counting);
		verify(symbolIndex).onUpdate(listenerCaptor.capture());

		listenerCaptor.getValue().accept(Set.of("app", "app-two", "lib"));

		assertThat(statusCalls.get()).isEqualTo(1);
		assertThat(tracker.openRepositoryCount()).isEqualTo(1);
		assertThat(baselines.captureCount(app)).isEqualTo(1);
		assertThat(baselines.captureCount(appTwo)).isZero();
		assertThat(baselines.captureCount(lib)).isEqualTo(1);

		// a check where every project is at HEAD already needs no status at all
		baselines.captureBaseline(appTwo, baselines.capturedCommitShaOf(app).get(), null);
		tracker.pollForCommits();
		assertThat(statusCalls.get()).isEqualTo(1);

		tracker.close();
	}

	private static GitBaselineTracker tracker(IJavaProject project, GitBaselineTracker.BaselineAccess baselines, boolean gitBaselineEnabled) {
		JavaProjectFinder projectFinder = mock(JavaProjectFinder.class);
		doReturn(List.of(project)).when(projectFinder).all();

		BootJavaConfig config = mock(BootJavaConfig.class);
		when(config.isStructureGitBaselineEnabled()).thenReturn(gitBaselineEnabled);

		SpringSymbolIndex symbolIndex = settledIndex();

		// deliberately the real working tree status against the real repository, so these tests
		// cover the actual "is anything the index reads pending?" rule rather than a stand-in
		return new GitBaselineTracker(projectFinder, symbolIndex, config, baselines,
				new WorkingTreeStatus.IndexRelevant(indexWithRealJavaIndexerPredicate()));
	}

	/**
	 * A {@link SpringSymbolIndex} that reports nothing queued: every poll tick drains the index
	 * before it acts (see {@link GitBaselineTracker#pollForCommits()}), so a plain mock - whose
	 * {@code waitOperation()} returns {@code null} - would make every tick skip itself.
	 */
	private static SpringSymbolIndex settledIndex() {
		SpringSymbolIndex symbolIndex = mock(SpringSymbolIndex.class);
		when(symbolIndex.waitOperation()).thenReturn(CompletableFuture.completedFuture(null));
		return symbolIndex;
	}

	/**
	 * A {@link SpringSymbolIndex} whose Java indexer answers {@code isInterestedIn} with the real
	 * production implementation. That method reads no instance state, so calling it on an
	 * unconstructed mock is safe - and it keeps these tests honest about which files actually
	 * count, instead of restating that rule here.
	 */
	private static SpringSymbolIndex indexWithRealJavaIndexerPredicate() {
		SpringSymbolIndex symbolIndex = settledIndex();
		when(symbolIndex.getJavaIndexer()).thenReturn(mock(SpringIndexerJava.class, CALLS_REAL_METHODS));
		return symbolIndex;
	}

	/** {@link #tracker} with the real Kotlin indexer contributed to the index, next to the Java one */
	private static GitBaselineTracker trackerWithKotlinIndexer(IJavaProject project, GitBaselineTracker.BaselineAccess baselines, boolean kotlinSupport) {
		JavaProjectFinder projectFinder = mock(JavaProjectFinder.class);
		doReturn(List.of(project)).when(projectFinder).all();

		BootJavaConfig config = mock(BootJavaConfig.class);
		when(config.isStructureGitBaselineEnabled()).thenReturn(true);

		SpringSymbolIndex indexForStatus = indexWithRealJavaIndexerPredicate();
		SpringIndexerKotlin kotlinIndexer = new SpringIndexerKotlin(mock(SymbolHandler.class), new SpringComponentIndexer[0],
				() -> kotlinSupport, () -> false, () -> null);
		when(indexForStatus.getAdditionalIndexers()).thenReturn(new SpringIndexer[] { kotlinIndexer });

		return new GitBaselineTracker(projectFinder, settledIndex(), config, baselines, new WorkingTreeStatus.IndexRelevant(indexForStatus));
	}

	private static IJavaProject projectAt(Path dir) {
		return projectAt(dir, "test-project");
	}

	private static IJavaProject projectAt(Path dir, String name) {
		return projectAt(dir, name, true);
	}

	private static IJavaProject projectAt(Path dir, String name, boolean springProject) {
		IJavaProject project = mock(IJavaProject.class);
		when(project.getElementName()).thenReturn(name);
		when(project.getLocationUri()).thenReturn(dir.toUri());

		IClasspath classpath = mock(IClasspath.class);
		when(classpath.findBinaryLibraryByPrefix("spring-core"))
				.thenReturn(springProject ? Optional.of(mock(CPE.class)) : Optional.empty());
		when(project.getClasspath()).thenReturn(classpath);
		return project;
	}

	private static void commit(Path dir, String content) throws Exception {
		commit(dir, "content.txt", content);
	}

	/**
	 * Commits the given file, leaving the working tree clean. Which file matters: only paths the
	 * Spring index reads (notably {@code *.java}) keep a baseline from being captured, so
	 * {@code content.txt} is the right fixture whenever a test wants a commit without touching
	 * anything structurally relevant.
	 */
	private static void commit(Path dir, String fileName, String content) throws Exception {
		commit(dir, fileName, content, "test commit");
	}

	private static void commit(Path dir, String fileName, String content, String message) throws Exception {
		boolean firstCommit = !new File(dir.toFile(), ".git").exists();

		try (Git git = firstCommit ? Git.init().setDirectory(dir.toFile()).call() : Git.open(dir.toFile())) {
			Files.writeString(dir.resolve(fileName), content);
			git.add().addFilepattern(".").call();
			git.commit()
					.setMessage(message)
					.setAuthor("Test", "test@example.com")
					.setCommitter("Test", "test@example.com")
					.call();
		}
	}

	/**
	 * Commits whatever is currently in the working tree, initializing the repository first if
	 * needed - for tests that lay out several files (several projects) up front.
	 */
	private static void commitEverything(Path dir, String message) throws Exception {
		boolean firstCommit = !new File(dir.toFile(), ".git").exists();

		try (Git git = firstCommit ? Git.init().setDirectory(dir.toFile()).call() : Git.open(dir.toFile())) {
			git.add().addFilepattern(".").call();
			git.commit()
					.setMessage(message)
					.setAuthor("Test", "test@example.com")
					.setCommitter("Test", "test@example.com")
					.call();
		}
	}

	/**
	 * Writes a file without committing it, leaving the working tree dirty.
	 */
	private static void writeWithoutCommitting(Path dir, String fileName, String content) throws Exception {
		Files.writeString(dir.resolve(fileName), content);
	}

	/**
	 * Hand-rolled fake rather than a Mockito mock, so the assertions read as "how many times, and
	 * with what SHA" rather than a series of verify() calls.
	 */
	private static class FakeBaselineAccess implements GitBaselineTracker.BaselineAccess {

		private final Map<String, String> commitShaByProject = new HashMap<>();
		private final Map<String, String> commitMessageByProject = new HashMap<>();
		private final Map<String, List<String>> capturesByProject = new HashMap<>();

		/**
		 * Mirrors the real store: the most recent sha of a snapshot that <em>represents a commit</em>,
		 * so a later manual snapshot (which has none) doesn't read as "no commit captured yet".
		 */
		@Override
		public Optional<String> capturedCommitShaOf(IJavaProject project) {
			return capturesByProject.getOrDefault(project.getElementName(), List.of()).stream()
					.filter(sha -> sha != null)
					.reduce((first, second) -> second);
		}

		@Override
		public StructureSnapshot captureBaseline(IJavaProject project, String commitSha, String commitMessage) {
			commitShaByProject.put(project.getElementName(), commitSha);
			commitMessageByProject.put(project.getElementName(), commitMessage);
			capturesByProject.computeIfAbsent(project.getElementName(), name -> new ArrayList<>()).add(commitSha);
			return new StructureSnapshot(Instant.now(), commitSha, commitMessage,
					new StructureElementSnapshot("app", List.of(), List.of()));
		}

		int captureCount(IJavaProject project) {
			return capturesByProject.getOrDefault(project.getElementName(), List.of()).size();
		}

		Optional<String> capturedCommitMessageOf(IJavaProject project) {
			return Optional.ofNullable(commitMessageByProject.get(project.getElementName()));
		}
	}

	/**
	 * Widens the window between "checked, not captured yet" and "captured" with a short sleep, so a
	 * test can reliably force two concurrent {@link GitBaselineTracker#syncBaselineWithGit} calls for
	 * the same project to overlap instead of relying on them happening to interleave on their own.
	 *
	 * <p>Deliberately not built on {@link FakeBaselineAccess}'s plain {@link HashMap} bookkeeping:
	 * that's just as unsynchronized as the bug under test, so two genuinely concurrent captures could
	 * corrupt it and silently under-report - one capture's list entry lost to the other's non-atomic
	 * {@code computeIfAbsent}, hiding the very race this is meant to catch. The counter and captured
	 * sha here are both lock-free but individually atomic, so they report exactly what happened.
	 */
	private static class SlowBaselineAccess implements GitBaselineTracker.BaselineAccess {

		private final AtomicInteger captureCount = new AtomicInteger();
		private final AtomicReference<String> capturedSha = new AtomicReference<>();

		@Override
		public Optional<String> capturedCommitShaOf(IJavaProject project) {
			return Optional.ofNullable(capturedSha.get());
		}

		@Override
		public StructureSnapshot captureBaseline(IJavaProject project, String commitSha, String commitMessage) {
			try {
				Thread.sleep(50);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			captureCount.incrementAndGet();
			capturedSha.set(commitSha);
			return new StructureSnapshot(Instant.now(), commitSha, commitMessage,
					new StructureElementSnapshot("app", List.of(), List.of()));
		}

		int captureCount() {
			return captureCount.get();
		}
	}

}
