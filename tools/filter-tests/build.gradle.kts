plugins {
    kotlin("jvm") version "2.4.21"
}

kotlin {
    jvmToolchain(17)
    sourceSets {
        main {
            kotlin.srcDirs("../../y115-api/src/main/kotlin", "../../y115-extension/src/main/kotlin")
            kotlin.include("**/MagnetFilter.kt", "**/MagnetIdentity.kt", "**/MagnetTitlePolicy.kt", "**/TempCategoryPolicy.kt", "**/DownloadRangePolicy.kt", "**/TorrentInfoHash.kt", "**/UploadStreamPolicy.kt", "**/UploadFingerprint.kt", "**/VerifiedUploadSource.kt", "**/ExpiringCache.kt", "**/SelectionPolicy.kt", "**/OfflineQueuePolicy.kt", "**/OfflineLink.kt", "**/Ed2kHistoryPolicy.kt", "**/OfflineClassificationRule.kt", "**/DirectoryScope.kt", "**/MagnetRoutePolicy.kt", "**/OpenAuthorizationPolicy.kt", "**/LogSafety.kt", "**/QualityPolicy.kt", "**/MediaInfoPolicy.kt", "**/DhtMetadataPolicy.kt", "**/MagnetParsePriority.kt", "**/MagnetTaskPolicy.kt", "**/FolderSizeFilter.kt", "**/FileFilterPolicy.kt")
        }
        test {
            kotlin.srcDirs("../../y115-api/src/test/kotlin", "../../y115-extension/src/test/kotlin")
            kotlin.include("**/MagnetFilterTest.kt", "**/MagnetIdentityTest.kt", "**/MagnetTitlePolicyTest.kt", "**/TempCategoryPolicyTest.kt", "**/DownloadRangePolicyTest.kt", "**/TorrentInfoHashTest.kt", "**/UploadStreamPolicyTest.kt", "**/UploadFingerprintTest.kt", "**/ExpiringCacheTest.kt", "**/SelectionPolicyTest.kt", "**/OfflineQueuePolicyTest.kt", "**/DirectoryScopeTest.kt", "**/MagnetRoutePolicyTest.kt", "**/OpenAuthorizationPolicyTest.kt", "**/LogSafetyTest.kt", "**/QualityPolicyTest.kt", "**/MediaInfoPolicyTest.kt", "**/DhtMetadataPolicyTest.kt", "**/MagnetParsePriorityTest.kt", "**/MagnetTaskPolicyTest.kt", "**/FolderSizeFilterTest.kt", "**/FileFilterPolicyTest.kt")
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    useJUnit()
}
