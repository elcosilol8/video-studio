plugins {
    id("videostudio.kotlin-jvm")
    id("videostudio.kotlin-serialization")
    id("videostudio.lint")
    id("videostudio.coverage")
}

dependencies {
    implementation(projects.core.domain)
    implementation(projects.core.accounts)
    implementation(projects.core.data)
    implementation(libs.kaml)
    implementation(rootLibs.kotlinx.serialization.core)
    implementation(rootLibs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(projects.render.cards)
    testImplementation(libs.mockk)
}


// Soft coverage floor from measured CI coverage after the 300k
// integration (86.64% LINE), minus a 2-point margin.
kover {
    reports {
        verify {
            rule {
                bound {
                    minValue = 84
                }
            }
        }
    }
}

// detekt parallel analysis crashes on this module's test source set
// (psi access after project disposal in DeterminismTest).
detekt {
    parallel = false
}

tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
    parallel = false
}

// detekt 1.23.8 crashes analyzing this file (DescriptorUtil.findPackage).
tasks.named<io.gitlab.arturbosch.detekt.Detekt>("detektTest") {
    exclude("**/qa/DeterminismTest.kt")
}

tasks.named<io.gitlab.arturbosch.detekt.DetektCreateBaselineTask>("detektBaselineTest") {
    exclude("**/qa/DeterminismTest.kt")
}
