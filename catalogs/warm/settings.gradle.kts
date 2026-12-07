// Resolves every alias of the given Minecraft version catalogs through the build cache, so mod builds find
// their dependencies stored: ./gradlew -p catalogs/warm "-Pcatalogs=mc-1.21.1 mc-26.1" warmBuildCache
// Each catalog is a project, so --parallel resolves them at the same time.
includeBuild("../..")

rootProject.name = "warm"

val catalogs = providers.gradleProperty("catalogs").get().split(" ").filter(String::isNotBlank)
dependencyResolutionManagement {
    versionCatalogs {
        // Catalog names allow only letters and digits; the build script finds each one by its index.
        catalogs.forEachIndexed { index, catalog ->
            create("catalog$index") { from(files("../$catalog/gradle/libs.versions.toml")) }
        }
    }
}
catalogs.forEach { catalog ->
    include(catalog)
    project(":$catalog").projectDir = file("build/projects/$catalog").apply { mkdirs() }
}
