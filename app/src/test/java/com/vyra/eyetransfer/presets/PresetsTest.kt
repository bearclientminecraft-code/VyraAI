package com.vyra.eyetransfer.presets

import com.vyra.eyetransfer.core.json.MiniJson
import com.vyra.eyetransfer.data.presets.ConfigurationCodec
import com.vyra.eyetransfer.data.presets.ConfigurationFormatException
import com.vyra.eyetransfer.data.presets.ConfigurationRepository
import com.vyra.eyetransfer.data.presets.FileConfigurationStore
import com.vyra.eyetransfer.domain.presets.Configuration
import com.vyra.eyetransfer.domain.presets.ConfigurationError
import com.vyra.eyetransfer.domain.presets.ConfigurationException
import com.vyra.eyetransfer.domain.presets.ConfigurationNaming
import com.vyra.eyetransfer.domain.presets.EditingModule
import com.vyra.eyetransfer.domain.presets.EditingParameters
import com.vyra.eyetransfer.domain.presets.ModuleState
import com.vyra.eyetransfer.domain.presets.ParamValue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PresetsTest {
    private lateinit var dir: File
    private var time = 1_000L
    private var counter = 0
    private lateinit var repo: ConfigurationRepository

    @Before fun setUp() {
        dir = Files.createTempDirectory("vyra-presets").toFile()
        repo = newRepo()
    }

    @After fun tearDown() { dir.deleteRecursively() }

    private fun newRepo() = ConfigurationRepository(
        FileConfigurationStore(dir), clock = { time++ }, newId = { "id-${counter++}" }
    )

    private fun sample() = EditingParameters.empty().withModule(
        EditingModule.JAW,
        ModuleState(2, mapOf("a" to ParamValue.Num(1.5), "b" to ParamValue.Bool(true), "c" to ParamValue.Text("x \"q\"\né")))
    )

    // ---- MiniJson
    @Test fun jsonRoundTrip() {
        val v = linkedMapOf<String, Any?>("a" to 1L, "b" to 2.5, "c" to listOf(true, null, "s\\\"\u0001"), "d" to linkedMapOf<String, Any?>())
        assertEquals(v, MiniJson.parse(MiniJson.stringify(v)))
    }

    @Test fun jsonRejectsGarbage() {
        for (bad in listOf("", "{", "{\"a\":}", "[1,]x", "{\"a\":1} extra", "\"unterminated", "nul")) {
            try { MiniJson.parse(bad); fail("accepted: $bad") } catch (e: MiniJson.ParseException) { }
        }
    }

    // ---- naming
    @Test fun automaticNamesFillTheSmallestFreeNumber() {
        assertEquals("Configuration 1", ConfigurationNaming.nextName("Configuration", emptyList()))
        assertEquals("Configuration 3", ConfigurationNaming.nextName("Configuration", listOf("Configuration 1", "configuration 2", "Mine")))
        assertEquals("Configuration 2", ConfigurationNaming.nextName("Configuration", listOf("Configuration 1", "Configuration 3")))
        assertEquals("Конфигурация 1", ConfigurationNaming.nextName("Конфигурация", listOf("Configuration 1")))
    }

    @Test fun nameValidation() {
        assertEquals(ConfigurationError.NAME_EMPTY, ConfigurationNaming.validate("   ", emptyList()))
        assertEquals(ConfigurationError.NAME_TOO_LONG, ConfigurationNaming.validate("x".repeat(41), emptyList()))
        assertEquals(ConfigurationError.NAME_TAKEN, ConfigurationNaming.validate(" my  NAME ", listOf("My Name")))
        assertNull(ConfigurationNaming.validate("Fine", listOf("Other")))
        assertEquals("a b", ConfigurationNaming.clean(" a \t\n b "))
    }

    // ---- codec
    @Test fun codecRoundTripKeepsEverything() {
        val c = Configuration("abc", "Name é", 5L, 9L, sample())
        assertEquals(c, ConfigurationCodec.decode(ConfigurationCodec.encode(c)))
    }

    @Test fun encodedFileContainsAllFourModulesAndVersion() {
        val text = ConfigurationCodec.encode(Configuration("abc", "N", 1, 1, EditingParameters.empty()))
        assertTrue(text.contains("\"schemaVersion\":1"))
        for (m in EditingModule.values()) assertTrue(text.contains("\"${m.id}\""))
    }

    @Test fun missingKnownModulesAreFilledAndUnknownOnesKept() {
        val text = """{"schemaVersion":1,"id":"x","name":"N","createdAt":1,"updatedAt":2,
            "modules":{"future":{"version":3,"values":{"k":7}}}}"""
        val c = ConfigurationCodec.decode(text)
        assertEquals(ModuleState(3, mapOf("k" to ParamValue.Num(7.0))), c.parameters.modules["future"])
        for (m in EditingModule.values()) assertNotNull(c.parameters.modules[m.id])
        assertTrue(ConfigurationCodec.encode(c).contains("\"future\""))
    }

    @Test fun newerSchemaIsRejectedAsUnsupported() {
        try {
            ConfigurationCodec.decode("""{"schemaVersion":99,"id":"x","name":"N","createdAt":1,"updatedAt":1,"modules":{}}""")
            fail()
        } catch (e: ConfigurationFormatException) { assertTrue(e.unsupportedVersion) }
    }

    @Test fun damagedDocumentsAreRejected() {
        for (bad in listOf("nope", "[]", """{"schemaVersion":1}""", """{"schemaVersion":1,"id":"x","name":"N","createdAt":1,"updatedAt":1,"modules":{"jaw":{"values":{"k":null}}}}""")) {
            try { ConfigurationCodec.decode(bad); fail("accepted $bad") } catch (e: ConfigurationFormatException) { }
        }
    }

    // ---- repository + file store
    @Test fun createGivesAutomaticNamesAndBecomesActive() {
        val a = repo.create("Configuration", EditingParameters.empty())
        val b = repo.create("Configuration", EditingParameters.empty())
        assertEquals("Configuration 1", a.name)
        assertEquals("Configuration 2", b.name)
        assertEquals(b.id, repo.activeId())
        assertEquals(listOf(a.id, b.id), repo.list().map { it.id })
    }

    @Test fun everythingSurvivesRestart() {
        val a = repo.create("Configuration", sample())
        val reopened = newRepo()
        assertEquals(a, reopened.list().single())
        assertEquals(a, reopened.active())
    }

    @Test fun updateReplacesParametersAndKeepsNameAndCreationTime() {
        val a = repo.create("Configuration", EditingParameters.empty())
        val u = repo.updateParameters(a.id, sample())
        assertEquals(sample(), u.parameters)
        assertEquals(a.name, u.name)
        assertEquals(a.createdAt, u.createdAt)
        assertTrue(u.updatedAt > a.updatedAt)
        assertEquals(u, newRepo().list().single())
    }

    @Test fun renameValidatesAndDoesNotTouchParameters() {
        val a = repo.create("Configuration", sample())
        val b = repo.create("Configuration", EditingParameters.empty())
        val r = repo.rename(a.id, "  Portrait   look ")
        assertEquals("Portrait look", r.name)
        assertEquals(a.parameters, r.parameters)
        assertEquals(a.updatedAt, r.updatedAt)
        for ((raw, err) in listOf("" to ConfigurationError.NAME_EMPTY, "portrait LOOK" to ConfigurationError.NAME_TAKEN)) {
            try { repo.rename(b.id, raw); fail() } catch (e: ConfigurationException) { assertEquals(err, e.error) }
        }
        assertEquals("portrait look", repo.rename(a.id, "portrait look").name) // own name is not a clash; casing may change
    }

    @Test fun deleteRemovesAndClearsActive() {
        val a = repo.create("Configuration", EditingParameters.empty())
        val b = repo.create("Configuration", EditingParameters.empty())
        repo.delete(b.id)
        assertNull(repo.activeId())
        assertEquals(listOf(a.id), repo.list().map { it.id })
        repo.activate(a.id)
        repo.delete(b.id) // already gone: harmless
        assertEquals(a.id, repo.activeId())
        assertEquals("Configuration 2", repo.create("Configuration", EditingParameters.empty()).name)
    }

    @Test fun activateLoadsSavedParametersAndUnknownIdFails() {
        val a = repo.create("Configuration", sample())
        repo.create("Configuration", EditingParameters.empty())
        assertEquals(sample(), repo.activate(a.id).parameters)
        assertEquals(a.id, repo.activeId())
        try { repo.activate("nope"); fail() } catch (e: ConfigurationException) { assertEquals(ConfigurationError.NOT_FOUND, e.error) }
        try { repo.updateParameters("nope", sample()); fail() } catch (e: ConfigurationException) { assertEquals(ConfigurationError.NOT_FOUND, e.error) }
    }

    @Test fun damagedAndNewerFilesAreSkippedButNotDeleted() {
        val a = repo.create("Configuration", EditingParameters.empty())
        File(dir, "cfg-bad.json").writeText("{ broken")
        val newer = File(dir, "cfg-new.json").apply { writeText("""{"schemaVersion":5,"id":"new","name":"N","createdAt":1,"updatedAt":1,"modules":{}}""") }
        File(dir, "leftover.tmp").writeText("x")
        assertEquals(listOf(a.id), repo.list().map { it.id })
        assertTrue(File(dir, "cfg-bad.json").exists())
        assertTrue(newer.exists())
        assertFalse(File(dir, "leftover.tmp").exists())
    }

    @Test fun fileNameMustMatchStoredId() {
        val a = repo.create("Configuration", EditingParameters.empty())
        File(dir, "cfg-${a.id}.json").copyTo(File(dir, "cfg-other.json"))
        assertEquals(listOf(a.id), repo.list().map { it.id })
    }

    @Test fun unsafeIdsNeverTouchTheFileSystem() {
        val store = FileConfigurationStore(dir)
        assertNull(store.get("../evil"))
        try { store.setActiveId("../evil"); fail() } catch (e: IllegalArgumentException) { }
    }

    @Test fun staleActivePointerIsIgnored() {
        val a = repo.create("Configuration", EditingParameters.empty())
        File(dir, "cfg-${a.id}.json").delete()
        assertNull(repo.active())
    }

    @Test fun storedFilesContainNoMediaFields() {
        repo.create("Configuration", sample())
        val text = dir.listFiles()!!.filter { it.name.endsWith(".json") }.joinToString { it.readText() }
        for (word in listOf("path", "uri", "photo", "video", "image")) assertFalse(text.contains(word, ignoreCase = true))
    }
}
