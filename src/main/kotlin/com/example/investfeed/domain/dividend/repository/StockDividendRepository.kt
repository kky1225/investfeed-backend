package com.example.investfeed.domain.dividend.repository

import com.example.investfeed.domain.dividend.entity.StockDividend
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface StockDividendRepository : JpaRepository<StockDividend, Long> {
    fun findByStkCdAndDvdnBasDtGreaterThanEqualAndStckDvdnRcdNmNotOrderByDvdnBasDtDesc(stkCd: String, dvdnBasDt: String, stckDvdnRcdNm: String): List<StockDividend>

    /** 적재 때 새 배당과 비교할 기존 배당 (기준일이 보관 기간 안인 것) */
    fun findByTypeAndDvdnBasDtGreaterThanEqual(type: String, dvdnBasDt: String): List<StockDividend>

    /**
     * ETF 분배금은 scrsItmsKcd 없이 (stkCd, dvdnBasDt) 로 유일하므로 stkCd 단위로 일괄 조회.
     */
    @Query(
        """
        SELECT d.dvdnBasDt FROM StockDividend d
        WHERE d.type = :type AND d.stkCd = :stkCd AND d.dvdnBasDt IS NOT NULL
        """
    )
    fun findDvdnBasDtsByStkCdAndType(
        @Param("stkCd") stkCd: String,
        @Param("type") type: String,
    ): List<String>
}
