default:
    @just --list

build:
    ./gradlew build

check:
    ./gradlew check

check-samples:
    ./gradlew checkSamples

publish-local:
    ./gradlew publishToMavenLocal

# List Modrinth entries in the Minecraft catalogs that have a newer version.
catalogs-outdated:
    python3 scripts/catalogs-outdated.py
