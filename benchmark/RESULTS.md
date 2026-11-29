# WebFilter 거래 추적: 프로세스 내부 비교

측정일: 2026-11-29. `transaction_id`로 변경한 Spring Boot 2.6.6 / WebFlux / JPA / H2 프로젝트에서 동일한 필터, 동일한 엔드포인트 `POST /sample`을 사용했다. Mac arm64, JDK 17, 동시 요청 32개. 네 가지 모드(off, capture, sync, async)를 한 컨텍스트에서 번갈아 실행했다. 각 모드 사전 요청 100건(32KB 조건은 60건), 측정 500건(32KB는 300건), 4회 반복. 첫 회를 제외한 2~4회의 각 p95 값 중앙값을 아래에 표시한다.

**주의:** 서버 포트 바인딩이 허용되지 않는 환경이라 `WebTestClient.bindToApplicationContext`로 요청했다. 이 수치는 프로세스 내부 필터 체인 완료 시간이며, 실제 클라이언트의 네트워크 왕복시간이나 운영 환경 TPS가 아니다. 20ms는 JDBC/H2 자체의 성능이 아니라 저장 작업 앞에 시험을 위해 넣은 `Thread.sleep`이다.

| 요청 본문 | 저장 지연 | off p95 | capture p95 | sync p95 | async p95 | async 로그 배출 추가 시간 중앙값 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 512B | 20ms | 1.74ms | 2.73ms | 26.83ms | 3.58ms | 0.156초 |
| 512B | 0ms | 2.48ms | 2.79ms | 9.27ms | 12.00ms | 0.010초 |
| 32KB | 20ms | 3.48ms | 5.54ms | 27.95ms | 4.16ms | 0.119초 |

- 20ms 지연의 512B 조건에서 sync 대비 async의 p95가 86.7% 낮았다. 32KB 조건에서는 85.1% 낮았다. 이는 **저장 완료를 기다리지 않은 효과**를 나타낸다.
- 0ms 조건에서는 async p95(12.00ms)가 sync(9.27ms)보다 높았다. 이 작은 표본의 낮은 지연 구간은 스케줄링과 JIT 변동이 크므로 일관된 개선으로 주장할 수 없다.
- 모든 본문 크기와 모드에서 클라이언트가 받은 echo 본문은 전부 입력과 일치했다(512B 두 조건 각 2,000/2,000건, 32KB 조건 1,200/1,200건).
- 로그 저장 모드마다 전달한 거래 ID(`transaction_id`)와 DB 행이 모두 연결됐다(512B 두 조건 각각 sync/async 2,000/2,000건, 32KB 조건 각각 1,200/1,200건). 해당 행의 상태 코드도 모두 200이었고, 측정 중 저장 실패는 0건이었다.
- async의 저장 완료는 응답 이후에 발생할 수 있다. 위의 0건 실패는 **부하 종료 후 모든 작업이 끝날 때까지 기다린 결과**이다. 프로세스 강제 종료 또는 DB 장애 상황의 무손실을 보장하지 않는다.

## 비교 모드

| 모드 | 필터 본문 처리 | DB 저장 | 응답 완료 전 저장 대기 |
| --- | --- | --- | --- |
| off | 생략 | 없음 | 아니오 |
| capture | 요청/응답 Decorator 사용 | 없음 | 아니오 |
| sync | 요청/응답 Decorator 사용 | JDBC/JPA | 예 (`boundedElastic`에서 실행하고 완료 대기) |
| async | 요청/응답 Decorator 사용 | JDBC/JPA | 아니오 (`doFinally`에서 별도 제출) |

현재 코드는 실제 본문을 DB에 저장하지 않고 `[redacted]` 고정 값을 저장한다. 따라서 DB의 본문 저장 정확도나 실제 민감정보 마스킹 정확도는 이 결과에서 검증되지 않았다. 응답이 여러 `DataBuffer`로 나뉘면 저장용 속성에는 마지막 조각만 남는 기존 구현의 한계가 있다. 한 API에서 필터로 공통화한 효과는 설계상 확인했지만, 여러 API에서 줄어든 코드 줄 수는 비교 대상이 없어 측정하지 않았다.

원자료: [512B·20ms](results/512b-20ms.json), [512B·0ms](results/512b-0ms.json), [32KB·20ms](results/32kb-20ms.json). p99와 회차별 차이도 원자료에 기록했다.

## 재실행

```sh
JAVA_HOME=$(/usr/libexec/java_home -v 17) mvn -o -Dtest=WebFilterBenchmark -Dbenchmark.requests=500 -Dbenchmark.warmup=100 -Dbenchmark.repeats=4 -Dbenchmark.delay=20 -Dbenchmark.bodyBytes=512 test
```

`target/benchmark-inprocess.json`에 결과가 생성된다. 실제 HTTP 포트를 열 수 있는 환경에서는 `mvn package` 후 `benchmark/run.py`로 별도 네트워크 측정을 할 수 있다. 이번 보고서에는 네트워크 측정값을 포함하지 않았다.
