package com.example.ai_camera.filter.render

import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterPresetId
import java.io.File
import java.util.Properties
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Generator snapshots must change explicitly whenever the central Kotlin color parameters change. */
class FilterLutGoldenTest {
    @Test fun generatedFullStrengthMatricesMatchRuntimeCatalog() {
        val candidates = listOf(File("src/main/assets/filters/filter_matrices.properties"),
            File("app/src/main/assets/filters/filter_matrices.properties"))
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Generated filter matrix golden is missing")
        val properties = Properties().apply { file.inputStream().use { load(it) } }
        assertEquals(FilterPresetId.entries.filterNot { it.isFilmStock }.size, properties.size)
        for (id in FilterPresetId.entries.filterNot { it.isFilmStock }) {
            val golden = properties.getProperty(id.name).split(',').map { it.toFloat() }.toFloatArray()
            assertArrayEquals(id.name, golden, FilterCatalog.matrix(FilterCatalog.recipe(id)), .00001f)
        }
    }
}
