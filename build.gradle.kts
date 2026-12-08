plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.3.21"
    id("org.jetbrains.intellij.platform") version "2.18.1"
}

group = "com.zcode"
version = "1.2.0"

// 本机装有 DataGrip 时通过 -PidePath=... 或 gradle.properties 指定本地实例;
// 未指定时回退为远程 IntelliJ IDEA Community 2026.2 作为编译平台(用于 CI / 其他机器)。
val idePath: String? = (findProperty("idePath") as String?)?.takeIf { it.isNotBlank() }

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

repositories {
    maven("https://maven.aliyun.com/repository/public")
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    testImplementation(kotlin("test-junit"))

    intellijPlatform {
        val localIde = idePath?.let { file(it) }?.takeIf { it.exists() }
        if (localIde != null) {
            local(localIde)
        } else {
            // 本插件只依赖 com.intellij.modules.platform,用 IDEA Community 编译出的
            // 产物同样兼容 DataGrip 262.*
            // 用构建号 + useInstaller=false:releases 数据 API 收录滞后,直接走 Maven 仓库解析
            intellijIdea("262.10315.125") {
                useInstaller = false
            }
        }
    }
}

intellijPlatform {
    pluginConfiguration {
        id = "com.zcode.ime-switcher"
        name = "IME Auto Switcher"
        version = project.version.toString()
        ideaVersion {
            sinceBuild = "262"
            untilBuild = provider { null }
        }
    }
    pluginVerification {
        freeArgs = listOf("-mute", "TemplateWordInPluginId")
    }
}
