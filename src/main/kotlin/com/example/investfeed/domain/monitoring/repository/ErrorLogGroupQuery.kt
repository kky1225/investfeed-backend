package com.example.investfeed.domain.monitoring.repository

import com.example.investfeed.domain.monitoring.entity.ErrorLog
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 에러 로그 "묶음" 조회. 같은 logger 에서 같은 문장 틀로 남은 오류를 한 묶음으로 본다.
 *
 * 저장된 메시지는 값이 이미 채워진 문장이라 틀을 따로 갖고 있지 않다. 그래서 조회할 때 메시지에서 값을 지워 틀을 추정한다
 * ([FINGERPRINT_SQL]). 과거 기록에도 그대로 적용되고, 규칙을 바꾸면 묶음이 바로 다시 계산된다.
 */
@Repository
class ErrorLogGroupQuery(
    private val entityManager: EntityManager,
) {

    companion object {
        /**
         * 메시지 → 문장 틀. 차례대로:
         * 1. 첫 줄만 (스택·여러 줄 body 제외)
         * 2. 첫 "콜론+공백"(또는 끝 콜론) 뒤를 잘라냄 — 대개 원인·값이 붙는 자리. URL(https:)·시각(14:22) 콜론은 공백이 없어 남는다
         * 3. 대괄호 안 → [*]   ([WTI]·[국제 금] 같은 대상 이름)
         * 4. "=" 뒤 값 → =*    (memberId=3, stkCd=AMD)
         * 5. 숫자 → #          (21개, 10086ms)
         * 6. 공백 정리
         * 콜론은 Hibernate 가 이름 있는 파라미터로 읽지 않도록 chr(58) 로 쓴다
         */
        private const val FINGERPRINT_SQL =
            "btrim(regexp_replace(regexp_replace(regexp_replace(regexp_replace(regexp_replace(" +
                "split_part(coalesce(message, ''), chr(10), 1), " +
                "chr(58) || '\\s.*$|' || chr(58) || '$', ''), " +
                "'\\[[^]]*\\]', '[*]', 'g'), " +
                "'=[^\\s,)]+', '=*', 'g'), " +
                "'[0-9]+', '#', 'g'), " +
                "'\\s+', ' ', 'g'))"
    }

    /** 화면 필터 (날짜·키워드). 조건에 맞는 건만으로 묶고 센다 */
    data class Filter(
        val fromDate: LocalDate?,
        val toDate: LocalDate?,
        val messageKeyword: String?,
    )

    data class GroupRow(
        val loggerName: String,
        val fingerprint: String,
        val message: String?,
        val schedulerName: String?,
        val firstOccurredAt: LocalDateTime,
        val lastOccurredAt: LocalDateTime,
        val count: Long,
        val unacknowledgedCount: Long,
    )

    /**
     * 묶음 목록 (마지막 발생 최신순). 처음·마지막·횟수는 필터 안의 건만으로 세고,
     * 미확인 건수(확인 상태)는 필터와 무관하게 보관 전체 기준 — 상단 칩·묶음 확인과 같은 기준이다.
     * unackOnly 면 보관 전체에 미확인 건이 남은 묶음만
     */
    fun findGroups(filter: Filter, unackOnly: Boolean, page: Int, size: Int): Pair<List<GroupRow>, Long> {
        val (where, params) = whereClause(filter)
        val unackJoin = if (unackOnly) "JOIN" else "LEFT JOIN"
        val grouped = """
            SELECT g.*, coalesce(u.unack_cnt, 0) AS unack_cnt
            FROM (
                SELECT logger_name, fp, min(occurred_at) AS first_at, max(occurred_at) AS last_at,
                       count(*) AS cnt, max(id) AS last_id
                FROM (SELECT id, logger_name, occurred_at, $FINGERPRINT_SQL AS fp FROM error_log $where) t
                GROUP BY logger_name, fp
            ) g
            $unackJoin (
                SELECT logger_name, fp, count(*) AS unack_cnt
                FROM (SELECT logger_name, $FINGERPRINT_SQL AS fp FROM error_log WHERE NOT acknowledged) a
                GROUP BY logger_name, fp
            ) u ON u.logger_name = g.logger_name AND u.fp = g.fp
        """.trimIndent()

        val total = (bind(entityManager.createNativeQuery("SELECT count(*) FROM ($grouped) g"), params)
            .singleResult as Number).toLong()
        if (total == 0L) return emptyList<GroupRow>() to 0L

        // 대표 메시지·스케줄러명은 묶음의 가장 최근 건(id 최대) 것
        @Suppress("UNCHECKED_CAST")
        val rows = bind(
            entityManager.createNativeQuery(
                """
                SELECT g.logger_name, g.fp, l.message, l.scheduler_name, g.first_at, g.last_at, g.cnt, g.unack_cnt
                FROM ($grouped) g JOIN error_log l ON l.id = g.last_id
                ORDER BY g.last_at DESC, g.last_id DESC
                """.trimIndent()
            ),
            params,
        )
            .setFirstResult(page * size)
            .setMaxResults(size)
            .resultList as List<Array<Any?>>

        return rows.map { r ->
            GroupRow(
                loggerName = r[0] as String,
                fingerprint = r[1] as String,
                message = r[2] as String?,
                schedulerName = r[3] as String?,
                firstOccurredAt = toLocalDateTime(r[4]),
                lastOccurredAt = toLocalDateTime(r[5]),
                count = (r[6] as Number).toLong(),
                unacknowledgedCount = (r[7] as Number).toLong(),
            )
        } to total
    }

    /** 미확인 묶음 수 (필터 없이 보관 중 전체) — 상단 "에러" 칩 */
    fun countUnacknowledgedGroups(): Long =
        (entityManager.createNativeQuery(
            "SELECT count(*) FROM (SELECT DISTINCT logger_name, $FINGERPRINT_SQL FROM error_log WHERE NOT acknowledged) g"
        ).singleResult as Number).toLong()

    /** 한 묶음의 개별 건 id (발생 최신순). 필터는 묶음 목록과 같게 적용해 건수가 맞도록 한다 */
    fun findGroupLogIds(loggerName: String, fingerprint: String, filter: Filter, page: Int, size: Int): Pair<List<Long>, Long> {
        val (where, params) = whereClause(filter, groupCondition = true)
        val groupParams = params + listOf(loggerName, fingerprint)

        val total = (bind(entityManager.createNativeQuery("SELECT count(*) FROM error_log $where"), groupParams)
            .singleResult as Number).toLong()
        if (total == 0L) return emptyList<Long>() to 0L

        @Suppress("UNCHECKED_CAST")
        val ids = bind(entityManager.createNativeQuery("SELECT id FROM error_log $where ORDER BY occurred_at DESC, id DESC"), groupParams)
            .setFirstResult(page * size)
            .setMaxResults(size)
            .resultList as List<Number>
        return ids.map { it.toLong() } to total
    }

    /** 한 묶음의 미확인 건수 (기간·키워드 필터와 무관) — 묶음을 연 화면 표시용 */
    fun countUnacknowledgedInGroup(loggerName: String, fingerprint: String): Long =
        (entityManager.createNativeQuery(
            "SELECT count(*) FROM error_log WHERE NOT acknowledged AND logger_name = ?1 AND $FINGERPRINT_SQL = ?2"
        )
            .setParameter(1, loggerName)
            .setParameter(2, fingerprint)
            .singleResult as Number).toLong()

    /** 한 묶음의 미확인 건 전부 (기간·키워드 필터와 무관) — 묶음 단위 확인용. 관리 상태 엔티티로 돌려준다 */
    fun findUnacknowledgedInGroup(loggerName: String, fingerprint: String): List<ErrorLog> {
        @Suppress("UNCHECKED_CAST")
        return entityManager.createNativeQuery(
            "SELECT * FROM error_log WHERE NOT acknowledged AND logger_name = ?1 AND $FINGERPRINT_SQL = ?2",
            ErrorLog::class.java,
        )
            .setParameter(1, loggerName)
            .setParameter(2, fingerprint)
            .resultList as List<ErrorLog>
    }

    /** 위치 파라미터(?1, ?2 …)로 WHERE 절을 만든다. groupCondition 이면 logger·틀 조건 자리를 마지막 두 번호로 남긴다 */
    private fun whereClause(filter: Filter, groupCondition: Boolean = false): Pair<String, List<Any>> {
        val conditions = mutableListOf<String>()
        val params = mutableListOf<Any>()
        filter.fromDate?.let {
            params.add(it.atStartOfDay())
            conditions.add("occurred_at >= ?${params.size}")
        }
        filter.toDate?.let {
            params.add(it.plusDays(1).atStartOfDay())
            conditions.add("occurred_at < ?${params.size}")
        }
        filter.messageKeyword?.takeIf { it.isNotBlank() }?.let {
            params.add("%${it.lowercase()}%")
            conditions.add("lower(message) LIKE ?${params.size}")
        }
        if (groupCondition) {
            conditions.add("logger_name = ?${params.size + 1}")
            conditions.add("$FINGERPRINT_SQL = ?${params.size + 2}")
        }
        val where = if (conditions.isEmpty()) "" else "WHERE " + conditions.joinToString(" AND ")
        return where to params
    }

    private fun bind(query: jakarta.persistence.Query, params: List<Any>): jakarta.persistence.Query {
        params.forEachIndexed { i, value -> query.setParameter(i + 1, value) }
        return query
    }

    /** 네이티브 조회의 timestamp 는 드라이버·설정에 따라 Timestamp 또는 LocalDateTime 으로 온다 */
    private fun toLocalDateTime(value: Any?): LocalDateTime = when (value) {
        is LocalDateTime -> value
        is java.sql.Timestamp -> value.toLocalDateTime()
        else -> throw IllegalStateException("예상하지 못한 시각 타입: ${value?.javaClass}")
    }
}
