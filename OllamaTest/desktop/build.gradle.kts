plugins {
    application
}

dependencies {
    implementation("com.google.code.gson:gson:2.11.0")
}

application {
    mainClass.set("com.example.ollamatest.desktop.DesktopChat")
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(11)
}
