# investfeed-backend
주식/코인 투자 정보 및 매매 서비스 - Spring Boot + Kotlin 백엔드

## 명령어
- 실행: ./gradlew bootRun --args='--spring.profiles.active=local' (사용자 확인 후)
- 테스트: ./gradlew test
- 작업 종료 시 Stop hook이 ./gradlew testClasses (컴파일 검사)를 자동 실행
- 새 테스트는 Spring 컨텍스트 없이 단위 테스트로 작성
- Kotlin은 파일 단위 lint hook이 없음 (ktlint 미설치)

## 설정 파일
- application.yml: 공통 설정
- application-local.yml: 로컬 환경 시크릿 (DB, API 키) — Read가 차단되어 있으므로 열지 말 것. 접속 정보가 필요하면 사용자에게 요청

## 패키지 구조
- domain/: 클라이언트 직접 통신 API (controller, service, repository, dto)
- internal/: investfeed-assistant(Python)가 호출하는 `/internal/assistant/*` (도구·타임라인)
- common/: 예외, 보안, 유틸 / global/: 설정, 상수, 코루틴, 공휴일, ratelimit
- 그 외 패키지: 외부 API 연동 (kiwoom, toss, upbit, binance, naver, ecos, fred, feargreed, telegram, pressrelease, totp)

## 설계 문서 (docs/)
작업 대상과 관련된 문서만 읽을 것
- recommend-logic.md: 추천 시스템 지표·등급 로직
- trade-logic.md: 모의투자 매매 로직 (지표 정의는 recommend-logic.md 공유)
- us-ext-session-alert.md: 미국 보유종목 장외 급등락 알림 설계
- assistant-requirements.md: AI 비서 요구사항·제약(C-xx) — 확정
- assistant-mvp-scope.md: AI 비서 초기 릴리스 범위 — 확정, 범위 밖 기능은 이 문서를 먼저 수정
- assistant-spec.md: AI 비서 기능 명세
- assistant-architecture.md: AI 비서 구조·인증·연결 방식
- assistant-briefing-content.md: 브리핑·알림 메시지 콘텐츠
- assistant-data-inventory.md: 브리핑 항목별 코드 대조표 (✅/⚠ 항목만 사용)

## DB
- 스키마는 JPA ddl-auto: validate. DDL은 src/main/resources/sql/investfeed.sql 이 기준 (로컬 전용, 저장소에 포함하지 않음)
- 엔티티 변경으로 스키마가 바뀌면 investfeed.sql 에 반영하고, 로컬 DB에 실행할 ALTER 문을 제시할 것
- DDL(CREATE/ALTER/DROP·인덱스 변경)과 데이터 삭제(DELETE/TRUNCATE)·재시드는 사용자 승인 후에만 실행. SQL 파일 작성과 진단용 SELECT 는 자유
- 진단용 조회는 `~/.claude/bin/pgro "SQL"` 로 실행(읽기 전용 계정 investfeed_ro, 확인 없이 실행됨. `-t` 는 값만 출력, `\d 테이블` 가능). `member_api_keys` 와 `members` 의 비밀번호·TOTP·이메일·이름·전화는 조회되지 않으며 관리자 `psql` 로 우회하지 말 것. `members` 는 `select *` 대신 컬럼을 지정
- 새 테이블에 키·비밀번호 같은 인증 정보가 들어가면 `REVOKE SELECT ON <테이블> FROM investfeed_ro;` 를 함께 제시할 것 (계정 정의: src/main/resources/sql/investfeed_ro.sql)
- 회원 데이터 변경(비밀번호 초기화·권한 변경·잠금 해제)도 명시 지시 전에는 진단·방안 제시까지만

## Kotlin 코드 스타일
- 컬렉션 처리는 Kotlin 컬렉션 함수 사용 (map, filter, flatMap 등). Java Stream 사용 금지
- 최신 Kotlin 문법 적용 (data class, sealed class, scope function 등)
- 실패 1건에 error 로그 1건: 처음 알아챈 곳(외부 API는 호출 클래스·공통 필터)만 log.error, 넘겨받은 catch는 log.failure(e)(AlreadyLogged 표시가 있으면 warn), 외부 API 호출 클래스의 마지막 catch는 log.apiFailure(e, ApiProvider.X) + ExternalApiFailureException (common/util/ErrorLogging.kt·ExternalApiLogging.kt)
- catch는 두 가지만: 받아서 끝내고 계속 진행하는 catch는 log.failure(e), 위로 올릴 실패는 catch를 두지 않음(기록하고 다시 던지기 금지 — SchedulerLogService.execute·ExceptionAdviceController가 1건 기록)
- 로그 레벨: error=실패, warn=경고(이미 기록된 실패·회원 키 문제·비정상 종료·복구), info=성공(작업 1건에 1건), debug=그 밖의 전부(시작·진행·건별 상세·호출 상세)
- 성공 info 는 정해진 곳에서만: 스케줄러는 SchedulerLogService.execute 가 끝날 때 1건(본문은 report("요약")으로 넘김, FAST 는 요약이 있을 때만 debug, 실행 안 함은 schedulerLogService.skip), 화면·비서 요청은 RequestLogInterceptor 가 1건(변경 요청만 info, 조회는 debug), 외부 API 호출 상세는 ApiCallMetricsFilter 가 debug 1건. 그 밖에 info 를 쓰는 곳은 토큰 재발급·기동 시 1회 작업·관리자 일괄 작업 완료처럼 한 번 일어나는 사건뿐
- 서비스·클라이언트·컨트롤러에서 "~ 완료" info 를 남기지 말 것. 건수 등 요약은 반환값으로 스케줄러에 넘겨 report 로 붙임
- domain 패키지의 controller는 요청/응답을 클라이언트용 DTO(camelCase) 타입으로 구현. kiwoom 등 외부 API 패키지의 DTO(snake_case)를 그대로 반환하지 말고 domain 서비스에서 변환
- domain 패키지 외에 외부 API 패키지에서는 상황에 맞게 DTO, parameter 타입 허용
- suspend fun에 @Transactional 금지, Dispatchers.IO/Default 지정 금지(runBlocking 이벤트 루프에서만 실행). 페이싱은 Thread.sleep 대신 global/ratelimit 필터가 담당
- 외부 API 클라이언트 작성 규칙은 .claude/rules/external-api.md 참조

## API 설계 규칙
- 새로 만드는 API는 RESTful 원칙을 준수할 것 (GET: 조회, POST: 생성, PUT: 전체 수정, PATCH: 부분 수정, DELETE: 삭제)
- URL은 리소스 중심의 명사형으로 설계하고, 행위는 HTTP 메서드로 표현할 것
- 기존 API를 REST 형태로 바꾸는 것은 요청이 있을 때만
- 예외: /internal/assistant/tools/* 는 LLM 도구 이름과 맞추기 위해 snake_case 동사형(get_stock_quote 등) 유지
