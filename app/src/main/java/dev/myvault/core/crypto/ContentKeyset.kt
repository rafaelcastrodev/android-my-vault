package dev.myvault.core.crypto

import com.google.crypto.tink.Configuration
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeyStatus
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKey
import com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig2026
import java.security.GeneralSecurityException

/**
 * The content DEK (ADR 0002, ADR 0008): a Tink keyset of AES-256-GCM-HKDF
 * Streaming keys. The primary key encrypts new objects; every other key
 * stays readable until an explicit re-encryption. Primitives come from
 * [StreamingAeadConfig2026] without global registration.
 *
 * Key material lives in Tink's immutable objects and cannot be wiped; drop
 * the reference to release it (best effort, ADR 0003).
 */
class ContentKeyset private constructor(
    private val handle: KeysetHandle,
) {
    /** One single-key primitive per key id, so the envelope key id selects the key. */
    private val primitives: Map<Int, StreamingAead> =
        (0 until handle.size()).associate { index ->
            val entry = handle.getAt(index)
            val single =
                KeysetHandle
                    .newBuilder()
                    .setConfiguration(CONFIGURATION)
                    .addEntry(KeysetHandle.importKey(entry.key).withFixedId(entry.id).makePrimary())
                    .build()
            entry.id to single.getPrimitive(CONFIGURATION, StreamingAead::class.java)
        }

    val primaryKeyId: Int = handle.primary.id

    val keyIds: Set<Int> get() = primitives.keys

    internal fun primitive(keyId: Int): StreamingAead? = primitives[keyId]

    /** Ciphertext segment size of the key with [keyId], or `null` if absent. */
    fun segmentSizeBytes(keyId: Int): Int? =
        (0 until handle.size())
            .map(handle::getAt)
            .firstOrNull { it.id == keyId }
            ?.let { (it.key as AesGcmHkdfStreamingKey).parameters.ciphertextSegmentSizeBytes }

    /**
     * Returns a keyset with a new primary key; existing keys stay enabled for
     * reading. The current instance is unchanged.
     */
    fun rotate(segmentSizeBytes: Int = DEFAULT_SEGMENT_SIZE_BYTES): ContentKeyset {
        val builder = KeysetHandle.newBuilder(handle).setConfiguration(CONFIGURATION)
        builder.addEntry(
            KeysetHandle.generateEntryFromParameters(parameters(segmentSizeBytes)).withRandomId().makePrimary(),
        )
        return ContentKeyset(builder.build())
    }

    /**
     * Serialized keyset **in clear text**, for the protected key payload only
     * (ADR 0008, D2). The caller must wipe the returned array.
     */
    fun serialize(): ByteArray =
        TinkProtoKeysetFormat.serializeKeyset(handle, InsecureSecretKeyAccess.get(), CONFIGURATION)

    override fun toString(): String = "ContentKeyset(keys=${primitives.size})"

    companion object {
        /**
         * Ciphertext segment size of new keys (ADR 0008, D3), chosen by the
         * on-device benchmark. Existing keys keep the size they were created with.
         */
        const val DEFAULT_SEGMENT_SIZE_BYTES: Int = 64 * 1024

        private const val KEY_SIZE_BYTES = 32

        private val CONFIGURATION: Configuration = StreamingAeadConfig2026.get()

        fun generate(segmentSizeBytes: Int = DEFAULT_SEGMENT_SIZE_BYTES): ContentKeyset =
            ContentKeyset(
                KeysetHandle
                    .newBuilder()
                    .setConfiguration(CONFIGURATION)
                    .addEntry(
                        KeysetHandle
                            .generateEntryFromParameters(
                                parameters(segmentSizeBytes),
                            ).withRandomId()
                            .makePrimary(),
                    ).build(),
            )

        /**
         * Parses [serialized] and rejects anything other than enabled
         * AES-256-GCM-HKDF-SHA256 streaming keys with a primary.
         *
         * @throws GeneralSecurityException if the keyset is malformed or unexpected.
         */
        fun parse(serialized: ByteArray): ContentKeyset {
            val handle = TinkProtoKeysetFormat.parseKeyset(serialized, InsecureSecretKeyAccess.get(), CONFIGURATION)
            if (handle.size() == 0) throw GeneralSecurityException("Empty keyset")
            for (index in 0 until handle.size()) {
                val entry = handle.getAt(index)
                val key = entry.key as? AesGcmHkdfStreamingKey ?: throw GeneralSecurityException("Unexpected key type")
                val parameters = key.parameters
                val expected =
                    parameters.keySizeBytes == KEY_SIZE_BYTES &&
                        parameters.derivedAesGcmKeySizeBytes == KEY_SIZE_BYTES &&
                        parameters.hkdfHashType == AesGcmHkdfStreamingParameters.HashType.SHA256 &&
                        entry.status == KeyStatus.ENABLED
                if (!expected) throw GeneralSecurityException("Unexpected key parameters")
            }
            return ContentKeyset(handle)
        }

        internal fun parameters(segmentSizeBytes: Int): AesGcmHkdfStreamingParameters =
            AesGcmHkdfStreamingParameters
                .builder()
                .setKeySizeBytes(KEY_SIZE_BYTES)
                .setDerivedAesGcmKeySizeBytes(KEY_SIZE_BYTES)
                .setHkdfHashType(AesGcmHkdfStreamingParameters.HashType.SHA256)
                .setCiphertextSegmentSizeBytes(segmentSizeBytes)
                .build()
    }
}
