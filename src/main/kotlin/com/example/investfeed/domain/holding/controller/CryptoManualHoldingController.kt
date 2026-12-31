package com.example.investfeed.domain.holding.controller

import com.example.investfeed.common.exception.ApiResponse
import com.example.investfeed.domain.ResponseCode
import com.example.investfeed.domain.holding.dto.req.CryptoManualHoldingCreateReq
import com.example.investfeed.domain.holding.dto.req.CryptoManualHoldingUpdateReq
import com.example.investfeed.domain.holding.dto.req.HoldingReorderReq
import com.example.investfeed.domain.holding.dto.req.MemberBrokerBalanceUpdateReq
import com.example.investfeed.domain.holding.dto.res.ManualHoldingItem
import com.example.investfeed.domain.holding.dto.res.ManualHoldingListRes
import com.example.investfeed.domain.holding.service.CryptoManualHoldingService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import com.example.investfeed.common.security.Actions
import com.example.investfeed.common.security.Permissions
import com.example.investfeed.common.security.RequiresAction

@RequiresAction(permission = Permissions.CRYPTO_HOLDINGS)
@RestController
@RequestMapping("/api/crypto/holdings/manual")
class CryptoManualHoldingController(
    private val cryptoManualHoldingService: CryptoManualHoldingService
) {

    @GetMapping("/{brokerId}")
    @RequiresAction(action = Actions.READ)
    fun listCryptoManualHoldings(
        @PathVariable brokerId: Long
    ): ResponseEntity<ApiResponse<ManualHoldingListRes>> {
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.CRYPTO_MANUAL_HOLDING_LIST.code,
                message = ResponseCode.CRYPTO_MANUAL_HOLDING_LIST.message,
                result = cryptoManualHoldingService.listCryptoManualHoldings(brokerId)
            ), HttpStatus.OK
        )
    }

    @PostMapping
    @RequiresAction(action = Actions.CREATE)
    fun createCryptoManualHolding(
        @Valid @RequestBody req: CryptoManualHoldingCreateReq
    ): ResponseEntity<ApiResponse<ManualHoldingItem>> {
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.CRYPTO_MANUAL_HOLDING_CREATE.code,
                message = ResponseCode.CRYPTO_MANUAL_HOLDING_CREATE.message,
                result = cryptoManualHoldingService.createCryptoManualHolding(req)
            ), HttpStatus.OK
        )
    }

    @PatchMapping("/{holdingId}")
    @RequiresAction(action = Actions.UPDATE)
    fun updateCryptoManualHolding(
        @PathVariable holdingId: Long,
        @Valid @RequestBody req: CryptoManualHoldingUpdateReq
    ): ResponseEntity<ApiResponse<ManualHoldingItem>> {
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.CRYPTO_MANUAL_HOLDING_UPDATE.code,
                message = ResponseCode.CRYPTO_MANUAL_HOLDING_UPDATE.message,
                result = cryptoManualHoldingService.updateCryptoManualHolding(holdingId, req)
            ), HttpStatus.OK
        )
    }

    @DeleteMapping("/{holdingId}")
    @RequiresAction(action = Actions.DELETE)
    fun deleteCryptoManualHolding(
        @PathVariable holdingId: Long
    ): ResponseEntity<ApiResponse<Nothing?>> {
        cryptoManualHoldingService.deleteCryptoManualHolding(holdingId)

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.CRYPTO_MANUAL_HOLDING_DELETE.code,
                message = ResponseCode.CRYPTO_MANUAL_HOLDING_DELETE.message,
                result = null
            ), HttpStatus.OK
        )
    }

    @PatchMapping("/balance/{memberBrokerId}")
    @RequiresAction(action = Actions.UPDATE)
    fun updateBalance(
        @PathVariable memberBrokerId: Long,
        @RequestBody req: MemberBrokerBalanceUpdateReq
    ): ResponseEntity<ApiResponse<Long>> {
        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.CRYPTO_MEMBER_BROKER_BALANCE_UPDATE.code,
                message = ResponseCode.CRYPTO_MEMBER_BROKER_BALANCE_UPDATE.message,
                result = cryptoManualHoldingService.updateBalance(memberBrokerId, req.balance)
            ), HttpStatus.OK
        )
    }

    @PatchMapping("/reorder")
    @RequiresAction(action = Actions.UPDATE)
    fun reorderCryptoManualHoldings(
        @RequestBody req: HoldingReorderReq
    ): ResponseEntity<ApiResponse<Nothing?>> {
        cryptoManualHoldingService.reorderCryptoManualHoldings(req)

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.CRYPTO_HOLDING_REORDER.code,
                message = ResponseCode.CRYPTO_HOLDING_REORDER.message,
                result = null
            ), HttpStatus.OK
        )
    }
}
