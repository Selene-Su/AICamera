package com.example.ai_camera.filter

import org.junit.Assert.*
import org.junit.Test

class FilterRecipeTest {
    @Test fun intensityIsClampedOnConstructionAndCopy() {
        val recipe = FilterRecipe(FilterPresetId.CLEAR, 2f)
        assertEquals(1f, recipe.intensity, 0f)
        assertEquals(0f, recipe.copy(intensity = -1f).intensity, 0f)
        assertEquals(0f, recipe.copy(intensity = Float.NaN).intensity, 0f)
        assertEquals(0f, recipe.copy(intensity = Float.POSITIVE_INFINITY).intensity, 0f)
    }

    @Test fun naturalIsAlwaysIdentityEvenWithCustomParameters() {
        val recipe = FilterRecipe(FilterPresetId.NATURAL, 1f, exposure = 1f,
            contrast = 1f, saturation = -1f, temperature = 1f, lutAssetPath = "ignored.png")
        assertTrue(recipe.isNoOp)
        assertArrayEquals(FilterCatalog.identityMatrix(), FilterCatalog.matrix(recipe), 0f)
    }

    @Test fun recipesAreValuesAndCopiesDoNotMutateOriginal() {
        val before = FilterCatalog.recipe(FilterPresetId.CLEAR, .5f)
        assertEquals(before, before.copy())
        assertEquals(before.hashCode(), before.copy().hashCode())
        val after = before.copy(intensity = .9f)
        assertNotEquals(before, after)
        assertEquals(.5f, before.intensity, 0f)
    }
}
