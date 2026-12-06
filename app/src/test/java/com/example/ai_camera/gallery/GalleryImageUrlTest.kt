package com.example.ai_camera.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GalleryImageUrlTest {
    private val base = "https://team.example/student"
    private val photo = "/v1/gallery/works/42/image?size=display"

    @Test fun resolvesGatewayAndRootRelativePhotosUnderTeamPrefix() {
        for (url in listOf(photo, "/student$photo", base + photo, photo.drop(1))) {
            assertEquals(base + photo, galleryImageUrl(base, url).toString())
        }
    }

    @Test fun refusesDifferentOriginsAndNonGalleryResourcesBeforeAddingBearer() {
        for (url in listOf("https://other.example$photo", "//other.example$photo", "http://team.example/student$photo",
            "https://team.example:4430/student$photo", "https://team.example$photo", "/v1/auth/me?size=display",
            "/v1/gallery/works/../image?size=display", "$photo#fragment", "$photo&other=1",
            "https://user@team.example/student$photo", "/v1/gallery/works/%2f/image?size=display")) {
            assertThrows(url, IllegalArgumentException::class.java) { galleryImageUrl(base, url) }
        }
    }
}
