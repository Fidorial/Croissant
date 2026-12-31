plugins {
    `java-gradle-plugin`
}

group = "fr.fidorial"
version = "1.0.0"

repositories {
    mavenCentral()
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 17 // the oldest Java that runs Gradle
}

tasks.test {
    useJUnitPlatform()
    // the settings of a user must not change what the tasks do
    environment("GIT_CONFIG_GLOBAL", file("src/test/resources/user.gitconfig"))
    environment("LC_ALL", "C.UTF-8") // the tests give git names with accents
}

gradlePlugin {
    plugins {
        register("forkPatcher") {
            id = "fr.fidorial.fork-patcher"
            implementationClass = "fr.fidorial.forkpatcher.ForkPatcherPlugin"
        }
    }
}
