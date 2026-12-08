plugins {
    `java-library`
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.spring.dependency.management)
    alias(libs.plugins.protobuf)
}

description = "Protobuf / gRPC contracts shared by the services."

// A library, not an application: publish a plain jar.
tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") { enabled = false }
tasks.named<Jar>("jar") { enabled = true }

protobuf {
    plugins {
        create("grpc")
    }
}

dependencies {
    api("io.grpc:grpc-stub")
    api("io.grpc:grpc-protobuf")
    api("com.google.protobuf:protobuf-java")
    compileOnly("org.apache.tomcat:annotations-api:6.0.53")
}

// Generated code is not ours to lint.
tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.removeAll(listOf("-Werror", "-Xlint:all,-serial,-processing"))
}
