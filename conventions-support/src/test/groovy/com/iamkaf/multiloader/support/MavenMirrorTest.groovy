package com.iamkaf.multiloader.support

import org.gradle.api.credentials.HttpHeaderCredentials
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification

class MavenMirrorTest extends Specification {
    def "routes third-party repositories through the mirror, including ones added later"() {
        given:
        def project = ProjectBuilder.builder().build()
        def repositories = project.repositories
        repositories.maven { name = 'NeoForge'; url = 'https://maven.neoforged.net/releases/' }

        when:
        MavenMirror.INSTANCE.route(repositories, 'token')
        repositories.maven { name = 'Mojang'; url = 'https://libraries.minecraft.net' }

        then:
        repositories.getByName('NeoForge').url.toString() ==
            'https://minecraft-build-cache.iamkaf.workers.dev/maven/maven.neoforged.net/releases'
        repositories.getByName('Mojang').url.toString() ==
            'https://minecraft-build-cache.iamkaf.workers.dev/maven/libraries.minecraft.net'
        with(repositories.getByName('Mojang').getCredentials(HttpHeaderCredentials)) {
            name == 'Authorization'
            value == 'Bearer token'
        }
    }

    def "leaves Kaf Maven, Maven Central, the plugin portal, and local repositories alone"() {
        given:
        def project = ProjectBuilder.builder().build()
        def repositories = project.repositories
        repositories.mavenLocal()
        repositories.mavenCentral()
        repositories.gradlePluginPortal()
        repositories.maven { name = 'Kaf Maven'; url = 'https://maven.kaf.sh' }
        def before = repositories.collect { it.url.toString() }

        when:
        MavenMirror.INSTANCE.route(repositories, 'token')

        then:
        repositories.collect { it.url.toString() } == before
    }
}
