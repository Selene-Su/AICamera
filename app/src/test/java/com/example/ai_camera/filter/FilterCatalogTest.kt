package com.example.ai_camera.filter

import org.junit.Assert.*
import org.junit.Test

class FilterCatalogTest {
    @Test fun v2CatalogResolvesEveryAdvertisedLookAtItsFrozenDefault() {
        assertTrue(LookCatalog.looks.size in 6..8)
        assertEquals(LookCatalog.looks.size, LookCatalog.looks.map { it.lookId }.toSet().size)
        val matrices = LookCatalog.looks.map { look ->
            assertSame(look, LookCatalog.find(look.lookId))
            val recipe = LookCatalog.recipe(look.presetId)
            assertEquals(look.defaultStrength, recipe.intensity, 0f)
            assertEquals(LookCatalog.RECIPE_VERSION, recipe.version)
            assertTrue(recipe.copy(useColorMatrix = false).useColorMatrix)
            assertArrayEquals(FilterCatalog.identityMatrix(), FilterCatalog.matrix(recipe.copy(intensity = 0f)), 0f)
            FilterCatalog.matrix(recipe).toList()
        }
        assertEquals(matrices.size, matrices.toSet().size)
    }

    @Test fun catalogContainsEveryUniquePresetAndLegacyMigration() {
        assertEquals(FilterPresetId.entries.filterNot { it.isFilmStock }.toSet(), FilterCatalog.presets.toSet())
        assertEquals(FilterPresetId.entries.filterNot { it.isFilmStock }.size, FilterCatalog.presets.size)
        assertEquals(FilterPresetId.NATURAL, FilterPresetId.fromLegacy("NONE"))
        assertEquals(FilterPresetId.WARM_LIGHT, FilterPresetId.fromLegacy("WARM"))
        assertEquals(FilterPresetId.MONO, FilterPresetId.fromLegacy("MONO"))
        assertEquals(FilterPresetId.NATURAL, FilterPresetId.fromLegacy("bad"))
    }

    @Test fun allZeroIntensityMatricesAreExactlyIdentity() {
        FilterCatalog.presets.forEach {
            assertArrayEquals(FilterCatalog.identityMatrix(), FilterCatalog.matrix(FilterCatalog.recipe(it, 0f)), 0f)
        }
    }

    @Test fun allMatricesAreFiniteAndPreserveAlpha() {
        FilterCatalog.presets.forEach {
            val matrix = FilterCatalog.matrix(FilterCatalog.recipe(it))
            assertEquals(20, matrix.size)
            assertTrue(matrix.all(Float::isFinite))
            assertArrayEquals(floatArrayOf(0f, 0f, 0f, 1f, 0f), matrix.sliceArray(15..19), 0f)
        }
    }

    @Test fun intensityInterpolatesIdentityAndFullPreset() {
        FilterCatalog.presets.forEach { id ->
            val full = FilterCatalog.matrix(FilterCatalog.recipe(id))
            val half = FilterCatalog.matrix(FilterCatalog.recipe(id, .5f))
            val identity = FilterCatalog.identityMatrix()
            full.indices.forEach { assertEquals((identity[it] + full[it]) / 2f, half[it], .00001f) }
        }
    }

    @Test fun monoChannelsAgreeAndWarmMovesRedAboveBlue() {
        val mono = FilterCatalog.matrix(FilterCatalog.recipe(FilterPresetId.MONO))
        val input = floatArrayOf(70f, 150f, 220f)
        fun output(matrix: FloatArray, row: Int) = (0..2).sumOf { (matrix[row * 5 + it] * input[it]).toDouble() }.toFloat() + matrix[row * 5 + 4]
        assertEquals(output(mono, 0), output(mono, 1), .0001f)
        assertEquals(output(mono, 1), output(mono, 2), .0001f)
        val warm = FilterCatalog.matrix(FilterCatalog.recipe(FilterPresetId.WARM_LIGHT))
        assertTrue(warm[0] > warm[12])
    }
}
