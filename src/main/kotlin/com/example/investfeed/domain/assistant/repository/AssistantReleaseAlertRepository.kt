package com.example.investfeed.domain.assistant.repository

import com.example.investfeed.domain.assistant.entity.AssistantReleaseAlert
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.LocalDateTime

interface AssistantReleaseAlertRepository : JpaRepository<AssistantReleaseAlert, Long> {
    fun findByCountryAndEventDateAndEventName(country: String, eventDate: LocalDate, eventName: String): AssistantReleaseAlert?

    /** API 값 첫 확인을 선점한다. 겹친 실행(기동 직후 감지 + cron)이 둘 다 정정을 보내지 않게, 1을 돌려받은 쪽만 비교·발송한다 */
    @Transactional
    @Modifying
    @Query("update AssistantReleaseAlert a set a.confirmedValue = :value, a.confirmedAt = :at where a.id = :id and a.confirmedAt is null")
    fun claimConfirmation(@Param("id") id: Long, @Param("value") value: String, @Param("at") at: LocalDateTime): Int

    @Transactional
    @Modifying
    @Query("update AssistantReleaseAlert a set a.corrected = true where a.id = :id")
    fun markCorrected(@Param("id") id: Long): Int
}
