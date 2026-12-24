package com.alirezaiyan.vokab.server.credits

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertContains

class CreditPropertiesTest {

    @Test
    fun `the default prices and allowances are accepted`() = CreditProperties().afterPropertiesSet()

    @Test
    fun `an action priced 0 is accepted as free`() =
        CreditProperties(costs = prices() + (CreditAction.TEXT_TRANSLATION to 0)).afterPropertiesSet()

    @Test
    fun `an action without a price is refused by name`() {
        val properties = CreditProperties(costs = prices() - CreditAction.CONVERSATION_BLOCK)

        val error = assertThrows<IllegalStateException> { properties.afterPropertiesSet() }

        assertContains(error.message.orEmpty(), "CONVERSATION_BLOCK")
    }

    @Test
    fun `a negative price or allowance is refused`() {
        assertThrows<IllegalStateException> {
            CreditProperties(costs = prices() + (CreditAction.PHOTO_EXTRACTION to -1)).afterPropertiesSet()
        }
        assertThrows<IllegalStateException> { CreditProperties(freeMonthlyAllowance = -1).afterPropertiesSet() }
    }

    private fun prices() = CreditAction.entries.associateWith { 1 }
}
