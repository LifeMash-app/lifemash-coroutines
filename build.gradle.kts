import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform") version "2.3.0"
    `maven-publish`
}

group = "com.lifemash"
repositories { mavenCentral() }

kotlin {
    jvmToolchain(21)
    explicitApi()

    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
        // 소스 JAR를 JVM 변형에 함께 게시합니다.
        withSourcesJar()
    }
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.1")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1")
        }
    }
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        pom {
            name.set("LifeMash Coroutines")
            description.set("LifeMash의 Kotlin Coroutines 및 Flow 공통 확장입니다.")
            url.set("https://github.com/LifeMash-app/lifemash-coroutines")
            scm {
                url.set("https://github.com/LifeMash-app/lifemash-coroutines")
                connection.set("scm:git:https://github.com/LifeMash-app/lifemash-coroutines.git")
            }
        }
    }
    repositories {
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/LifeMash-app/lifemash-coroutines")
            credentials {
                username = providers.environmentVariable("GITHUB_ACTOR").orNull
                password = providers.environmentVariable("GITHUB_TOKEN").orNull
            }
        }
    }
}
