package com.synder.cruise.delivery.docs

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class S3StorageConfigTest {
    @Test
    fun `is usable only when key, secret, region and bucket are all present`() {
        assertThat(config(accessKey = "a", secretKey = "s", bucket = "b").usable()).isTrue()
        assertThat(config(region = " ").usable()).isFalse()
        assertThat(config(accessKey = "", secretKey = "s", bucket = "b").usable()).isFalse()
        assertThat(config(accessKey = "a", secretKey = " ", bucket = "b").usable()).isFalse()
        assertThat(config(accessKey = "a", secretKey = "s", bucket = "").usable()).isFalse()
    }

    @Test
    fun `the folder is normalised to no leading or trailing slash`() {
        assertThat(config(folder = "/delivery-docs/").normalizedFolder()).isEqualTo("delivery-docs")
        assertThat(config(folder = "delivery-docs").normalizedFolder()).isEqualTo("delivery-docs")
        assertThat(config(folder = "  ").normalizedFolder()).isEqualTo("")
    }

    private fun config(
        accessKey: String = "a",
        secretKey: String = "s",
        bucket: String = "b",
        folder: String = "delivery-docs",
        region: String = "us-west-2",
    ) = S3StorageConfig(
        accessKey = accessKey,
        secretKey = secretKey,
        region = region,
        bucket = bucket,
        folder = folder,
    )
}
