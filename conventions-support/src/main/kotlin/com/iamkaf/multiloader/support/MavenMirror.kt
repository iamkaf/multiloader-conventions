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

    fun token(): String? = System.getenv(TOKEN_VARIABLE)?.takeIf(String::isNotBlank)

    /** Routes plugin, settings, buildscript, and project repositories, including ones loader plugins add later. */
    fun routeBuild(settings: Settings) {
        val token = token() ?: return
        route(settings.pluginManagement.repositories, token)
        route(settings.dependencyResolutionManagement.repositories, token)
        settings.gradle.beforeProject { routeProject(this, token) }
    }

    /** Routes every project, including Forge's: Mavenizer sends the token to the mirror itself. */
    fun routeProject(project: Project, token: String) {
        route(project.buildscript.repositories, token)
        route(project.repositories, token)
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
