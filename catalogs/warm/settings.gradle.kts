// Resolves every alias of one Minecraft version catalog through the build cache, so mod builds find their
// dependencies stored: ./gradlew -p catalogs/warm -Pcatalog=mc-1.21.1 warmBuildCache
includeBuild("../..")

rootProject.name = "warm"

dependencyResolutionManagement {
    versionCatalogs {
        create("libs") {
            from(files("../${providers.gradleProperty("catalog").get()}/gradle/libs.versions.toml"))
        }
    }
}
