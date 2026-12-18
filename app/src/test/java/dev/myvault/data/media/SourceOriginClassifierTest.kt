package dev.myvault.data.media

import dev.myvault.domain.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SourceOriginClassifierTest {
    private fun classify(
        uri: String,
        user: Int = 0,
    ) = SourceOriginClassifier.classify(uri, user)

    private fun target(
        uri: String,
        kind: MediaKind,
        user: Int = 0,
    ): String? = SourceOriginClassifier.mediaStoreItem(classify(uri, user), kind)?.uri

    @Test
    fun localPickerItemOfThisUserMapsToTheMediaStoreRowByDetectedType() {
        val picker = "content://media/picker/0/com.android.providers.media.photopicker/media/1000"
        assertEquals(SourceOrigin.LocalPickerItem(1000), classify(picker))
        assertEquals("content://media/external/images/media/1000", target(picker, MediaKind.IMAGE))
        assertEquals("content://media/external/video/media/1000", target(picker, MediaKind.VIDEO))
        assertEquals(
            "content://media/external/images/media/77",
            target("content://media/picker/10/com.android.providers.media.photopicker/media/77", MediaKind.IMAGE, 10),
        )
    }

    @Test
    fun pickerItemsOfOtherUsersOrProvidersAreUnsupported() {
        listOf(
            "content://media/picker/10/com.android.providers.media.photopicker/media/1000",
            "content://media/picker/0/com.google.android.apps.photos.cloudpicker/media/1000",
            "content://media/picker/0/com.android.providers.media.photopicker/media/abc",
            "content://media/picker/0/com.android.providers.media.photopicker/album/1000",
            "content://media/picker/x/com.android.providers.media.photopicker/media/1000",
            "content://media/picker_get_content/0/com.android.providers.media.photopicker/media/1000",
            "content://media/picker/0/com.android.providers.media.photopicker/media/1000/extra",
        ).forEach { assertEquals(it, SourceOrigin.Unsupported, classify(it)) }
    }

    @Test
    fun mediaStoreImageAndVideoRowsAreUsedDirectlyWhenTheTypeAgrees() {
        assertEquals(
            SourceOrigin.MediaStoreItem("external", MediaKind.IMAGE, 5),
            classify("content://media/external/images/media/5"),
        )
        assertEquals(
            "content://media/external_primary/video/media/9",
            target("content://media/external_primary/video/media/9", MediaKind.VIDEO),
        )
        assertEquals(
            "content://media/1a2b-3c4d/images/media/12",
            target("content://media/1a2b-3c4d/images/media/12", MediaKind.IMAGE),
        )
        assertNull(
            "collection and detected type disagree",
            target("content://media/external/images/media/5", MediaKind.VIDEO),
        )
    }

    @Test
    fun otherMediaStoreShapesAreUnsupported() {
        listOf(
            "content://media/external/file/5",
            "content://media/external/audio/media/5",
            "content://media/external/images/media",
            "content://media/external/images/thumbnails/5",
            "content://media/external/images/media/0",
            "content://media/external/images/media/-5",
            "content://media/external/images/media/99999999999999999999",
            "content://media/External/images/media/5",
            "content://media/picker/images/media/5",
            "content://media//images/media/5",
            "content://media/external/images/media/5/",
        ).forEach { assertEquals(it, SourceOrigin.Unsupported, classify(it)) }
    }

    @Test
    fun unexpectedUriPartsAreUnsupported() {
        listOf(
            "content://media/external/images/media/5?requireOriginal=1",
            "content://media/external/images/media/5#x",
            "content://user@media/external/images/media/5",
            "content://media:80/external/images/media/5",
            "file:///sdcard/DCIM/a.jpg",
            "https://media/external/images/media/5",
            "content://media/external/images/me dia/5",
            "media/external/images/media/5",
            "",
        ).forEach { assertEquals(it, SourceOrigin.Unsupported, classify(it)) }
    }

    @Test
    fun storageDocumentsNeedPlatformConversion() {
        val media = "content://com.android.providers.media.documents/document/image%3A12"
        val external =
            "content://com.android.externalstorage.documents/tree/primary%3ADCIM/document/primary%3ADCIM%2Fa.jpg"
        assertEquals(SourceOrigin.StorageDocument(media), classify(media))
        assertEquals(SourceOrigin.StorageDocument(external), classify(external))
        assertNull(target(media, MediaKind.IMAGE))
        listOf(
            "content://com.android.providers.media.documents/root/images_root",
            "content://com.android.externalstorage.documents/tree/primary%3ADCIM",
            "content://com.android.providers.downloads.documents/document/12",
            "content://com.google.android.apps.docs.storage/document/acc%3D1%3Bdoc%3D2",
            "content://com.example.provider/media/1",
        ).forEach { assertEquals(it, SourceOrigin.Unsupported, classify(it)) }
    }
}
