plugins {
    java
}

group = "nl.amsterdamumc"
version = file("version.txt").readText().trim()

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

repositories {
    mavenCentral()
    maven("https://maven.scijava.org/content/groups/public")
}

val qupathAppDir = providers.gradleProperty("qupathAppDir")
dependencies {
    if (qupathAppDir.isPresent) {
        testImplementation(fileTree(qupathAppDir.get()) { include("*.jar") })
        compileOnly(fileTree(qupathAppDir.get()) { include("*.jar") })
    } else {
        val qupathVersion = "0.7.0"
        for (module in listOf("gui-fx", "extension-bioformats")) {
            compileOnly("io.github.qupath:qupath-$module:$qupathVersion")
            testImplementation("io.github.qupath:qupath-$module:$qupathVersion")
        }
        compileOnly("io.github.qupath:qupath-fxtras:0.3.0")
        compileOnly("net.java.dev.jna:jna:5.17.0")
        compileOnly("org.slf4j:slf4j-api:2.0.17")
        for (module in listOf("base", "graphics", "controls")) {
            compileOnly("org.openjfx:javafx-$module:25.0.2:linux")
        }
    }
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.apache.commons:commons-math3:3.6.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

tasks.test {
    useJUnitPlatform()
    val examples = providers.gradleProperty("picassoDataDir")
    inputs.property("picassoDataDir", examples.orElse(""))
    if (examples.isPresent) {
        inputs.dir(examples.get())
        systemProperty("picassoDataDir", examples.get())
    }
}

tasks.jar {
    manifest.attributes(
        "Automatic-Module-Name" to "nl.amsterdamumc.qupath.extension.cispectralunmixing",
        "Implementation-Version" to project.version
    )
    from(listOf("LICENSE", "THIRD_PARTY.md")) { into("META-INF/licenses/cispectralunmixing") }
    from("licenses") { into("META-INF/licenses/cispectralunmixing") }
}
