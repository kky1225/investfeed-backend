package com.example.investfeed.domain.holding.service

import com.example.investfeed.domain.holding.entity.CryptoHoldingSetting
import com.example.investfeed.domain.holding.repository.CryptoHoldingSettingRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

@Service
class CryptoHoldingSettingService(
    private val cryptoHoldingSettingRepository: CryptoHoldingSettingRepository,
) {

    fun isEstimateEnabled(memberId: Long): Boolean =
        cryptoHoldingSettingRepository.findByMemberId(memberId)?.estimateEnabled ?: true

    @Transactional
    fun saveEstimateEnabled(memberId: Long, enabled: Boolean) {
        val existing = cryptoHoldingSettingRepository.findByMemberId(memberId)
        if (existing != null) {
            existing.estimateEnabled = enabled
            existing.updatedAt = LocalDateTime.now()
        } else {
            cryptoHoldingSettingRepository.save(CryptoHoldingSetting(memberId = memberId, estimateEnabled = enabled))
        }
    }
}
