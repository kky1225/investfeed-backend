package com.example.investfeed.pressrelease.client

import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.util.ExternalApiErrorKind
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.externalApiErrorTitle
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.pressrelease.dto.res.PressReleaseItem
import com.example.investfeed.pressrelease.exception.PressReleaseApiException
import com.example.investfeed.pressrelease.exception.PressReleaseResponseException
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.bodyToMono
import org.springframework.web.util.HtmlUtils
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 공식 보도자료 RSS. 정식 API 가 아니라 필드 명세·변경 공지가 없으므로 호출부는 해석 실패를 "미발표"로 다룬다.
 */
@Service
class PressReleaseClient(
    @Qualifier("pressReleaseWebClient")
    private val pressReleaseWebClient: WebClient,
    @param:Value("\${press-release.bok-rss-url}")
    private val bokRssUrl: String,
    @param:Value("\${press-release.fed-monetary-rss-url}")
    private val fedMonetaryRssUrl: String,
    @param:Value("\${press-release.kostat-rss-url}")
    private val kostatRssUrl: String,
) {
    private val log = KotlinLogging.logger {}

    companion object {
        private const val FED_HOST = "https://www.federalreserve.gov/"
        private val SCRIPT_STYLE = Regex("<(script|style)[^>]*>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val TAG = Regex("<[^>]+>")
        private val WS = Regex("[\\s\\u00A0]+")
        // 국가데이터처 피드의 pubDate 는 RFC 1123 이 아니라 KST "yyyyMMddHHmm" (사전 등록 시각, 공개 시각 아님)
        private val COMPACT_KST = DateTimeFormatter.ofPattern("yyyyMMddHHmm").withZone(ZoneId.of("Asia/Seoul"))
    }

    /** 한국은행 보도자료(전체) — 통화정책방향 결정문, GDP 속보·잠정 보도자료 포함. 최근 100건 */
    fun getBokPressReleases(): List<PressReleaseItem> = parseRss(fetch(bokRssUrl, "BOK RSS"), "BOK RSS")

    /** 연준 Monetary Policy 보도자료 — FOMC 성명은 제목만 오고 본문은 link 페이지에 있다 */
    fun getFedMonetaryReleases(): List<PressReleaseItem> = parseRss(fetch(fedMonetaryRssUrl, "Fed RSS"), "Fed RSS")

    /** 국가데이터처 보도자료(전체) — 소비자물가동향 포함, 전 분야 섞어 최근 10건. 보도 시각 정각에 피드에 뜬다 (2026-12-07 실측) */
    fun getKostatPressReleases(): List<PressReleaseItem> = parseRss(fetch(kostatRssUrl, "KOSTAT RSS"), "KOSTAT RSS")

    /** 연준 보도자료 페이지 본문 텍스트. 피드의 link 를 따라가므로 연준 도메인만 허용한다 */
    fun getFedPageText(url: String): String {
        require(url.startsWith(FED_HOST)) { "연준 도메인이 아닌 링크입니다: $url" }
        return htmlToText(fetch(url, "Fed page"))
    }

    private fun fetch(url: String, label: String): String {
        try {
            val res = pressReleaseWebClient.get()
                .uri(url)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.PRESS_RELEASE, detail = label); throw PressReleaseApiException() })
                .bodyToMono<String>()
                .block()

            if (res.isNullOrBlank()) {
                log.apiResponseError(ApiProvider.PRESS_RELEASE) { "$label, 응답 없음" }
                throw PressReleaseResponseException()
            }

            return res
        } catch (e: PressReleaseApiException) {
            throw e
        } catch (e: PressReleaseResponseException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.PRESS_RELEASE) { label }

            throw ExternalApiFailureException(e)
        }
    }

    private fun parseRss(xml: String, label: String): List<PressReleaseItem> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isExpandEntityReferences = false
        }
        // 연준 피드는 UTF-8 BOM 으로 시작하는데 문자열 디코딩 후에도 남아 파서가 첫 글자에서 실패한다 (2026-10-29)
        val items = try {
            factory.newDocumentBuilder().parse(InputSource(StringReader(xml.removePrefix("﻿")))).getElementsByTagName("item")
        } catch (e: Exception) {
            log.error(e) { "${externalApiErrorTitle(ApiProvider.PRESS_RELEASE, ExternalApiErrorKind.PARSE)}: $label, body=${xml.take(200)}" }
            throw PressReleaseResponseException()
        }
        return (0 until items.length).mapNotNull { i ->
            val item = items.item(i) as? Element ?: return@mapNotNull null
            fun text(tag: String) = item.getElementsByTagName(tag).item(0)?.textContent?.trim()
            val publishedAt = text("pubDate")
                ?.let {
                    runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME) }.getOrNull()
                        ?: runCatching { ZonedDateTime.parse(it, COMPACT_KST) }.getOrNull()
                }
                ?: return@mapNotNull null
            PressReleaseItem(
                title = HtmlUtils.htmlUnescape(text("title") ?: return@mapNotNull null),
                link = text("link").orEmpty(),
                description = htmlToText(text("description").orEmpty()),
                publishedAt = publishedAt,
            )
        }
    }

    private fun htmlToText(raw: String): String =
        HtmlUtils.htmlUnescape(
            HtmlUtils.htmlUnescape(raw).replace(SCRIPT_STYLE, " ").replace(TAG, " ")
        ).replace(WS, " ").trim()
}
