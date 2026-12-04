package com.example.investfeed.domain.notification.repository

import com.example.investfeed.domain.notification.entity.Notification
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor

interface NotificationRepository : JpaRepository<Notification, Long>, JpaSpecificationExecutor<Notification> {
    fun findByMemberIdAndIsReadFalseOrderByCreatedAtDesc(memberId: Long): List<Notification>
    fun countByMemberIdAndIsReadFalse(memberId: Long): Int
}
