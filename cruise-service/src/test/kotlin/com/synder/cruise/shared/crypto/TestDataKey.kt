package com.synder.cruise.shared.crypto

import com.synder.cruise.shared.crypto.service.EncryptionService

/**
 * The tests' data key, made up: the base64 of the bytes 0 to 31. application-test.yml sets the same `DATA_ENCRYPTION_KEY`
 * for the Spring tests, so a value one writes the other reads.
 */
const val TEST_DATA_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="

/** Another made-up key, the bytes 31 down to 0: not the one [TEST_DATA_KEY]'s values were encrypted with. */
const val OTHER_TEST_DATA_KEY = "Hx4dHBsaGRgXFhUUExIREA8ODQwLCgkIBwYFBAMCAQA="

/** The cipher under [TEST_DATA_KEY]. */
fun testEncryption(): EncryptionService = EncryptionService(TEST_DATA_KEY)
