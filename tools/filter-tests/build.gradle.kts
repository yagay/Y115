plugins {
    kotlin("jvm") version "2.4.21"
}

kotlin {
    jvmToolchain(17)
    sourceSets {
        main {
            kotlin.srcDir("../../app/src/main/java/github/zerorooot/nap511/y115")
            kotlin.include("MagnetFilter.kt", "MagnetIdentity.kt", "MagnetTitlePolicy.kt", "TempCategoryPolicy.kt", "DownloadRangePolicy.kt", "TorrentInfoHash.kt", "UploadStreamPolicy.kt", "UploadFingerprint.kt", "VerifiedUploadSource.kt", "ExpiringCache.kt", "SelectionPolicy.kt", "OfflineQueuePolicy.kt", "DirectoryScope.kt", "PrefixPolicy.kt", "MagnetRoutePolicy.kt", "HlsWarmPolicy.kt", "OpenAuthorizationPolicy.kt", "LogSafety.kt", "QualityPolicy.kt", "MediaInfoPolicy.kt", "DhtMetadataPolicy.kt", "MagnetParsePriority.kt", "MagnetTaskPolicy.kt")
        }
        test {
            kotlin.srcDir("../../app/src/test/java/github/zerorooot/nap511/y115")
            kotlin.include("MagnetFilterTest.kt", "MagnetIdentityTest.kt", "MagnetTitlePolicyTest.kt", "TempCategoryPolicyTest.kt", "DownloadRangePolicyTest.kt", "TorrentInfoHashTest.kt", "UploadStreamPolicyTest.kt", "UploadFingerprintTest.kt", "ExpiringCacheTest.kt", "SelectionPolicyTest.kt", "OfflineQueuePolicyTest.kt", "DirectoryScopeTest.kt", "PrefixPolicyTest.kt", "MagnetRoutePolicyTest.kt", "HlsWarmPolicyTest.kt", "OpenAuthorizationPolicyTest.kt", "LogSafetyTest.kt", "QualityPolicyTest.kt", "MediaInfoPolicyTest.kt", "DhtMetadataPolicyTest.kt", "MagnetParsePriorityTest.kt", "MagnetTaskPolicyTest.kt")
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    useJUnit()
}
