/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.tika.maven.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.Component;
import org.apache.maven.plugins.annotations.Parameter;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.installation.InstallRequest;
import org.eclipse.aether.installation.InstallationException;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResolutionException;
import org.eclipse.aether.resolution.ArtifactResult;

abstract class AbstractPluginZipMojo extends AbstractMojo {

    @Component
    private RepositorySystem repositorySystem;

    @Parameter(defaultValue = "${repositorySystemSession}", readonly = true, required = true)
    private RepositorySystemSession repositorySession;

    @Parameter(defaultValue = "${project.remoteProjectRepositories}", readonly = true)
    private List<RemoteRepository> remoteRepositories;

    Path resolve(Artifact artifact) throws MojoExecutionException {
        return resolve(List.of(artifact)).get(0);
    }

    /**
     * @return the files of {@code artifacts}, in their order
     */
    List<Path> resolve(List<Artifact> artifacts) throws MojoExecutionException {
        List<ArtifactRequest> requests = new ArrayList<>();
        for (Artifact artifact : artifacts) {
            requests.add(new ArtifactRequest(artifact, remoteRepositories, null));
        }
        List<ArtifactResult> results;
        try {
            results = repositorySystem.resolveArtifacts(repositorySession, requests);
        } catch (ArtifactResolutionException e) {
            throw new MojoExecutionException("could not resolve " + e.getMessage(), e);
        }
        List<Path> files = new ArrayList<>();
        for (ArtifactResult result : results) {
            Path file = result.getArtifact().getFile().toPath();
            // a reactor module that has only been compiled resolves to its target/classes
            if (!Files.isRegularFile(file)) {
                throw new MojoExecutionException(result.getArtifact() + " is not packaged ("
                        + file + "); a plugin zip needs jars, so build through 'package'");
            }
            files.add(file);
        }
        return files;
    }

    void installLocally(Artifact artifact) throws MojoExecutionException {
        try {
            repositorySystem.install(repositorySession, new InstallRequest().addArtifact(artifact));
        } catch (InstallationException e) {
            throw new MojoExecutionException("could not install " + artifact, e);
        }
    }

    /**
     * Resolves exactly the jars the plugin jar's lib list names, with no transitive
     * resolution, and writes {@code <artifactId>-<version>.zip} into {@code outputDirectory}.
     */
    Path buildZip(Path pluginJar, String artifactId, String version, Path outputDirectory)
            throws MojoExecutionException {
        Path zip = outputDirectory.resolve(artifactId + "-" + version + ".zip");
        try {
            Map<String, Path> libs = PluginZip.libs(pluginJar, version, entries -> {
                List<Artifact> artifacts = new ArrayList<>();
                for (PluginLib.Entry e : entries) {
                    artifacts.add(new DefaultArtifact(e.groupId(), e.artifactId(),
                            e.classifier(), e.extension(), e.version()));
                }
                return resolve(artifacts);
            });
            PluginZip.write(pluginJar, PluginLib.libFileName(artifactId, version, "", "jar"),
                    libs, zip);
        } catch (IOException e) {
            throw new MojoExecutionException("could not build " + zip + ": " + e.getMessage(), e);
        }
        getLog().info("Built " + zip);
        return zip;
    }
}
