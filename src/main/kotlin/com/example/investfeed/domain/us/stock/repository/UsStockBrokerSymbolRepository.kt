package com.example.investfeed.domain.us.stock.repository

import com.example.investfeed.domain.us.stock.entity.UsStockBrokerSymbol
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface UsStockBrokerSymbolRepository : JpaRepository<UsStockBrokerSymbol, Long> {

    fun findByBrokerIdAndStkCdIn(brokerId: Long, stkCds: Collection<String>): List<UsStockBrokerSymbol>

    fun findByBrokerIdAndSymbolIn(brokerId: Long, symbols: Collection<String>): List<UsStockBrokerSymbol>

    fun existsByBrokerId(brokerId: Long): Boolean

    @Modifying
    @Query("delete from UsStockBrokerSymbol s where s.broker.id = :brokerId")
    fun deleteAllByBrokerId(@Param("brokerId") brokerId: Long): Int
}
