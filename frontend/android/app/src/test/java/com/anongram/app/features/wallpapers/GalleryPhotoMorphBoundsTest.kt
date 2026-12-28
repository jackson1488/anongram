package com.anongram.app.features.wallpapers

import androidx.compose.ui.geometry.Rect
import com.anongram.app.features.wallpapers.ui.components.galleryPhotoMorphBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GalleryPhotoMorphBoundsTest {
    private val root = Rect(10f, 20f, 410f, 820f)
    private val thumbnail = Rect(110f, 220f, 210f, 320f)

    @Test fun closesExactlyIntoSourceTileInPickerCoordinates() {
        assertEquals(Rect(100f, 200f, 200f, 300f), galleryPhotoMorphBounds(thumbnail, root, 0f))
    }

    @Test fun expandsToEntirePickerAndInterpolatesBothAxes() {
        assertEquals(Rect(0f, 0f, 400f, 800f), galleryPhotoMorphBounds(thumbnail, root, 1f))
        assertEquals(Rect(50f, 100f, 300f, 550f), galleryPhotoMorphBounds(thumbnail, root, .5f))
    }

    @Test fun missingOrOffscreenTileUsesFadeInsteadOfWrongPosition() {
        assertNull(galleryPhotoMorphBounds(null, root, 0f))
        assertNull(galleryPhotoMorphBounds(Rect(10f, 900f, 110f, 1000f), root, 0f))
        assertNull(galleryPhotoMorphBounds(thumbnail, Rect.Zero, 0f))
    }
}
