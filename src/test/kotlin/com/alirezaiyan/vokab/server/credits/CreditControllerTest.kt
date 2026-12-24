package com.alirezaiyan.vokab.server.credits

import com.alirezaiyan.vokab.server.shared.AuthUser
import com.alirezaiyan.vokab.server.shared.ControllerTestSecurityConfig
import com.alirezaiyan.vokab.server.subscription.AccessLevel
import org.junit.jupiter.api.Test
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

@WebMvcTest(CreditController::class)
@ActiveProfiles("test")
@Import(ControllerTestSecurityConfig::class, CreditProperties::class)
class CreditControllerTest {

    @Autowired private lateinit var mockMvc: MockMvc

    @MockitoBean private lateinit var creditService: CreditService

    @MockitoBean private lateinit var studyCredits: StudyCredits

    private val auth = UsernamePasswordAuthenticationToken(AuthUser(4), null, emptyList())

    @Test
    fun `GET credits returns the balance with costs and per-tier allowances`() {
        `when`(creditService.balance(4)).thenReturn(
            CreditBalance(
                tier = AccessLevel.FREE,
                allowanceRemaining = 2,
                monthlyAllowance = 5,
                bonusBalance = 15,
                periodEndsAt = Instant.parse("2026-11-09T10:00:00Z"),
            )
        )

        `when`(studyCredits.progress(4)).thenReturn(
            StudyReward(credits = 1, earnedToday = true, earnedThisMonth = 5, monthlyLimit = 12)
        )

        mockMvc.perform(get("/api/v1/credits").with(authentication(auth)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.balance").value(17))
            .andExpect(jsonPath("$.data.allowanceRemaining").value(2))
            .andExpect(jsonPath("$.data.monthlyAllowance").value(5))
            .andExpect(jsonPath("$.data.bonusBalance").value(15))
            .andExpect(jsonPath("$.data.periodEndsAt").value("2026-11-09T10:00:00Z"))
            .andExpect(jsonPath("$.data.tier").value("FREE"))
            .andExpect(jsonPath("$.data.costs.PHOTO_EXTRACTION").value(3))
            .andExpect(jsonPath("$.data.costs.PHOTO_EXTRACTION_GUIDED").value(3))
            .andExpect(jsonPath("$.data.costs.AI_SUGGESTION").value(2))
            .andExpect(jsonPath("$.data.costs.AI_SUGGESTION_GUIDED").value(2))
            .andExpect(jsonPath("$.data.costs.CONVERSATION_BLOCK").value(15))
            .andExpect(jsonPath("$.data.monthlyAllowances.PREMIUM").value(300))
            .andExpect(jsonPath("$.data.studyReward.credits").value(1))
            .andExpect(jsonPath("$.data.studyReward.earnedToday").value(true))
            .andExpect(jsonPath("$.data.studyReward.earnedThisMonth").value(5))
            .andExpect(jsonPath("$.data.studyReward.monthlyLimit").value(12))
    }
}
