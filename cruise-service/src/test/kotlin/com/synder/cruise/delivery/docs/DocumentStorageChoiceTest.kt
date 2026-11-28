package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.CredentialResolver
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.ObjectProvider

/** S3 is not a choice for documents until S3 can be reached: the refusal names what is missing. */
class DocumentStorageChoiceTest {
    private val settings = mock(DeliverySettingsResolver::class.java)
    private val credentials = mock(CredentialResolver::class.java)

    @Suppress("UNCHECKED_CAST")
    private val provider =
        (mock(ObjectProvider::class.java) as ObjectProvider<CredentialResolver>).also {
            `when`(it.getObject()).thenReturn(credentials)
        }
    private val choice = DocumentStorageChoice(settings, provider)

    private fun s3(
        accessKey: String? = "AKIAEXAMPLE",
        secretKey: String? = "secret",
        region: String = "us-west-2",
        bucket: String = "documents",
        chosenNow: List<String> = emptyList(),
    ) {
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_ACCESS_KEY)).thenReturn(accessKey)
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_SECRET_KEY)).thenReturn(secretKey)
        `when`(settings.getString(DeliverySettingKeys.S3_REGION, "")).thenReturn(region)
        `when`(settings.getString(DeliverySettingKeys.S3_BUCKET, "")).thenReturn(bucket)
        `when`(settings.getList(DeliverySettingKeys.DOC_STORAGE_TARGETS, emptyList())).thenReturn(chosenNow)
    }

    private fun save(value: String) = choice.validate(DeliverySettingKeys.DOC_STORAGE_TARGETS, value)

    @Test
    fun `S3 is chosen once its keys, region and bucket are set`() {
        s3()

        assertThat(save("""["S3"]""")).isEqualTo("""["S3"]""")
        assertThat(save("""["LOCAL","s3"]""")).isEqualTo("""["LOCAL","s3"]""")
        assertThat(choice.missing()).isEmpty()
    }

    @Test
    fun `S3 with nothing of it set is refused, naming all four`() {
        s3(accessKey = null, secretKey = "", region = "", bucket = " ")

        assertThatThrownBy { save("""["S3","LOCAL"]""") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage(
                "S3 Storage cannot be chosen yet: set its Access key, Secret key, Region, Bucket under Files first — " +
                    "without them a document has nowhere to go",
            )
    }

    @Test
    fun `S3 with its keys but no bucket is refused, naming the bucket`() {
        s3(bucket = "")

        assertThatThrownBy { save("""["S3"]""") }
            .hasMessage("S3 Storage cannot be chosen yet: set its Bucket under Files first — without it a document has nowhere to go")
        assertThat(choice.missing()).containsExactly(DocumentStorageChoice.BUCKET)
    }

    @Test
    fun `the folder and the branch need nothing of S3`() {
        s3(accessKey = null, secretKey = null, region = "", bucket = "")

        assertThat(save("""["LOCAL"]""")).isEqualTo("""["LOCAL"]""")
        assertThat(save("""["GITHUB","LOCAL"]""")).isEqualTo("""["GITHUB","LOCAL"]""")
        assertThat(save("[]")).isEqualTo("[]")
    }

    /** What was chosen before can be saved again beside another target — and taken off: nobody is locked into a broken choice. */
    @Test
    fun `S3 chosen already is kept, whatever is missing`() {
        s3(accessKey = null, secretKey = null, region = "", bucket = "", chosenNow = listOf("S3"))

        assertThat(save("""["S3","LOCAL"]""")).isEqualTo("""["S3","LOCAL"]""")
        assertThat(save("""["LOCAL"]""")).isEqualTo("""["LOCAL"]""")
    }

    @Test
    fun `another setting passes untouched`() {
        s3(accessKey = null, secretKey = null, region = "", bucket = "")

        assertThat(choice.validate(DeliverySettingKeys.S3_BUCKET, """["S3"]""")).isEqualTo("""["S3"]""")
    }
}
