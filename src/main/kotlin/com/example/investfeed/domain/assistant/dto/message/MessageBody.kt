package com.example.investfeed.domain.assistant.dto.message

import java.time.LocalDateTime

data class MessageBody(
    val schemaVersion: Int = 1,
    val type: MessageType,
    val subtype: String? = null,
    val asOf: LocalDateTime? = null,
    val headline: Headline,
    val summary: String = "",
    val sections: List<Section> = emptyList(),
    val cards: List<String> = emptyList(),
    val refs: Map<String, Long> = emptyMap(),
    val turnCards: List<TurnCard> = emptyList(),   // 5단계 Q&A 답변 카드
    val notice: Notice? = null,   // 헤드라인 아래 안내 띠 (장 전 브리핑의 장 시각 변경 안내 등). 없으면 표시 안 함
)

/** 헤드라인 아래 안내 띠 — title 한 줄 + 보조 설명(detail) */
data class Notice(
    val title: String,
    val detail: String? = null,
)

data class TurnCard(
    val kind: String,                 // 도구 이름 또는 카드 종류 (PORTFOLIO / STOCK_CHOICE …)
    val personal: Boolean = false,
    val status: SectionStatus = SectionStatus.OK,
    val ref: String? = null,          // 표시 도구 카드 참조 (확인 카드 버튼용)
    val asOf: LocalDateTime? = null,
    val source: String? = null,
    val error: String? = null,
    val payload: Any? = null,
    val args: Map<String, Any?>? = null,   // 조회 조건 (공개 데이터 카드만). 화면의 조건 기준 안내용
    val actionStatus: ActionStatus? = null,   // 확인 카드(목표가 알림·투자 목표)를 처리한 결과. 있으면 버튼 없이 결과만 보인다
)

data class Headline(
    val text: String,
    val scope: HeadlineScope = HeadlineScope.MARKET,
    val publicText: String? = null,
)

data class Section(
    val id: String,
    val title: String,
    val personal: Boolean = false,
    val status: SectionStatus = SectionStatus.OK,
    val asOf: LocalDateTime? = null,
    val summary: String? = null,
    val account: AccountBlock? = null,
    val text: String = "",
)

data class AccountBlock(
    val total: String,
    val stats: List<AccountStat>,
    val brokers: List<AccountBroker>,
    val note: String? = null, // 총액 아래 안내 (추산해서 넣은 코인·합계에서 뺀 코인의 개수)
)

data class AccountStat(val label: String, val value: String)

data class AccountBroker(
    val name: String,
    val total: String?,
    val stats: List<AccountStat> = emptyList(),
    val table: String = "",
    val failed: Boolean = false,
)

enum class MessageType { BRIEFING, ALERT, USER, ASSISTANT, SYSTEM }
enum class HeadlineScope { PERSONAL, MARKET }
// REPLACED: 이어서 말해 새 확인 카드로 바뀜 · EXPIRED: 카드를 만든 뒤 설정이 바뀌어 처리하지 않음 (리밸런싱, 2026-11-02)
enum class ActionStatus { CONFIRMED, CANCELED, REPLACED, EXPIRED }
enum class SectionStatus { OK, EMPTY, FAILED, LOCKED }
