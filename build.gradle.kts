import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.tasks.Exec

plugins {
    base
}

group = providers.gradleProperty("project.group").get()
version = providers.gradleProperty("project.version").get()

subprojects {
    apply(plugin = "maven-publish")

    group = rootProject.group
    version = rootProject.version

    // Amber Loom targets Java 25. Builds that load it already run on a Java 25 daemon, so the plugins may depend on it
    // while they stay compiled for Java 21.
    plugins.withId("java") {
        extensions.configure<JavaPluginExtension> { disableAutoTargetJvm() }
    }

    // A failed TestKit build carries its own output in the exception; CI logs show nothing else.
    tasks.withType<Test>().configureEach {
        testLogging {
            events("failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }

    repositories {
        exclusiveContent {
            forRepositories(mavenLocal(), maven("https://maven.kaf.sh"))
            filter { includeGroup("com.iamkaf.amber.toolchain") }
        }
        gradlePluginPortal()
        mavenCentral()
        maven {
            url = uri("https://maven.fabricmc.net")
        }
    }

    afterEvaluate {
        extensions.configure<PublishingExtension> {
            if (plugins.hasPlugin("java-gradle-plugin")) {
                publications.findByName("mavenJava")?.let { duplicatePublication ->
                    publications.remove(duplicatePublication)
                }
            } else if (plugins.hasPlugin("java")) {
                if (publications.findByName("mavenJava") == null) {
                    publications.create("mavenJava", MavenPublication::class.java) {
                        from(components.getByName("java"))
                    }
                }
            }
        }
    }

    extensions.configure<PublishingExtension> {
        repositories {
            maven {
                name = "KafMaven"
                url = uri(
                    if (version.toString().endsWith("-SNAPSHOT")) {
                        "https://z.kaf.sh/snapshots"
                    } else {
                        "https://z.kaf.sh/releases"
                    },
                )
                // A one-hour publish token from the Maven Worker's /token, which CI gets with its GitHub OIDC token.
                credentials(HttpHeaderCredentials::class) {
                    name = "Authorization"
                    value = "Bearer ${System.getenv("KAF_MAVEN_TOKEN").orEmpty()}"
                }
                authentication { create<HttpHeaderAuthentication>("header") }
            }
        }
    }
}

tasks.register("checkAll") {
    group = "verification"
    description = "Runs check in every plugin project."
    dependsOn(subprojects.map { "${it.path}:check" })
}

tasks.register<Exec>("checkMinimalSample") {
    group = "verification"
    description = "Builds the minimal sample, validates the extracted loader wiring, and writes its release manifest."
    workingDir = rootDir
    commandLine(
        "./gradlew",
        "-p",
        "samples/minimal",
        "--no-daemon",
        "--stacktrace",
        "validateConventionProperties",
        "validateSampleWiring",
        "build",
        "writeReleaseManifest",
    )
}

tasks.register<Exec>("checkDatagenSample") {
    group = "verification"
    description = "Runs the datagen sample and verifies generated resources land in common."
    workingDir = rootDir
    commandLine(
        "./gradlew",
        "-p",
        "samples/datagen",
        "--no-daemon",
        "--stacktrace",
        "validateConventionProperties",
        "validateSampleWiring",
        ":fabric:runDatagen",
        "verifyDatagenOutput",
    )
}

tasks.register("checkSamples") {
    group = "verification"
    description = "Runs all sample consumer validations."
    dependsOn("checkMinimalSample", "checkDatagenSample")
}
