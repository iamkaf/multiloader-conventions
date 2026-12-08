package com.iamkaf.multiloader.support

import org.gradle.api.Project
import org.gradle.api.artifacts.dsl.RepositoryHandler
import org.gradle.api.credentials.HttpHeaderCredentials
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository
import org.gradle.authentication.http.HttpHeaderAuthentication
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

object RepositoryPolicy {
    fun configureProjectRepositories(project: Project) {
        configureWorkspaceRepositories(project.repositories)
        project.repositories.mavenCentral()
        project.repositories.maven {
            name = "TerraformersMC"
            url = project.uri("https://maven.terraformersmc.com/")
            content {
                includeGroupByRegex("com\\.terraformersmc(\\..*)?")
            }
            metadataSources {
                mavenPom()
                artifact()
            }
        }
        project.repositories.maven {
            name = "Nucleoid"
            url = project.uri("https://maven.nucleoid.xyz/")
        }
        project.repositories.maven {
            name = "Sponge"
            url = project.uri("https://repo.spongepowered.org/repository/maven-public")
        }
        project.repositories.maven {
            name = "ParchmentMC"
            url = project.uri("https://maven.parchmentmc.org/")
        }
        project.repositories.maven {
            name = "NeoForge"
            url = project.uri("https://maven.neoforged.net/releases")
        }
        project.repositories.maven {
            name = "BlameJared"
            url = project.uri("https://maven.blamejared.com")
        }
        project.repositories.maven {
            name = "Modrinth"
            url = project.uri("https://api.modrinth.com/maven")
        }
        project.repositories.maven {
            name = "Fuzs Mod Resources"
            url = project.uri("https://raw.githubusercontent.com/Fuzss/modresources/main/maven/")
        }
        project.repositories.maven {
            name = "Xaero's Maven"
            url = project.uri("https://chocolateminecraft.com/maven/")
            content {
                includeGroup("xaero.pac")
            }
        }
    }

    fun configureWorkspaceRepositories(repositories: RepositoryHandler) {
        val local = repositories.mavenLocal()
        val kaf = repositories.maven {
            name = "Kaf Maven"
            url = URI.create("https://maven.kaf.sh")
            content {
                includeGroupByRegex("com\\.iamkaf(\\..*)?")
            }
        }
        // Keep workspace artifacts off third-party repositories, including ones added by loaders later.
        repositories.exclusiveContent {
            forRepositories(local, kaf)
            filter {
                includeGroupByRegex("com\\.iamkaf(\\..*)?")
            }
        }
    }

    /** Kaf Maven's releases, read through workers.dev: the kaf.sh zone challenges CI's HTTP clients. */
    private const val KAF_MAVEN_RELEASES = "https://maven.iamkaf.workers.dev/releases"

    /** Where Kaf Maven keeps a release's POM, or null for a snapshot, which is published every time. */
    fun publishedPomUrl(groupId: String, artifactId: String, version: String): String? =
        if (version.endsWith("-SNAPSHOT")) null
        else "$KAF_MAVEN_RELEASES/${groupId.replace('.', '/')}/$artifactId/$version/$artifactId-$version.pom"

    /**
     * Skips publishing a release Kaf Maven already holds. Releases are immutable there and rebuilt jars
     * are not byte-identical, so publishing again after a partial failure would be refused with a 409.
     * If Kaf Maven can't be asked, the task publishes as usual.
     */
    fun skipPublishedReleases(project: Project) {
        project.tasks.withType(PublishToMavenRepository::class.java).configureEach {
            onlyIf("the release is not on Kaf Maven yet") {
                val task = it as PublishToMavenRepository
                val publication = task.publication
                val url = publication.takeIf { task.repository.name == "KafMaven" }
                    ?.let { pub -> publishedPomUrl(pub.groupId, pub.artifactId, pub.version) }
                    ?: return@onlyIf true
                val published = runCatching {
                    HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
                        .send(
                            HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20)).GET().build(),
                            HttpResponse.BodyHandlers.discarding(),
                        ).statusCode() == 200
                }.getOrDefault(false)
                if (published) task.logger.lifecycle("${publication.artifactId} ${publication.version} is already on Kaf Maven; skipping it.")
                !published
            }
        }
    }

    fun configurePublishingRepositories(publishing: PublishingExtension, version: String) {
        publishing.repositories.maven {
            name = "KafMaven"
            url = URI.create(
                if (version.endsWith("-SNAPSHOT")) "https://z.kaf.sh/snapshots"
                else "https://z.kaf.sh/releases",
            )
            // A one-hour publish token from the Maven Worker's /token, which CI gets with its GitHub OIDC token.
            credentials(HttpHeaderCredentials::class.java) {
                name = "Authorization"
                value = "Bearer ${System.getenv("KAF_MAVEN_TOKEN").orEmpty()}"
            }
            authentication { create("header", HttpHeaderAuthentication::class.java) }
        }
    }
}
