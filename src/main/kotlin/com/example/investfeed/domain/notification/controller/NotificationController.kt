package com.example.investfeed.domain.notification.controller

import com.example.investfeed.domain.ResponseCode
import com.example.investfeed.domain.notification.dto.req.NotificationListReq
import com.example.investfeed.domain.notification.dto.req.NotificationSettingReq
import com.example.investfeed.domain.notification.dto.req.PriceTargetCreateReq
import com.example.investfeed.domain.notification.dto.req.PriceTargetUpdateReq
import com.example.investfeed.domain.notification.dto.res.NotificationRes
import com.example.investfeed.domain.notification.dto.res.NotificationSettingRes
import com.example.investfeed.domain.notification.dto.res.PriceTargetRes
import com.example.investfeed.domain.notification.service.NotificationService
import com.example.investfeed.domain.notification.service.NotificationSettingService
import com.example.investfeed.domain.notification.service.PriceTargetService
import com.example.investfeed.domain.security.CustomUserDetails
import com.example.investfeed.common.exception.ApiResponse
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.*
import com.example.investfeed.common.security.Actions
import com.example.investfeed.common.security.Permissions
import com.example.investfeed.common.security.RequiresAction

@RequiresAction(permission = Permissions.NOTIFICATION)
@RestController
@RequestMapping("/api/notifications")
class NotificationController(
    private val notificationService: NotificationService,
    private val priceTargetService: PriceTargetService,
    private val notificationSettingService: NotificationSettingService,
) {

    @GetMapping
    @RequiresAction(action = Actions.READ)
    fun getNotifications(
        @AuthenticationPrincipal user: CustomUserDetails,
        req: NotificationListReq
    ): ResponseEntity<ApiResponse<List<NotificationRes>>> {
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.NOTIFICATION_LIST.code,
                message = ResponseCode.NOTIFICATION_LIST.message,
                result = notificationService.getNotifications(user.member.id, req.assetType)
            ), HttpStatus.OK
        )
    }

    /** 알림 목록에 목표 금액·리밸런싱 비중까지 담는다. 2차 인증 경로 (SecurityPaths.SECONDARY_AUTH_PATTERNS) */
    @GetMapping("secure")
    @RequiresAction(action = Actions.READ)
    fun getSecureNotifications(
        @AuthenticationPrincipal user: CustomUserDetails,
        req: NotificationListReq
    ): ResponseEntity<ApiResponse<List<NotificationRes>>> {
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.NOTIFICATION_LIST.code,
                message = ResponseCode.NOTIFICATION_LIST.message,
                result = notificationService.getNotifications(user.member.id, req.assetType, includePrivate = true)
            ), HttpStatus.OK
        )
    }

    @GetMapping("unread-count")
    @RequiresAction(action = Actions.READ)
    fun getUnreadCount(
        @AuthenticationPrincipal user: CustomUserDetails
    ): ResponseEntity<ApiResponse<Int>> {
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.NOTIFICATION_UNREAD_COUNT.code,
                message = ResponseCode.NOTIFICATION_UNREAD_COUNT.message,
                result = notificationService.getUnreadCount(user.member.id)
            ), HttpStatus.OK
        )
    }

    @PatchMapping("{id}/read")
    @RequiresAction(action = Actions.UPDATE)
    fun markAsRead(
        @AuthenticationPrincipal user: CustomUserDetails,
        @PathVariable id: Long
    ): ResponseEntity<ApiResponse<Nothing?>> {
        notificationService.markAsRead(user.member.id, id)
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.NOTIFICATION_READ.code,
                message = ResponseCode.NOTIFICATION_READ.message,
                result = null
            ), HttpStatus.OK
        )
    }

    @PatchMapping("read-all")
    @RequiresAction(action = Actions.UPDATE)
    fun markAllAsRead(
        @AuthenticationPrincipal user: CustomUserDetails
    ): ResponseEntity<ApiResponse<Nothing?>> {
        notificationService.markAllAsRead(user.member.id)
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.NOTIFICATION_READ_ALL.code,
                message = ResponseCode.NOTIFICATION_READ_ALL.message,
                result = null
            ), HttpStatus.OK
        )
    }

    @PostMapping("price-targets")
    @RequiresAction(action = Actions.CREATE)
    fun createPriceTarget(
        @AuthenticationPrincipal user: CustomUserDetails,
        @Valid @RequestBody req: PriceTargetCreateReq
    ): ResponseEntity<ApiResponse<PriceTargetRes>> {
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.PRICE_TARGET_CREATE.code,
                message = ResponseCode.PRICE_TARGET_CREATE.message,
                result = priceTargetService.createPriceTarget(user.member.id, req)
            ), HttpStatus.OK
        )
    }

    @GetMapping("price-targets")
    @RequiresAction(action = Actions.READ)
    fun getPriceTargets(
        @AuthenticationPrincipal user: CustomUserDetails
    ): ResponseEntity<ApiResponse<List<PriceTargetRes>>> {
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.PRICE_TARGET_LIST.code,
                message = ResponseCode.PRICE_TARGET_LIST.message,
                result = priceTargetService.getPriceTargets(user.member.id)
            ), HttpStatus.OK
        )
    }

    @PatchMapping("price-targets/{id}")
    @RequiresAction(action = Actions.UPDATE)
    fun updatePriceTarget(
        @AuthenticationPrincipal user: CustomUserDetails,
        @PathVariable id: Long,
        @Valid @RequestBody req: PriceTargetUpdateReq
    ): ResponseEntity<ApiResponse<PriceTargetRes>> {
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.PRICE_TARGET_UPDATE.code,
                message = ResponseCode.PRICE_TARGET_UPDATE.message,
                result = priceTargetService.updatePriceTarget(user.member.id, id, req)
            ), HttpStatus.OK
        )
    }

    @DeleteMapping("price-targets/{id}")
    @RequiresAction(action = Actions.DELETE)
    fun deletePriceTarget(
        @AuthenticationPrincipal user: CustomUserDetails,
        @PathVariable id: Long
    ): ResponseEntity<ApiResponse<Nothing?>> {
        priceTargetService.deletePriceTarget(user.member.id, id)
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.PRICE_TARGET_DELETE.code,
                message = ResponseCode.PRICE_TARGET_DELETE.message,
                result = null
            ), HttpStatus.OK
        )
    }

    @GetMapping("settings")
    @RequiresAction(action = Actions.READ)
    fun getNotificationSetting(): ResponseEntity<ApiResponse<NotificationSettingRes>> {
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.NOTIFICATION_SETTING.code,
                message = ResponseCode.NOTIFICATION_SETTING.message,
                result = notificationSettingService.getSetting()
            ), HttpStatus.OK
        )
    }

    @PutMapping("settings")
    @RequiresAction(action = Actions.UPDATE)
    fun saveNotificationSetting(
        @RequestBody req: NotificationSettingReq
    ): ResponseEntity<ApiResponse<NotificationSettingRes>> {
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.NOTIFICATION_SETTING_SAVE.code,
                message = ResponseCode.NOTIFICATION_SETTING_SAVE.message,
                result = notificationSettingService.saveSetting(req)
            ), HttpStatus.OK
        )
    }
}
