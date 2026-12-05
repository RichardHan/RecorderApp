package io.github.richardhan.voicenote

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ModelChoiceTest {
	private val mib = 1024L * 1024
	private val catalog = parseSpeechModels(File("src/main/assets/asr-models.json").readText())
	private fun model(id: String) = catalog.single { it.id == id }
	private fun memory(availMib: Long, low: Boolean = false, is64Bit: Boolean = true) = MemorySnapshot(availMib * mib, 12 * 1024 * mib, low, is64Bit)
	private fun recommended(availMib: Long, low: Boolean = false) =
		modelChoices(catalog, memory(availMib, low), emptySet()).singleOrNull { it.recommended }?.entry?.id

	@Test fun everyModelCarriesDisplayInfo() {
		assertEquals(14, catalog.size)
		assertEquals(catalog.size, catalog.map { it.id }.toSet().size)
		for (entry in catalog) {
			assertTrue("${entry.id} lists languages", entry.info.languages.isNotEmpty())
			assertNotNull("${entry.id} has a hint", entry.info.hint)
			assertTrue("${entry.id} has files", entry.bytes > 0)
		}
	}

	@Test fun parsesInfoFields() {
		val sense = model("sense-voice-v1").info
		assertEquals(listOf("zh", "en", "ja", "ko", "yue"), sense.languages)
		assertEquals("hans", sense.script)
		assertEquals("fast", sense.hint)
		assertEquals(1, sense.preference)
		val qwen = model("qwen-small").info
		assertEquals(27, qwen.moreLanguages)
		assertNull(model("qwen-large").info.preference)
		assertNull(model("vosk-model-small-de-0.15").info.script)
	}

	@Test fun entryWithoutInfoStillParses() {
		val entries = parseSpeechModels("""[{"id":"x","label":"X","base":"https://example.invalid/","files":[{"name":"a","size":5,"hash":"h"}]}]""")
		assertEquals(ModelInfo(), entries.single().info)
		assertEquals(5L, entries.single().bytes)
	}

	@Test fun sizesStayComputedFromFiles() {
		assertEquals(239549735L, model("sense-voice-v1").bytes)
		assertEquals(2404222421L, model("qwen-large").bytes)
	}

	@Test fun ramNeedMatchesTheLoadGate() {
		val sense = model("sense-voice-v1")
		assertEquals(sense.bytes * 13 / 10 + 512 * mib, sense.ramNeeded)
		assertEquals("0.79 GiB", formatModelRam(sense.ramNeeded))
		assertEquals("1.99 GiB", formatModelRam(model("firered").ramNeeded))
		assertEquals("3.41 GiB", formatModelRam(model("qwen-large").ramNeeded))
	}

	@Test fun gateNeedsStrictlyMoreThanTheRequirement() {
		val sense = model("sense-voice-v1")
		assertFalse(sense.canLoad(MemorySnapshot(sense.ramNeeded, 0, false)))
		assertTrue(sense.canLoad(MemorySnapshot(sense.ramNeeded + 1, 0, false)))
	}

	@Test fun lowMemoryFlagBlocksEveryNeuralModel() {
		assertFalse(model("sense-voice-v1").canLoad(memory(8000, low = true)))
		assertFalse(model("qwen-large").canLoad(memory(8000, low = true)))
	}

	@Test fun largeModelsNeedA64BitProcess() {
		assertFalse(model("qwen-large").canLoad(memory(8000, is64Bit = false)))
		assertTrue(model("qwen-large").canLoad(memory(8000)))
		assertTrue(model("sense-voice-v1").canLoad(memory(8000, is64Bit = false)))
	}

	@Test fun voskModelsAreNeverGated() {
		val vosk = model("vosk-model-small-cn-0.22")
		assertTrue(vosk.canLoad(memory(1, low = true)))
		assertTrue(modelChoices(catalog, memory(1, low = true), emptySet()).first { it.entry === vosk }.fits)
	}

	@Test fun senseVoiceIsRecommendedWheneverItFits() {
		assertEquals("sense-voice-v1", recommended(1000))
		assertEquals("sense-voice-v1", recommended(2100))
		assertEquals("sense-voice-v1", recommended(8000))
	}

	@Test fun noRecommendationWhenEvenSenseVoiceCannotLoad() {
		assertNull(recommended(700))
		assertNull(recommended(8000, low = true))
	}

	@Test fun recommendationFollowsPreferenceOrderAmongModelsThatFit() {
		val withoutSense = catalog.filter { it.id != "sense-voice-v1" }
		val pick = { avail: Long -> modelChoices(withoutSense, memory(avail), emptySet()).singleOrNull { it.recommended }?.entry?.id }
		assertEquals("qwen-small", pick(2000))
		assertEquals("qwen-small", pick(8000))
		assertNull(pick(1000))
	}

	@Test fun largeQwenIsOnlyAQualityOptionNeverTheDefault() {
		for (avail in listOf(500L, 1000L, 2100L, 3600L, 16000L)) assertNotEquals("qwen-large", recommended(avail))
	}

	@Test fun insufficientMemoryIsFlaggedPerModel() {
		val fits = modelChoices(catalog, memory(2100), emptySet()).associate { it.entry.id to it.fits }
		assertTrue(fits.getValue("sense-voice-v1"))
		assertTrue(fits.getValue("qwen-small"))
		assertTrue(fits.getValue("firered"))
		assertFalse(fits.getValue("qwen-large"))
		assertTrue(fits.getValue("vosk-model-small-en-us-0.15"))
	}

	@Test fun recommendationMovesWhenMemoryChanges() {
		assertEquals("sense-voice-v1", recommended(1000))
		assertNull(recommended(300))
		assertEquals("sense-voice-v1", recommended(1000))
	}

	@Test fun installedStateComesFromTheSuppliedIds() {
		val choices = modelChoices(catalog, memory(4000), setOf("firered"))
		assertEquals(setOf("firered"), choices.filter { it.installed }.map { it.entry.id }.toSet())
	}

	@Test fun formatsSizesBelowAndAboveOneGiB() {
		assertEquals("228 MiB", formatModelSize(model("sense-voice-v1").bytes))
		assertEquals("941 MiB", formatModelSize(model("qwen-small").bytes))
		assertEquals("1.1 GiB", formatModelSize(model("firered").bytes))
		assertEquals("2.2 GiB", formatModelSize(model("qwen-large").bytes))
		assertEquals("41 MiB", formatModelSize(model("vosk-model-small-cn-0.22").bytes))
	}
}
