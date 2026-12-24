package com.alirezaiyan.vokab.server.study

import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.UserRepository
import io.github.oshai.kotlinlogging.KotlinLogging
import java.time.Clock
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import com.alirezaiyan.vokab.server.shared.AppProperties

private val logger = KotlinLogging.logger {}

@Service
class StreakService(
    private val dailyActivityRepository: DailyActivityRepository,
    private val userRepository: UserRepository,
    private val appProperties: AppProperties,
    private val clock: Clock
) {
    
    /**
     * Record user activity and update streak
     * Called when user opens review section
     */
    @Transactional
    fun recordActivity(userId: Long, count: Int = 1): User {
        val reviews = count.coerceIn(0, MAX_REVIEWS_PER_RECORD)
        val user = userRepository.findById(userId)
            .orElseThrow { IllegalArgumentException("User not found") }

        val today = LocalDate.now(clock)

        // Check if activity already recorded today
        val existingActivity = dailyActivityRepository.findByUserAndActivityDate(user, today)

        if (existingActivity.isPresent) {
            // Already recorded today, increment review count by the number of words reviewed
            val activity = existingActivity.get()
            activity.reviewCount += reviews
            dailyActivityRepository.save(activity)
            logger.debug { "Updated review count for userId=${user.id} on $today, count=${activity.reviewCount}" }

            // Return user as-is (streak already updated when first activity was recorded today)
            return user
        } else {
            // Record new activity for today
            val newActivity = DailyActivity(
                user = user,
                activityDate = today,
                reviewCount = reviews
            )
            dailyActivityRepository.save(newActivity)
            logger.info { "✅ Recorded new activity for userId=${user.id} on $today, count=$reviews" }

            // Update streak based on last activity
            val updatedUser = updateStreakOnNewActivity(user, today)
            return updatedUser
        }
    }
    
    private fun status(user: User, today: LocalDate): StreakStatus = streakStatus(
        activeDays = dailyActivityRepository.findAllByUserOrderByActivityDateDesc(user).map { it.activityDate }.toSet(),
        today = today,
        forgiving = appProperties.streak.forgiving,
    )

    /**
     * Update streak when new activity is recorded
     * Recalculates streak from consecutive days of activities
     */
    private fun updateStreakOnNewActivity(user: User, today: LocalDate): User {
        val newCurrentStreak = status(user, today).days
        
        logger.info { "📈 Streak calculated: $newCurrentStreak consecutive days (last activity: $today)" }

        // Update user including longest streak
        val newLongestStreak = maxOf(user.longestStreak, newCurrentStreak)
        user.currentStreak = newCurrentStreak
        user.longestStreak = newLongestStreak

        val saved = userRepository.save(user)
        logger.info { "✅ Streak updated for userId=${user.id}: current=$newCurrentStreak, longest=$newLongestStreak" }
        
        return saved
    }
    
    /**
     * Get user's current streak and longest streak
     * Recalculates streak from DailyActivity records (not stored value)
     * Updates user record if streak changed
     */
    @Transactional
    fun getUserStreak(userId: Long): StreakInfo {
        val user = userRepository.findById(userId)
            .orElseThrow { IllegalArgumentException("User not found") }
        
        val today = LocalDate.now(clock)
        
        // Recalculate streak from activities
        val status = status(user, today)
        val calculatedStreak = status.days

        // Update user if streak changed
        if (calculatedStreak != user.currentStreak) {
            user.currentStreak = calculatedStreak
            user.longestStreak = maxOf(user.longestStreak, calculatedStreak)
            userRepository.save(user)
            logger.debug { "Updated streak for userId=${user.id}: current=$calculatedStreak" }
        }

        return StreakInfo(
            currentStreak = calculatedStreak,
            coveredDays = status.coveredDays,
        )
    }

    /** Whether the learner loses streak days by not studying today; false when the day would be covered. */
    @Transactional(readOnly = true)
    fun endsTonight(user: User): Boolean = status(user, LocalDate.now(clock)).endsTonight
}

data class StreakInfo(
    val currentStreak: Int,
    /** Missed days that didn't end the streak, newest first. */
    val coveredDays: List<LocalDate> = emptyList(),
)
