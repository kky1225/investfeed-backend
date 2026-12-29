package com.example.investfeed.domain.holding.repository

import com.example.investfeed.domain.holding.entity.CryptoHoldingSetting
import org.springframework.data.jpa.repository.JpaRepository

interface CryptoHoldingSettingRepository : JpaRepository<CryptoHoldingSetting, Long> {

    fun findByMemberId(memberId: Long): CryptoHoldingSetting?
}
