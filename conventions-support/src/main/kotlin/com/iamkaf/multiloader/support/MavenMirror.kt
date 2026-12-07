package com.iamkaf.multiloader.support

import org.gradle.api.Project
import org.gradle.api.artifacts.dsl.RepositoryHandler
import org.gradle.api.artifacts.repositories.MavenArtifactRepository
import org.gradle.api.credentials.HttpHeaderCredentials
import org.gradle.api.initialization.Settings
import org.gradle.authentication.http.HttpHeaderAuthentication
import java.net.URI

/**
 * Routes Maven repositories through a private read-through mirror when the build holds a token for it, so
 * CI depends on one host instead of every repository. Without a token, repositories stay exactly as declared.
 * The switch is all or nothing because Gradle fails a build on a 401 instead of trying the next repository.
 */
object MavenMirror {
    const val TOKEN_VARIABLE = "MINECRAFT_BUILD_CACHE_TOKEN"
    private const val MIRROR_HOST = "minecraft-build-cache.iamkaf.workers.dev"

    // Kaf Maven is already served from Cloudflare, and routing it would delay fresh catalog snapshots.
    private val DIRECT_HOSTS = setOf(MIRROR_HOST, "maven.kaf.sh")
    private val CENTRAL_HOSTS = setOf("repo.maven.apache.org", "repo1.maven.org")
    private const val CENTRAL_MIRROR = "https://maven-central.storage-download.googleapis.com/maven2"

    fun token(): String? = System.getenv(TOKEN_VARIABLE)?.takeIf(String::isNotBlank)

    /** Routes plugin, settings, buildscript, and project repositories, including ones loader plugins add later. */
    fun routeBuild(settings: Settings) {
        val token = token() ?: return
        route(settings.pluginManagement.repositories, token)
        route(settings.dependencyResolutionManagement.repositories, token)
        settings.gradle.beforeProject {
            if (passesRepositoriesToMavenizer(this)) {
                useCentralMirror(buildscript.repositories)
                useCentralMirror(repositories)
                return@beforeProject
            }
            route(buildscript.repositories, token)
            route(repositories, token)
        }
    }

    /**
     * ForgeGradle hands a Forge project's repository URLs to Mavenizer, which cannot send the token and would
     * get a 401 from the mirror. Those projects keep their upstream repositories, with Central swapped for its
     * public mirror. Legacy Forge versions build
     * with ModDevGradle instead, so they stay routed.
     */
    fun passesRepositoriesToMavenizer(project: Project): Boolean {
        val minecraftVersion = when {
            project.parent?.name == "forge" -> project.name
            project.name == "forge" -> project.providers.gradleProperty("project.minecraft").orNull
            else -> return false
        }
        return !VersionPolicy.usesLegacyForgePlugin(minecraftVersion)
    }

    /**
     * Points Maven Central at Google's public Central mirror, which needs no token, so a project that keeps
     * its upstream repositories for Mavenizer still avoids Central's `429 Too Many Requests` on cold runners.
     */
    fun useCentralMirror(repositories: RepositoryHandler) {
        repositories.withType(MavenArtifactRepository::class.java).configureEach {
            if (url.scheme == "https" && url.host in CENTRAL_HOSTS && url.rawPath.trimEnd('/') == "/maven2") {
                url = URI.create(CENTRAL_MIRROR)
            }
        }
    }

    fun route(repositories: RepositoryHandler, token: String) {
        repositories.withType(MavenArtifactRepository::class.java).configureEach {
            route(this, token)
        }
    }

    private fun route(repository: MavenArtifactRepository, token: String) {
        val url = repository.url
        val host = url.host ?: return
        if (url.scheme != "https" || url.port != -1 || host in DIRECT_HOSTS) return
        repository.url = URI.create("https://$MIRROR_HOST/maven/$host${url.rawPath.trimEnd('/')}")
        repository.credentials(HttpHeaderCredentials::class.java) {
            name = "Authorization"
            value = "Bearer $token"
        }
        repository.authentication { create("header", HttpHeaderAuthentication::class.java) }
    }
}
