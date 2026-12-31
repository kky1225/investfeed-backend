package com.example.investfeed.common.util

import java.math.BigDecimal
import java.math.RoundingMode

/** 코인 가격을 소수 8자리까지 지수 표기 없이 적는다 (0.00053 → "0.00053", 7000.0 → "7000") */
fun Double.toPriceText(): String =
    BigDecimal.valueOf(this).toPriceText()

/** 저장된 수량·단가를 소수 8자리까지 지수 표기 없이 적는다 (3332.00000000 → "3332", 0.00000001 → "0.00000001") */
fun BigDecimal.toPriceText(): String =
    setScale(8, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
