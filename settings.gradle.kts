pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("androidx.*")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
  }
}

rootProject.name = "Daycraft"

include(":app")
include(":core:domain")
include(":core:database")
include(":core:network")
include(":core:sync")
include(":core:designsystem")
include(":core:platform")
include(":feature:tasks")
include(":feature:calendar")
include(":feature:focus")
include(":feature:habits")
include(":feature:matrix")
include(":feature:countdown")
include(":feature:widgets")
