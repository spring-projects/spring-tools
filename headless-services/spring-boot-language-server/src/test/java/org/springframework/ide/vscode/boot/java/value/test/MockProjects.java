/*******************************************************************************
 * Copyright (c) 2018, 2026 Pivotal, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Pivotal, Inc. - initial API and implementation
 *******************************************************************************/
package org.springframework.ide.vscode.boot.java.value.test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.eclipse.jdt.core.JavaCore;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.springframework.ide.vscode.commons.java.AbstractJavaProject;
import org.springframework.ide.vscode.commons.java.ClasspathIndex;
import org.springframework.ide.vscode.commons.java.IClasspath;
import org.springframework.ide.vscode.commons.java.IProjectBuild;
import org.springframework.ide.vscode.commons.java.IJavaProject;
import org.springframework.ide.vscode.commons.languageserver.java.JavaProjectFinder;
import org.springframework.ide.vscode.commons.languageserver.java.ProjectObserver;
import org.springframework.ide.vscode.commons.languageserver.java.ProjectObserver.Listener;
import org.springframework.ide.vscode.commons.protocol.java.Classpath;
import org.springframework.ide.vscode.commons.protocol.java.Classpath.CPE;
import org.springframework.ide.vscode.commons.protocol.java.Jre;
import org.springframework.ide.vscode.commons.util.FileChangeNotifier;
import org.springframework.ide.vscode.commons.util.FileObserver;
import org.springframework.ide.vscode.commons.util.IOUtil;

public class MockProjects {

	private final Map<String, MockProject> projectsByName = new HashMap<String, MockProjects.MockProject>();

	public final MockProjectObserver observer = new MockProjectObserver();
	public final JavaProjectFinder finder = new JavaProjectFinder() {
		@Override
		public Optional<IJavaProject> find(TextDocumentIdentifier doc) {
			synchronized (projectsByName) {
				try {
					File file = new File(new URI(doc.getUri()));
					for (MockProject project : projectsByName.values()) {
						if (project.contains(file)) {
							return Optional.of(project);
						}
					}
				} catch (Exception e) {
				}

				return Optional.empty();
			}
		}

		@Override
		public Collection<? extends IJavaProject> all() {
			return projectsByName.values();
		}
	};

	public MockFileObserver fileObserver = new MockFileObserver();

	public class MockProject extends AbstractJavaProject {

		final private String name;
		final private List<File> sourceFolders = new ArrayList<File>();
		private File defaultOutputFolder;

		public MockProject(String name) {
			super(createRoot(name).toURI(), null);
			this.name = name;
			setJavaCoreOptions(JavaCore.getOptions());
			synchronized (projectsByName) {
				assertFalse(projectsByName.containsKey(name));
				try {
					createSourceFolder("src/main/java");
					createSourceFolder("src/main/resources");
					createOutputFolder("target/classes");
					projectsByName.put(name, this);
				} catch (Exception e) {
					throw new IllegalStateException(e);
				}
			}
			synchronized (observer.listeners) {
				for (Listener l : observer.listeners) {
					l.created(this);
				}
			}
		}

		private static File createRoot(String name) {
			try {
				return Files.createTempDirectory(name).toFile();
			} catch (IOException e) {
				throw new IllegalStateException(e);
			}
		}

		@Override
		public IProjectBuild getProjectBuild() {
			return null;
		}

		@Override
		public IClasspath getClasspath() {
			return new IClasspath() {

				@Override
				public String getName() {
					return name;
				}

				@Override
				public Collection<CPE> getClasspathEntries() throws Exception {
					List<CPE> cp = new ArrayList<>();
					for (File sf : sourceFolders) {
						CPE cpe = new CPE(Classpath.ENTRY_KIND_SOURCE, sf.getAbsolutePath());
						cpe.setOutputFolder(defaultOutputFolder.getAbsolutePath());
						cp.add(cpe);
					}
					return cp;
				}

				@Override
				public Jre getJre() {
					return null;
				}
			};
		}

		@Override
		protected ClasspathIndex createIndex() {
			throw new IllegalStateException("Not implemented");
		}

		@Override
		public boolean exists() {
			return new File(getLocationUri()).isDirectory();
		}

		public boolean contains(File file) {
			return file.toPath().startsWith(new File(getLocationUri()).toPath());
		}

		private void createOutputFolder(String projectRelativePath) {
			assertNull(this.defaultOutputFolder, "Output folder already created");
			File outFolder = new File(new File(getLocationUri()), projectRelativePath);
			outFolder.mkdirs();
			this.defaultOutputFolder = outFolder;
		}

		public void createSourceFolder(String projectRelativePath) {
			File sourceFolder = new File(new File(getLocationUri()), projectRelativePath);
			sourceFolder.mkdirs();
			sourceFolders.add(sourceFolder);
			synchronized (observer.listeners) {
				for (Listener l : observer.listeners) {
					l.changed(this, false);
				}
			}
		}

		public File ensureFileNoEvents(String projectRelativePath, String contents) throws Exception {
			return ensureFile(false, projectRelativePath, contents);
		}

		private File ensureFile(boolean fireEvents, String projectRelativePath, String contents) throws Exception {
			File target = new File(new File(getLocationUri()), projectRelativePath);
			boolean existed = target.exists();
			IOUtil.pipe(new ByteArrayInputStream(contents.getBytes("UTF8")), target);
			if (fireEvents) {
				if (existed) {
					fileObserver.fileChanged(target);
				} else {
					fileObserver.fileCreated(target);
				}
			}
			return target;
		}

		public void ensureFile(String projectRelativePath, String contents) throws Exception {
			ensureFile(true, projectRelativePath, contents);
		}

		public String uri(String projectRelativePath) {
			return new File(new File(getLocationUri()), projectRelativePath).toURI().toASCIIString();
		}
	}

	public class MockProjectObserver implements ProjectObserver, org.springframework.ide.vscode.commons.languageserver.java.ProjectChangeNotifier {

		public final LinkedHashSet<Listener> listeners = new LinkedHashSet<>();

		@Override
		public void addListener(Listener l) {
			listeners.add(l);
		}

		@Override
		public void removeListener(Listener l) {
			listeners.remove(l);
		}

		@Override
		public void notifyProjectsChanged(boolean clean) {
			synchronized (projectsByName) {
				for (MockProject project : projectsByName.values()) {
					synchronized (listeners) {
						for (Listener l : listeners) {
							l.changed(project, false);
						}
					}
				}
			}
		}

	}

	private static class FileListener {
		
		final PathMatcher matcher;
		final Consumer<String[]> handler;
		
		FileListener(List<String> globPatterns, Consumer<String[]> listener) {
			super();
			this.matcher = buildPathMatcher(globPatterns);
			this.handler = listener;
		}
		
		private PathMatcher buildPathMatcher(List<String> globPatterns) {
			if (globPatterns.size() == 0) {
				return path -> true;
			} else if (globPatterns.size() == 1) {
				return FileSystems.getDefault().getPathMatcher("glob:"+globPatterns.get(0));
			} else {
				PathMatcher[] matchers = new PathMatcher[globPatterns.size()];
				for (int i = 0; i < matchers.length; i++) {
					matchers[i] = FileSystems.getDefault().getPathMatcher("glob:"+globPatterns.get(i));
				}
				return (path) -> {
					for (int i = 0; i < matchers.length; i++) {
						if (matchers[i].matches(path)) {
							return true;
						}
					}
					return false;
				};
			}
		}
	}

	public class MockFileObserver implements FileObserver, FileChangeNotifier {

		final AtomicLong idGen = new AtomicLong();

		final Map<String,FileListener> create_listeners = new HashMap<>();
		final Map<String,FileListener> change_listeners = new HashMap<>();
		final Map<String,FileListener> delete_listeners = new HashMap<>();

		private String add(Map<String, FileListener> listeners, List<String> globPatterns, Consumer<String[]> handler) {
			String id = ""+idGen.incrementAndGet();
			synchronized (listeners) {
				listeners.put(id, new FileListener(globPatterns, handler));
			}
			return id;
		}

		public void fileChanged(File target) {
			notify(change_listeners, target);
		}

		public void fileCreated(File target) {
			notify(create_listeners, target);
		}

		@Override
		public void notifyFileCreated(String uri) {
			try { fileCreated(new File(new URI(uri))); } catch (Exception e) {}
		}

		@Override
		public void notifyFileChanged(String uri) {
			try { fileChanged(new File(new URI(uri))); } catch (Exception e) {}
		}

		@Override
		public void notifyFileDeleted(String uri) {
			try { notify(delete_listeners, new File(new URI(uri))); } catch (Exception e) {}
		}

		private void notify(Map<String, FileListener> listeners, File target) {
			Path path = target.toPath();
			synchronized (listeners) {
				for (FileListener l : listeners.values()) {
					if (l.matcher.matches(path)) {
						l.handler.accept(new String[] {target.toURI().toASCIIString()});
					}
				}
			}
		}

		@Override
		public String onFilesCreated(List<String> globPattern, Consumer<String[]> handler) {
			return add(create_listeners, globPattern, handler);
		}


		@Override
		public String onFilesChanged(List<String> globPattern, Consumer<String[]> handler) {
			return add(change_listeners, globPattern, handler);
		}

		@Override
		public String onFilesDeleted(List<String> globPattern, Consumer<String[]> handler) {
			return add(delete_listeners, globPattern, handler);
		}

		@Override
		public boolean unsubscribe(String subscriptionId) {
			return
					remove(create_listeners, subscriptionId) ||
					remove(change_listeners, subscriptionId) ||
					remove(delete_listeners, subscriptionId);
		}

		private boolean remove(Map<String, FileListener> listeners, String subscriptionId) {
			synchronized (listeners) {
				return listeners.remove(subscriptionId) != null;
			}
		}
	}

	public MockProject create(String name) {
		return new MockProject(name);
	}

}
