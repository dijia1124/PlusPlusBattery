import com.diffplug.spotless.LineEnding

// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    id("org.sonarqube") version "7.6.0.18749"
    alias(libs.plugins.spotless)
}

spotless {
    lineEndings = LineEnding.UNIX
    kotlin {
        target("app/src/**/*.kt")
        ktlint(libs.versions.ktlint.get())
    }
    kotlinGradle {
        target("*.gradle.kts", "app/*.gradle.kts")
        ktlint(libs.versions.ktlint.get())
    }
}

sonar {
    properties {
        property("sonar.projectKey", "dijia1124_PlusPlusBattery")
        property("sonar.organization", "te08")
    }
}
