package dev.hermeskotlin.ui.pet

import dev.hermeskotlin.core.pet.PetChoice
import kotlin.test.Test
import kotlin.test.assertEquals

/** The gallery's search: a name or a slug holds the words typed. */
class PetSearchTest {

    private val gallery = listOf(
        pet("Shiba", "shiba"),
        pet("小助手", "assistant"),
        pet("Pebble", "pebble"),
    )

    private fun pet(name: String, slug: String) = PetChoice(
        slug = slug,
        displayName = name,
        installed = true,
        spritesheetUrl = "",
        generated = false,
    )

    @Test
    fun anEmptyQueryKeepsEveryPetInTheGatewaysOrder() {
        assertEquals(gallery, gallery.matching(""))
        assertEquals(gallery, gallery.matching("   "))
    }

    @Test
    fun aNameOrASlugHoldsTheWordsTyped() {
        assertEquals(listOf(gallery[0]), gallery.matching("shib"))
        assertEquals(listOf(gallery[1]), gallery.matching("小助"))
        assertEquals(listOf(gallery[2]), gallery.matching("pebble"))
        assertEquals(emptyList(), gallery.matching("cat"))
    }

    @Test
    fun theCaseAndTheEdgesOfTheWordsDontMatter() {
        assertEquals(listOf(gallery[0]), gallery.matching("  SHIBA "))
    }

    @Test
    fun everyPetWhoseNameHoldsTheWordsIsKept() {
        val two = listOf(pet("Pebble", "pebble"), pet("Pebble Two", "pebble-two"))
        assertEquals(two, two.matching("peb"))
    }
}
