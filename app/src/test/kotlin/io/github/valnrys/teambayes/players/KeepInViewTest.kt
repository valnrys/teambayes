package io.github.valnrys.teambayes.players

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the new-player and rename fields scroll themselves (and their buttons) into view. */
class KeepInViewTest {

    private val open = KeptInView(focused = true, keyboardHeight = 800, height = 300)

    @Test
    fun gainingFocus_scrolls() {
        assertTrue(shouldBringIntoView(KeptInView(), focused = true, keyboardHeight = 0, height = 300))
    }

    @Test
    fun theKeyboardGrowingWhileFocused_scrolls() {
        assertTrue(shouldBringIntoView(open.copyOf(keyboardHeight = 400), focused = true, keyboardHeight = 800, height = 300))
    }

    @Test
    fun theKeyboardClosing_leavesTheListWhereItIs() {
        // Closing leaves the field focused; someone who scrolled up mustn't be pulled back.
        assertFalse(shouldBringIntoView(open, focused = true, keyboardHeight = 400, height = 300))
        assertFalse(shouldBringIntoView(open, focused = true, keyboardHeight = 0, height = 300))
    }

    @Test
    fun aMessageAppearingUnderTheField_scrolls() {
        assertTrue(shouldBringIntoView(open, focused = true, keyboardHeight = 800, height = 360))
    }

    @Test
    fun theGroupShrinking_doesNothing() {
        assertFalse(shouldBringIntoView(open, focused = true, keyboardHeight = 800, height = 240))
    }

    @Test
    fun withoutFocus_nothingScrolls() {
        assertFalse(shouldBringIntoView(KeptInView(), focused = false, keyboardHeight = 800, height = 400))
    }

    private fun KeptInView.copyOf(keyboardHeight: Int) = KeptInView(focused, keyboardHeight, height)
}
